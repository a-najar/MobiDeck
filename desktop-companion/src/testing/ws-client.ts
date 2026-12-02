// Minimal WebSocket test client shared by server and companion tests.

import { WebSocket } from 'ws';

export type Msg = Record<string, any>;

/** Minimal test client that queues incoming messages and the close event. */
export class TestClient {
  readonly ws: WebSocket;
  readonly #queue: Msg[] = [];
  readonly #waiters: Array<(m: Msg) => void> = [];
  readonly opened: Promise<void>;
  readonly closed: Promise<{ code: number }>;

  constructor(port: number) {
    this.ws = new WebSocket(`ws://127.0.0.1:${port}/`);
    this.opened = new Promise((resolve, reject) => {
      this.ws.once('open', () => resolve());
      this.ws.once('error', reject);
    });
    this.closed = new Promise((resolve) => this.ws.once('close', (code) => resolve({ code })));
    this.ws.on('message', (data) => {
      const msg = JSON.parse(data.toString()) as Msg;
      const waiter = this.#waiters.shift();
      if (waiter) waiter(msg);
      else this.#queue.push(msg);
    });
  }

  send(msg: unknown): void {
    this.ws.send(typeof msg === 'string' ? msg : JSON.stringify(msg));
  }

  next(timeoutMs = 2000): Promise<Msg> {
    const queued = this.#queue.shift();
    if (queued) return Promise.resolve(queued);
    return new Promise((resolve, reject) => {
      const waiter = (m: Msg): void => {
        clearTimeout(timer);
        resolve(m);
      };
      // A timed-out waiter is removed, so a later message isn't swallowed by it.
      const timer = setTimeout(() => {
        const index = this.#waiters.indexOf(waiter);
        if (index >= 0) this.#waiters.splice(index, 1);
        reject(new Error('timed out waiting for a message'));
      }, timeoutMs);
      this.#waiters.push(waiter);
    });
  }

  close(): void {
    this.ws.close();
  }
}
