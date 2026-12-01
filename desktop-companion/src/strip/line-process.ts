// A long-running helper process that reports one JSON line per change (frontmost app, volume…).
// The spawner is injected, so tests feed lines without spawning anything.

import { spawn } from 'node:child_process';
import type { Command } from '../actions/types.ts';

export interface LineProcess {
  kill(): void;
}

/** Starts `command`; calls `onLine` per stdout line and `onExit` once when it ends. */
export type LineSpawner = (command: Command, onLine: (line: string) => void, onExit: (reason: string) => void) => LineProcess;

const MAX_LINE = 16 * 1024;

/**
 * Helper loops must end when MobiDeck does (even if it crashes), or they would run forever.
 * JXA: stop when our parent pid changes (the orphan is re-parented to launchd).
 */
export const JXA_PARENT_WATCH = `ObjC.bindFunction('getppid', ['int', []]);
var mdParent = $.getppid();
function mdParentGone() { return $.getppid() !== mdParent; }`;

/** PowerShell: stop when the process named by MD_PARENT_PID is gone. */
export const POWERSHELL_PARENT_GONE = '(-not (Get-Process -Id ([int]$env:MD_PARENT_PID) -ErrorAction SilentlyContinue))';

export function parentEnv(): Record<string, string> {
  return { MD_PARENT_PID: String(process.pid) };
}

export const spawnLines: LineSpawner = (command, onLine, onExit) => {
  const child = spawn(command.file, command.args, { env: { ...process.env, ...command.env }, stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
  let buffer = '';
  let stderr = '';
  let ended = false;
  const end = (reason: string): void => {
    if (ended) return;
    ended = true;
    onExit(reason);
  };
  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (chunk: string) => {
    buffer += chunk;
    let newline: number;
    while ((newline = buffer.indexOf('\n')) >= 0) {
      const line = buffer.slice(0, newline).trim();
      buffer = buffer.slice(newline + 1);
      if (line) onLine(line);
    }
    if (buffer.length > MAX_LINE) buffer = ''; // a runaway line is dropped, not buffered forever
  });
  child.stderr.setEncoding('utf8');
  child.stderr.on('data', (chunk: string) => {
    stderr = (stderr + chunk).slice(-2000);
  });
  child.on('error', (error) => end(error.message));
  child.on('exit', (code, signal) => end(signal ? `killed by ${signal}` : `exited with ${code}${stderr.trim() ? `: ${stderr.trim().split(/\r?\n/).pop()}` : ''}`));
  return {
    kill() {
      ended = true;
      child.kill();
    },
  };
};

export interface LineWatcherOptions {
  command: Command;
  spawner: LineSpawner;
  onLine(line: string): void;
  logger: { warn(message: string): void };
  /** What this watcher is, for log lines. */
  name: string;
  /** First restart delay after an unexpected exit; doubles up to 60 s. */
  restartMs?: number;
}

export interface LineWatcher {
  start(): void;
  stop(): void;
}

/** Keeps the helper running between start() and stop(), restarting it with backoff if it dies. */
export function createLineWatcher(options: LineWatcherOptions): LineWatcher {
  const baseDelay = options.restartMs ?? 2000;
  let proc: LineProcess | undefined;
  let running = false;
  let delay = baseDelay;
  let timer: NodeJS.Timeout | undefined;

  const launch = (): void => {
    timer = undefined;
    if (!running) return;
    proc = options.spawner(
      options.command,
      (line) => {
        delay = baseDelay; // it works: reset the backoff
        options.onLine(line);
      },
      (reason) => {
        proc = undefined;
        if (!running) return;
        options.logger.warn(`${options.name} stopped (${reason}); restarting in ${Math.round(delay / 1000)} s.`);
        timer = setTimeout(launch, delay);
        timer.unref?.();
        delay = Math.min(delay * 2, 60_000);
      },
    );
  };

  return {
    start() {
      if (running) return;
      running = true;
      delay = baseDelay;
      launch();
    },
    stop() {
      running = false;
      if (timer) clearTimeout(timer);
      timer = undefined;
      proc?.kill();
      proc = undefined;
    },
  };
}
