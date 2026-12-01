// Test helper (not shipped): a fake helper child process. Records every stdin line and answers
// with `reply(line)` — never runs anything.

import { EventEmitter } from 'node:events';
import type { HelperChild, SpawnHelper, SpawnSpec } from '../remote-input/helper-process.ts';

export interface FakeHelper {
  spawn: SpawnHelper;
  specs: SpawnSpec[];
  lines: string[];
  children: FakeChild[];
  /** Live child, if any. */
  current(): FakeChild | undefined;
}

export interface FakeChild extends HelperChild {
  ended: boolean;
  killed: boolean;
  /** Replies are sent automatically unless `hold` is true; then call flush(). */
  hold: boolean;
  queued: string[];
  flush(): void;
  emitStdout(text: string): void;
  exit(code?: number): void;
}

export function createFakeHelper(reply: (line: string) => string | undefined = () => 'ok'): FakeHelper {
  const specs: SpawnSpec[] = [];
  const lines: string[] = [];
  const children: FakeChild[] = [];
  const spawn: SpawnHelper = (spec) => {
    specs.push(spec);
    const events = new EventEmitter();
    const stdout = new EventEmitter();
    let alive = true;
    const child: FakeChild = {
      ended: false,
      killed: false,
      hold: false,
      queued: [],
      stdin: {
        write(chunk: string) {
          for (const line of chunk.split('\n').filter((l) => l.length > 0)) {
            lines.push(line);
            const answer = reply(line);
            if (answer === undefined) continue;
            if (child.hold) child.queued.push(answer);
            else queueMicrotask(() => child.emitStdout(`${answer}\n`));
          }
          return true;
        },
        end() {
          child.ended = true;
          queueMicrotask(() => child.exit(0));
        },
      },
      stdout: { on: (event: 'data', listener: (chunk: Buffer | string) => void) => stdout.on(event, listener) },
      on(event: string, listener: (...args: never[]) => void) {
        events.on(event, listener as (...args: unknown[]) => void);
        return child;
      },
      kill() {
        child.killed = true;
        child.exit(null as unknown as number);
        return true;
      },
      flush() {
        const out = child.queued.splice(0).map((a) => `${a}\n`).join('');
        if (out) child.emitStdout(out);
      },
      emitStdout(text: string) {
        if (alive) stdout.emit('data', Buffer.from(text, 'utf8'));
      },
      exit(code?: number) {
        if (!alive) return;
        alive = false;
        events.emit('exit', code ?? null);
      },
    } as FakeChild;
    children.push(child);
    return child;
  };
  return {
    spawn,
    specs,
    lines,
    children,
    current: () => [...children].reverse().find((c) => !c.ended && !c.killed),
  };
}
