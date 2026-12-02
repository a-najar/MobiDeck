// A fake phone that routes v1.6 relay traffic between computers, exactly as the plan describes the
// phone's role: it connects to every computer as a client (with `relay` in hello.features), sends
// each one `peers`, forwards offers (replacing `to` with `from`), routes the other xfer messages
// by transfer id, forwards MDX1 frames unchanged, and after a reconnect re-sends the offer of each
// unfinished transfer to its receiver. Test-only.

import { WebSocket } from 'ws';
import type { RawData } from 'ws';

export type Msg = Record<string, any>;

const PHONE_ID = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';

interface Computer {
  port: number;
  serverId: string;
  serverName: string;
  token: string;
  ws?: WebSocket;
  /** Everything non-relay the computer sent (welcome, layout, pressResult, …). */
  inbox: Msg[];
}

interface Route {
  sender: string;
  receiver: string;
  /** The offer as forwarded to the receiver (with `from`). */
  offer: Msg;
}

export class FakeRouter {
  readonly computers = new Map<string, Computer>();
  readonly routes = new Map<string, Route>();
  /** Every relay message the router saw, in order: [from serverId, message]. */
  readonly log: Array<[string, Msg]> = [];
  forwardedBytes = 0;
  /** Called after each forwarded MDX1 frame (e.g. to kill the router mid-transfer). */
  onChunk?: (forwardedBytes: number) => void;

  /** Pairs with a computer (code) and keeps its token for reconnects. */
  async pair(port: number, code: string): Promise<Computer> {
    const computer: Computer = { port, serverId: '', serverName: '', token: '', inbox: [] };
    await this.open(computer, { type: 'pair', v: 1, deviceId: PHONE_ID, deviceName: 'Router phone', code, features: ['relay', 'keyState'] });
    const welcome = await this.next('', 'welcome', 5000, computer);
    if (!(welcome['features'] as string[]).includes('relay')) throw new Error('the computer does not advertise relay');
    Object.assign(computer, { serverId: welcome['serverId'], serverName: welcome['serverName'], token: welcome['token'] });
    this.computers.set(computer.serverId, computer);
    return computer;
  }

  private async open(computer: Computer, first: Msg): Promise<void> {
    const ws = new WebSocket(`ws://127.0.0.1:${computer.port}/`);
    this.attach(computer, ws);
    await new Promise<void>((resolve, reject) => {
      ws.once('open', () => resolve());
      ws.once('error', reject);
    });
    ws.send(JSON.stringify(first));
  }

  /** Sends every computer the list of the others. */
  sendPeers(): void {
    for (const c of this.computers.values()) {
      const peers = [...this.computers.values()].filter((o) => o !== c && o.ws).map((o) => ({ id: o.serverId, name: o.serverName }));
      this.sendTo(c.serverId, { type: 'peers', peers });
    }
  }

  sendTo(serverId: string, message: Msg): void {
    const ws = this.computers.get(serverId)?.ws;
    if (ws?.readyState === WebSocket.OPEN) ws.send(JSON.stringify(message));
  }

  /** The phone drops every connection at once (the app was killed, Wi-Fi went away…). */
  kill(): void {
    for (const c of this.computers.values()) {
      c.ws?.terminate();
      delete c.ws;
    }
  }

  /** Reconnects with the stored tokens, re-sends peers, then re-offers unfinished transfers. */
  async reconnect(): Promise<void> {
    for (const c of this.computers.values()) {
      c.inbox.length = 0;
      await this.open(c, { type: 'hello', v: 1, deviceId: PHONE_ID, deviceName: 'Router phone', token: c.token, features: ['relay', 'keyState'] });
      await this.next(c.serverId, 'welcome');
    }
    this.sendPeers();
    for (const route of this.routes.values()) this.sendTo(route.receiver, route.offer);
  }

  /** The next non-relay message from a computer matching `type` (e.g. pressResult). */
  async next(serverId: string, type: string, timeoutMs = 5000, computer?: Computer): Promise<Msg> {
    const start = Date.now();
    for (;;) {
      const inbox = (computer ?? this.computers.get(serverId)!).inbox;
      const index = inbox.findIndex((m) => m['type'] === type);
      if (index >= 0) return inbox.splice(index, 1)[0]!;
      if (Date.now() - start > timeoutMs) throw new Error(`timed out waiting for ${type}`);
      await new Promise((r) => setTimeout(r, 5));
    }
  }

  close(): void {
    this.kill();
  }

  private attach(computer: Computer, ws: WebSocket): void {
    computer.ws = ws;
    ws.on('message', (data: RawData, isBinary: boolean) => {
      if (computer.ws !== ws) return;
      const bytes = Array.isArray(data) ? Buffer.concat(data) : Buffer.isBuffer(data) ? data : Buffer.from(data);
      if (isBinary) this.onBinary(computer, bytes);
      else this.onText(computer, JSON.parse(bytes.toString('utf8')) as Msg);
    });
    ws.on('error', () => undefined);
  }

  private onText(from: Computer, msg: Msg): void {
    const type = msg['type'] as string;
    if (!type.startsWith('xfer')) {
      from.inbox.push(msg);
      return;
    }
    this.log.push([from.serverId, msg]);
    const id = msg['id'] as string;
    if (type === 'xferOffer') {
      const to = msg['to'] as string;
      if (!this.computers.get(to)?.ws) return this.sendTo(from.serverId, { type: 'xferCancel', id, reason: 'PEER_GONE' });
      const { to: _to, ...rest } = msg;
      const offer = { ...rest, from: { id: from.serverId, name: from.serverName } };
      this.routes.set(id, { sender: from.serverId, receiver: to, offer });
      return this.sendTo(to, offer);
    }
    const route = this.routes.get(id);
    if (!route) return;
    const other = from.serverId === route.sender ? route.receiver : route.sender;
    this.sendTo(other, msg);
    if (type === 'xferDone' || type === 'xferCancel') this.routes.delete(id);
  }

  private onBinary(from: Computer, frame: Buffer): void {
    if (frame.subarray(0, 4).toString('latin1') !== 'MDX1') return;
    const hex = frame.subarray(4, 20).toString('hex');
    const id = `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
    const route = this.routes.get(id);
    if (!route || route.sender !== from.serverId) return;
    const ws = this.computers.get(route.receiver)?.ws;
    if (ws?.readyState !== WebSocket.OPEN) return;
    ws.send(frame, { binary: true });
    this.forwardedBytes += frame.length - 32;
    this.onChunk?.(this.forwardedBytes);
  }
}
