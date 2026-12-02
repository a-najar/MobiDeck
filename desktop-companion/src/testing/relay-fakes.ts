// Test doubles for the v1.6 relay. Tests NEVER touch the real clipboard, notifications or ~/Downloads.

import type { ClipContent, RelayClipboard, RelayNotice } from '../relay/deps.ts';
import type { RelayLink } from '../relay/service.ts';
import type { RelayOutMessage } from '../relay/wire.ts';

/** A clipboard in memory. `images: false` behaves like the CLI (text only). */
export class FakeRelayClipboard implements RelayClipboard {
  content: ClipContent = { kind: 'empty' };
  written: Array<{ kind: 'text'; text: string } | { kind: 'image'; png: Buffer }> = [];
  writeImage?: (png: Buffer) => Promise<void>;

  constructor(options: { images?: boolean } = {}) {
    if (options.images !== false) {
      this.writeImage = async (png) => {
        this.written.push({ kind: 'image', png: Buffer.from(png) });
      };
    }
  }

  copyText(text: string): void {
    this.content = { kind: 'text', text };
  }

  async read(): Promise<ClipContent> {
    return this.content;
  }

  async writeText(text: string): Promise<void> {
    this.written.push({ kind: 'text', text });
  }
}

export class FakeNotifier {
  readonly notices: RelayNotice[] = [];
  readonly notify = (notice: RelayNotice): void => {
    this.notices.push(notice);
  };
}

/** A relay link that records what it was sent. `open = false` simulates a dropped connection. */
export class FakeLink implements RelayLink {
  readonly deviceName: string;
  readonly messages: RelayOutMessage[] = [];
  readonly frames: Buffer[] = [];
  open = true;
  onSend?: (message: RelayOutMessage) => void;
  onFrame?: (frame: Buffer) => void;

  constructor(deviceName = 'Pixel') {
    this.deviceName = deviceName;
  }

  send(message: RelayOutMessage): void {
    if (!this.open) return;
    this.messages.push(message);
    this.onSend?.(message);
  }

  sendBinary(frame: Buffer): boolean {
    if (!this.open) return false;
    this.frames.push(frame);
    this.onFrame?.(frame);
    return true;
  }

  ofType<T extends RelayOutMessage['type']>(type: T): Array<Extract<RelayOutMessage, { type: T }>> {
    return this.messages.filter((m): m is Extract<RelayOutMessage, { type: T }> => m.type === type);
  }

  last<T extends RelayOutMessage['type']>(type: T): Extract<RelayOutMessage, { type: T }> | undefined {
    return this.ofType(type).at(-1);
  }
}

/** Waits until `predicate` holds (polling the event loop), or fails after `timeoutMs`. */
export async function until(predicate: () => boolean, timeoutMs = 5000, what = 'condition'): Promise<void> {
  const start = Date.now();
  while (!predicate()) {
    if (Date.now() - start > timeoutMs) throw new Error(`timed out waiting for ${what}`);
    await new Promise((r) => setTimeout(r, 2));
  }
}
