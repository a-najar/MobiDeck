// v1.6: the CLI's clipboard for sending/receiving between computers. Text only:
//   macOS   — /usr/bin/pbpaste and /usr/bin/pbcopy (UTF-8 locale forced);
//   Windows — PowerShell Get-Clipboard / Set-Clipboard (UTF-8 console encoding forced).
// Images report UNSUPPORTED (the desktop app uses Electron's clipboard and handles them).
// The process runner is injected, so tests check the exact commands without touching the real
// clipboard. Only companion.ts creates the real one, and only for the CLI.

import { execFile } from 'node:child_process';
import type { Platform } from '../actions/types.ts';
import type { ClipContent, RelayClipboard } from './deps.ts';
import { MAX_CLIP_TEXT_BYTES } from './wire.ts';

export interface ClipCommand {
  file: string;
  args: string[];
  env: Record<string, string>;
}

/** Runs a command, optionally writing `input` to its stdin; resolves with stdout. */
export type ClipRunner = (command: ClipCommand, input?: string) => Promise<string>;

const TIMEOUT_MS = 10_000;

export const runClipCommand: ClipRunner = (command, input) =>
  new Promise((resolve, reject) => {
    const child = execFile(
      command.file,
      command.args,
      { env: { ...process.env, ...command.env }, timeout: TIMEOUT_MS, maxBuffer: MAX_CLIP_TEXT_BYTES * 2 + 1024, encoding: 'utf8', windowsHide: true },
      (error, stdout) => (error ? reject(error) : resolve(stdout)),
    );
    child.stdin?.on('error', () => undefined); // EPIPE if the tool exits early; the callback reports it
    child.stdin?.end(input ?? '');
  });

const UTF8_ENV = { LANG: 'en_US.UTF-8', LC_ALL: 'en_US.UTF-8' };
const POWERSHELL = 'powershell.exe';
const PS_FLAGS = ['-NoProfile', '-NonInteractive', '-STA', '-Command'];

export const MAC_PASTE: ClipCommand = { file: '/usr/bin/pbpaste', args: [], env: UTF8_ENV };
export const MAC_COPY: ClipCommand = { file: '/usr/bin/pbcopy', args: [], env: UTF8_ENV };
/** Prints the pasteboard's types; used only to tell "empty" from "an image" when there is no text. */
export const MAC_INFO: ClipCommand = { file: '/usr/bin/osascript', args: ['-e', 'clipboard info'], env: {} };

export const WINDOWS_PASTE: ClipCommand = {
  file: POWERSHELL,
  args: [...PS_FLAGS, [
    '[Console]::OutputEncoding = [System.Text.Encoding]::UTF8',
    '$t = Get-Clipboard -Raw',
    'if ($t -ne $null) { [Console]::Out.Write("T" + $t) }',
    "elseif ((Get-Clipboard -Format Image) -ne $null) { [Console]::Out.Write('I') }",
  ].join('; ')],
  env: {},
};
export const WINDOWS_COPY: ClipCommand = {
  file: POWERSHELL,
  args: [...PS_FLAGS, '[Console]::InputEncoding = [System.Text.Encoding]::UTF8; $t = [Console]::In.ReadToEnd(); Set-Clipboard -Value $t'],
  env: {},
};

/** The CLI clipboard for this platform, or undefined where there is none. */
export function createCliRelayClipboard(platform: Platform, run: ClipRunner = runClipCommand): RelayClipboard | undefined {
  if (platform === 'mac') {
    return {
      async read(): Promise<ClipContent> {
        const text = await run(MAC_PASTE);
        if (text.length > 0) return { kind: 'text', text };
        const info = await run(MAC_INFO).catch(() => '');
        return /PNGf|TIFF|JPEG|GIFf/.test(info) ? { kind: 'unsupported' } : { kind: 'empty' };
      },
      async writeText(text) {
        await run(MAC_COPY, text);
      },
    };
  }
  if (platform === 'windows') {
    return {
      async read(): Promise<ClipContent> {
        const out = await run(WINDOWS_PASTE);
        if (out.startsWith('T') && out.length > 1) return { kind: 'text', text: out.slice(1) };
        return out === 'I' ? { kind: 'unsupported' } : { kind: 'empty' };
      },
      async writeText(text) {
        await run(WINDOWS_COPY, text);
      },
    };
  }
  return undefined;
}
