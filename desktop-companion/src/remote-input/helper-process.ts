// v1.4 remote input: drives one long-lived helper process (mac-helper.ts / windows-helper.ts) over
// a line protocol. Commands go to stdin; the helper answers each with exactly one line, in order,
// so replies are matched to commands FIFO. Spawning is injected; tests use a fake child.
//
// - Started lazily on the first command, restarted on the next command after it exits.
// - A command with no reply within `replyTimeoutMs` fails and the helper is killed (a wedged
//   helper would otherwise hold every later command).
// - After `maxRestarts` exits within `restartWindowMs` it stops respawning for that window, so a
//   helper that can't start (osascript missing, PowerShell blocked) doesn't fork-bomb at 120/s.

import { spawn as nodeSpawn } from 'node:child_process';
import type { HelperReply } from './commands.ts';
import { parseHelperReply } from './commands.ts';

export interface SpawnSpec {
  file: string;
  args: string[];
  env: Record<string, string>;
}

/** The parts of a ChildProcess the driver uses. */
export interface HelperChild {
  /** `on('error')` is how a real pipe reports EPIPE; unhandled, it would crash the whole app. */
  stdin: { write(chunk: string): boolean; end(): void; on?(event: 'error', listener: (error: Error) => void): unknown } | null;
  stdout: { on(event: 'data', listener: (chunk: Buffer | string) => void): unknown } | null;
  on(event: 'exit', listener: (code: number | null) => void): unknown;
  on(event: 'error', listener: (error: Error) => void): unknown;
  kill(): boolean;
}

export type SpawnHelper = (spec: SpawnSpec) => HelperChild;

export interface HelperProcess {
  send(line: string): Promise<HelperReply>;
  /** Ends stdin (the helper releases held buttons and exits) and fails anything pending. */
  close(): void;
}

export interface HelperProcessOptions {
  spec: SpawnSpec;
  spawn?: SpawnHelper;
  replyTimeoutMs?: number;
  maxRestarts?: number;
  restartWindowMs?: number;
  now?: () => number;
}

const DEFAULT_REPLY_TIMEOUT_MS = 3_000;
const DEFAULT_MAX_RESTARTS = 3;
const DEFAULT_RESTART_WINDOW_MS = 30_000;
const MAX_PENDING = 512;
const CLOSE_GRACE_MS = 2_000;

export const HELPER_UNAVAILABLE = 'Remote input helper could not start on this computer';

export const realSpawn: SpawnHelper = (spec) =>
  nodeSpawn(spec.file, spec.args, {
    env: { ...process.env, ...spec.env },
    stdio: ['pipe', 'pipe', 'ignore'],
    windowsHide: true,
  });

interface Pending {
  resolve(reply: HelperReply): void;
  timer: ReturnType<typeof setTimeout>;
}

export function createHelperProcess(options: HelperProcessOptions): HelperProcess {
  const spawn = options.spawn ?? realSpawn;
  const replyTimeoutMs = options.replyTimeoutMs ?? DEFAULT_REPLY_TIMEOUT_MS;
  const maxRestarts = options.maxRestarts ?? DEFAULT_MAX_RESTARTS;
  const restartWindowMs = options.restartWindowMs ?? DEFAULT_RESTART_WINDOW_MS;
  const now = options.now ?? Date.now;

  let child: HelperChild | undefined;
  let buffer = '';
  const pending: Pending[] = [];
  const starts: number[] = [];

  const failAll = (message: string): void => {
    for (const p of pending.splice(0)) {
      clearTimeout(p.timer);
      p.resolve({ kind: 'err', message });
    }
  };

  const detach = (dead: HelperChild): void => {
    if (child !== dead) return;
    child = undefined;
    buffer = '';
    failAll('Remote input helper stopped');
  };

  const start = (): HelperChild | undefined => {
    const t = now();
    while (starts.length > 0 && t - starts[0]! > restartWindowMs) starts.shift();
    if (starts.length >= maxRestarts) return undefined;
    starts.push(t);
    let spawned: HelperChild;
    try {
      spawned = spawn(options.spec);
    } catch {
      return undefined;
    }
    spawned.on('error', () => detach(spawned));
    spawned.on('exit', () => detach(spawned));
    // A helper that died (or closed its stdin) makes the next write fail with EPIPE on the pipe,
    // emitted as an 'error' event: without a listener Node throws it and takes MobiDeck down.
    spawned.stdin?.on?.('error', () => detach(spawned));
    spawned.stdout?.on('data', (chunk) => {
      if (child !== spawned) return;
      buffer += typeof chunk === 'string' ? chunk : chunk.toString('utf8');
      let nl: number;
      while ((nl = buffer.indexOf('\n')) >= 0) {
        const line = buffer.slice(0, nl);
        buffer = buffer.slice(nl + 1);
        const next = pending.shift();
        if (!next) continue; // e.g. the script's own trailing output after stdin closed
        clearTimeout(next.timer);
        next.resolve(parseHelperReply(line));
      }
    });
    return spawned;
  };

  return {
    send(line) {
      if (line.includes('\n') || line.includes('\r')) return Promise.resolve({ kind: 'err', message: 'bad command' });
      if (pending.length >= MAX_PENDING) return Promise.resolve({ kind: 'err', message: 'Remote input is busy' });
      child ??= start();
      const target = child;
      if (!target?.stdin) return Promise.resolve({ kind: 'err', message: HELPER_UNAVAILABLE });
      return new Promise<HelperReply>((resolve) => {
        const timer = setTimeout(() => {
          const index = pending.findIndex((p) => p.timer === timer);
          if (index >= 0) pending.splice(index, 1);
          resolve({ kind: 'err', message: 'Remote input helper did not answer' });
          // Replies are FIFO; after a lost one the rest can't be trusted. Start fresh.
          if (child === target) {
            target.kill();
            detach(target);
          }
        }, replyTimeoutMs);
        timer.unref?.();
        pending.push({ resolve, timer });
        try {
          target.stdin!.write(`${line}\n`);
        } catch {
          detach(target);
        }
      });
    },
    close() {
      const target = child;
      child = undefined;
      buffer = '';
      failAll('Remote input stopped');
      if (!target) return;
      try {
        target.stdin?.end();
      } catch {
        target.kill();
        return;
      }
      // Normally it exits at EOF; make sure a wedged one doesn't outlive us.
      setTimeout(() => target.kill(), CLOSE_GRACE_MS).unref?.();
    },
  };
}
