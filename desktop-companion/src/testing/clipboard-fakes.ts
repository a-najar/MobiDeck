// Test doubles for clipboard history (track T4). Tests NEVER read the real clipboard.

import type { ClipboardReader, ClipboardSnapshot } from '../clipboard/history.ts';

/** A pasteboard in memory, with a macOS-style change count (or none, like Windows). */
export class FakeClipboard implements ClipboardReader {
  changeCount = 0;
  text: string | undefined;
  concealed = false;
  reads = 0;
  polls: Array<number | undefined> = [];
  failNext = false;
  readonly withChangeCount: boolean;

  constructor(options: { withChangeCount?: boolean } = {}) {
    this.withChangeCount = options.withChangeCount ?? true;
  }

  /** Simulates the user copying text (`concealed`: a password manager copied it). */
  copy(text: string, concealed = false): void {
    this.text = text;
    this.concealed = concealed;
    this.changeCount++;
  }

  async readText(): Promise<string | undefined> {
    this.reads++;
    return this.concealed ? undefined : this.text;
  }

  async poll(since: number | undefined): Promise<ClipboardSnapshot> {
    this.polls.push(since);
    if (this.failNext) {
      this.failNext = false;
      throw new Error('pasteboard busy');
    }
    const count = this.withChangeCount ? { changeCount: this.changeCount } : {};
    if (this.withChangeCount && since === this.changeCount) return count;
    this.reads++;
    if (this.concealed) return { ...count, concealed: true };
    return this.text === undefined ? count : { ...count, text: this.text };
  }
}

/** Manual timers: `fire()` runs every due timer once. */
export function manualTimers(): { setTimer: (fn: () => void, ms: number) => { cancel(): void }; pending: () => number; fire: () => Promise<void> } {
  let timers: Array<{ fn: () => void; cancelled: boolean }> = [];
  return {
    setTimer(fn) {
      const timer = { fn, cancelled: false };
      timers.push(timer);
      return { cancel: () => (timer.cancelled = true) };
    },
    pending: () => timers.filter((t) => !t.cancelled).length,
    async fire() {
      const due = timers.filter((t) => !t.cancelled);
      timers = [];
      for (const t of due) t.fn();
      await settle();
    },
  };
}

/** Lets pending promise callbacks (a poll in flight) run. */
export async function settle(): Promise<void> {
  for (let i = 0; i < 5; i++) await new Promise<void>((r) => setImmediate(r));
}
