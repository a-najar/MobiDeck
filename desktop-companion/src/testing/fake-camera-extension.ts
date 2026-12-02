// A stand-in for the macOS Camera Extension's loopback server, on an ephemeral 127.0.0.1 port.
// Records what the companion sends (decoded relay frames) and can push demand messages back.
// Tests never touch the real port 7719 or the Mac's camera.

import { createServer } from 'node:net';
import type { AddressInfo, Server, Socket } from 'node:net';
import { RelayFrameType, createRelayDecoder, encodeRelayFrame } from '../camera/relay-framing.ts';
import type { RelayFrame } from '../camera/relay-framing.ts';

export class FakeCameraExtension {
  readonly frames: RelayFrame[] = [];
  readonly #server: Server;
  readonly #sockets = new Set<Socket>();
  readonly #waiters: Array<() => void> = [];
  connections = 0;

  constructor() {
    this.#server = createServer((socket) => {
      this.connections++;
      this.#sockets.add(socket);
      const decoder = createRelayDecoder();
      socket.on('data', (chunk) => {
        for (const frame of decoder.push(chunk)) this.frames.push(frame);
        this.#wake();
      });
      socket.on('error', () => undefined);
      socket.on('close', () => {
        this.#sockets.delete(socket);
        this.#wake();
      });
      this.#wake();
    });
  }

  /** Listens on `port` (0 = ephemeral). Resolves with the bound port. */
  listen(port = 0): Promise<number> {
    return new Promise((resolve, reject) => {
      this.#server.once('error', reject);
      this.#server.listen(port, '127.0.0.1', () => resolve((this.#server.address() as AddressInfo).port));
    });
  }

  get connected(): number {
    return this.#sockets.size;
  }

  /** JSON control messages received so far, parsed. */
  controls(): Array<Record<string, unknown>> {
    return this.frames.filter((f) => f.type === RelayFrameType.CONTROL).map((f) => JSON.parse(f.payload.toString('utf8')));
  }

  jpegs(): Buffer[] {
    return this.frames.filter((f) => f.type === RelayFrameType.JPEG).map((f) => f.payload);
  }

  sendDemand(demand: Record<string, unknown>): void {
    this.sendRaw(encodeRelayFrame(RelayFrameType.DEMAND, Buffer.from(JSON.stringify(demand))));
  }

  sendRaw(bytes: Buffer): void {
    for (const socket of this.#sockets) socket.write(bytes);
  }

  dropConnections(): void {
    for (const socket of this.#sockets) socket.destroy();
  }

  /** Waits until `predicate` holds (re-checked on every connection or data event). */
  async until(predicate: () => boolean, timeoutMs = 2000): Promise<void> {
    const deadline = Date.now() + timeoutMs;
    while (!predicate()) {
      const left = deadline - Date.now();
      if (left <= 0) throw new Error('timed out waiting for the fake camera extension');
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, Math.min(left, 50));
        this.#waiters.push(() => {
          clearTimeout(timer);
          resolve();
        });
      });
    }
  }

  close(): Promise<void> {
    this.dropConnections();
    return new Promise((resolve) => this.#server.close(() => resolve()));
  }

  #wake(): void {
    for (const waiter of this.#waiters.splice(0)) waiter();
  }
}

/** A manual clock for the relay's reconnect timers. */
export class FakeTimers {
  #now = 0;
  #next = 1;
  readonly #pending = new Map<number, { at: number; callback: () => void; ms: number }>();

  readonly timers = {
    setTimeout: (callback: () => void, ms: number): unknown => {
      const id = this.#next++;
      this.#pending.set(id, { at: this.#now + ms, callback, ms });
      return id;
    },
    clearTimeout: (handle: unknown): void => {
      this.#pending.delete(handle as number);
    },
  };

  /** Delays of the timers currently waiting, in creation order. */
  pendingDelays(): number[] {
    return [...this.#pending.values()].map((p) => p.ms);
  }

  advance(ms: number): void {
    this.#now += ms;
    for (const [id, timer] of [...this.#pending]) {
      if (timer.at <= this.#now) {
        this.#pending.delete(id);
        timer.callback();
      }
    }
  }
}
