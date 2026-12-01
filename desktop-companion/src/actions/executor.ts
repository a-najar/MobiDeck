// Thin side-effect edge: runs Commands produced by buildCommands. Uses execFile (no shell);
// the only shell ever spawned is the one an explicit `shell` action names in its argv.

import { execFile } from 'node:child_process';
import { setTimeout as sleep } from 'node:timers/promises';
import type { Command } from './types.ts';

export interface ExecutionResult {
  ok: boolean;
  message?: string;
  /** macOS refused synthetic keystrokes because Accessibility isn't granted. */
  accessibilityBlocked?: boolean;
}

export interface CommandExecutor {
  run(commands: Command[]): Promise<ExecutionResult>;
}

const COMMAND_TIMEOUT_MS = 15_000;

const MAX_APP_NAME_IN_HINT = 40;

/**
 * macOS grants Accessibility to the *responsible* app — the one that launched this process
 * (Terminal, an IDE, or MobiDeck.app) — and only reads the grant when that app starts. So the
 * hint names that app and asks to quit and reopen *it*, not just MobiDeck.
 */
export function accessibilityHint(responsibleApp?: string): string {
  const settings = 'System Settings > Privacy & Security > Accessibility';
  if (!responsibleApp) {
    return `macOS blocked the keystroke. Allow the app that started MobiDeck (your terminal) in ${settings}, then quit and reopen that app.`;
  }
  const app = responsibleApp.slice(0, MAX_APP_NAME_IN_HINT);
  return `macOS blocked the keystroke. Allow "${app}" in ${settings}, then quit and reopen ${app}.`;
}

export const ACCESSIBILITY_HINT = accessibilityHint();

export interface ProcessExecutorOptions {
  /** Name of the app macOS attributes our keystrokes to (see responsible-app.ts). */
  responsibleApp?: string;
}

export function createProcessExecutor(options: ProcessExecutorOptions = {}): CommandExecutor {
  const hint = accessibilityHint(options.responsibleApp);
  return {
    async run(commands) {
      for (const command of commands) {
        if (command.delayBeforeMs) await sleep(command.delayBeforeMs);
        const result = await runOne(command, hint);
        if (!result.ok) return result;
      }
      return { ok: true };
    },
  };
}

function runOne(command: Command, hint: string): Promise<ExecutionResult> {
  return new Promise((resolve) => {
    execFile(
      command.file,
      command.args,
      {
        env: { ...process.env, ...command.env },
        timeout: COMMAND_TIMEOUT_MS,
        windowsHide: true,
        maxBuffer: 256 * 1024,
      },
      (error, _stdout, stderr) => {
        if (!error) return resolve({ ok: true });
        const message = describeFailure(String(stderr ?? ''), error, hint);
        resolve(message === hint ? { ok: false, message, accessibilityBlocked: true } : { ok: false, message });
      },
    );
  });
}

/** Maps raw process failures to something a phone user can act on. Exported for tests. */
export function describeFailure(stderr: string, error: Error & { code?: unknown; killed?: boolean }, hint = ACCESSIBILITY_HINT): string {
  // -1719 / -25211 / "assistive access": System Events refused because Accessibility isn't granted.
  if (isAccessibilityError(stderr)) return hint;
  if (error.code === 'ENOENT') return 'Required system tool not found on this computer';
  if (error.killed) return 'Action timed out';
  const firstLine = stderr.trim().split(/\r?\n/)[0];
  return firstLine ? `Action failed: ${firstLine}` : 'Action failed';
}

export function isAccessibilityError(stderr: string): boolean {
  return /assistive access|-1719|-25211|not allowed to send keystrokes/i.test(stderr);
}
