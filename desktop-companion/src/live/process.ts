// The one side-effect edge the live readers use: run a short command and capture its output.
// Readers get it injected, so tests feed canned output and nothing is ever spawned.

import { execFile } from 'node:child_process';
import type { Command } from '../actions/types.ts';

export interface OutputResult {
  /** Exit code; -1 when the process could not start or timed out. */
  code: number;
  stdout: string;
}

export type OutputRunner = (command: Command) => Promise<OutputResult>;

const READ_TIMEOUT_MS = 8000;

export const runForOutput: OutputRunner = (command) =>
  new Promise((resolve) => {
    execFile(
      command.file,
      command.args,
      { env: { ...process.env, ...command.env }, timeout: READ_TIMEOUT_MS, windowsHide: true, maxBuffer: 256 * 1024, encoding: 'utf8' },
      (error, stdout) => {
        const code = error === null ? 0 : typeof error.code === 'number' ? error.code : -1;
        resolve({ code, stdout: String(stdout ?? '') });
      },
    );
  });

export const OSASCRIPT = '/usr/bin/osascript';
export const POWERSHELL = 'powershell.exe';
export const POWERSHELL_FLAGS: readonly string[] = ['-NoProfile', '-NonInteractive', '-Command'];

/** A JavaScript-for-Automation script. Scripts are constants; values travel in `env`. */
export function jxa(script: string, env: Record<string, string> = {}): Command {
  return { file: OSASCRIPT, args: ['-l', 'JavaScript', '-e', script], env };
}

export function appleScript(lines: readonly string[], env: Record<string, string> = {}): Command {
  return { file: OSASCRIPT, args: lines.flatMap((line) => ['-e', line]), env };
}

export function powershell(script: string, env: Record<string, string> = {}): Command {
  return { file: POWERSHELL, args: [...POWERSHELL_FLAGS, script], env };
}

export const clamp01 = (v: number): number => Math.min(1, Math.max(0, v));
export const percent = (fraction: number): string => `${Math.round(clamp01(fraction) * 100)}%`;
