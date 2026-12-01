// v1.4 remote input (T5): the commands the input helper process understands, and their one-line
// wire form on the helper's stdin. PURE: nothing is executed here.
//
// Security invariant (same as actions/build-commands.ts): nothing from the phone is ever spliced
// into script source. The helper script is a constant; it reads one command per line from stdin.
// Every token in a line is either a number we formatted, a whitelisted single letter, or base64.
//
// Line grammar (ASCII, one command per line):
//   p                    ping (the helper answers, nothing is posted)
//   m <dx> <dy>          relative pointer move, integer logical px (drags while a button is down)
//   s <dx> <dy>          scroll, integer px; dy > 0 scrolls towards the end of the document
//   b <l|r|m> <d|u>      mouse button down / up
//   k <code> <flags>     one key press (down + up) with modifiers; code/flags are per platform
//   t <base64 utf-8>     type this text (\n → Return, \t → Tab)
// Replies, one per line in order: "ok …", "ax" (Accessibility not granted), "err <message>".

import type { PointerButton } from '../protocol.ts';
import type { Modifier } from '../actions/keys.ts';
import { macKey } from '../actions/keys.ts';

export type InputCommand =
  | { kind: 'ping' }
  | { kind: 'move'; dx: number; dy: number }
  | { kind: 'scroll'; dx: number; dy: number }
  | { kind: 'button'; button: PointerButton; down: boolean }
  | { kind: 'key'; key: string; modifiers: readonly Modifier[] }
  | { kind: 'text'; text: string };

export type EncodeResult = { ok: true; line: string } | { ok: false; message: string };

const BUTTON_LETTER: Readonly<Record<PointerButton, string>> = { left: 'l', right: 'r', middle: 'm' };

/** Encodes a command for the helper of [platform] (mac or windows). */
export function encodeInputCommand(command: InputCommand, platform: 'mac' | 'windows'): EncodeResult {
  switch (command.kind) {
    case 'ping':
      return { ok: true, line: 'p' };
    case 'move':
      return { ok: true, line: `m ${int(command.dx)} ${int(command.dy)}` };
    case 'scroll':
      return { ok: true, line: `s ${int(command.dx)} ${int(command.dy)}` };
    case 'button':
      return { ok: true, line: `b ${BUTTON_LETTER[command.button]} ${command.down ? 'd' : 'u'}` };
    case 'text':
      return { ok: true, line: `t ${Buffer.from(command.text, 'utf8').toString('base64')}` };
    case 'key': {
      const code = platform === 'mac' ? macKeyCode(command.key) : windowsVirtualKey(command.key);
      if (code === undefined) {
        return { ok: false, message: `Not available on this computer: "${command.key.slice(0, 24)}" does not exist on ${platform === 'mac' ? 'macOS' : 'Windows'}` };
      }
      const flags = platform === 'mac' ? macModifierFlags(command.modifiers) : windowsModifierKeys(command.modifiers).join(',') || '-';
      return { ok: true, line: `k ${code} ${flags}` };
    }
  }
}

function int(value: number): string {
  const rounded = Math.round(value);
  return Number.isFinite(rounded) ? String(rounded === 0 ? 0 : rounded) : '0';
}

// ---- macOS ----

// kVK_ANSI_* virtual key codes (HIToolbox Events.h). These name a *physical* key position, which
// is what a remote keyboard shortcut means (cmd-c is the key labelled C on a US keyboard).
const MAC_ANSI_CODES: Readonly<Record<string, number>> = {
  a: 0, s: 1, d: 2, f: 3, h: 4, g: 5, z: 6, x: 7, c: 8, v: 9, b: 11, q: 12, w: 13, e: 14, r: 15,
  y: 16, t: 17, '1': 18, '2': 19, '3': 20, '4': 21, '6': 22, '5': 23, '9': 25, '7': 26, '8': 28,
  '0': 29, ']': 30, o: 31, u: 32, '[': 33, i: 34, p: 35, l: 37, j: 38, k: 40, '/': 44, n: 45, m: 46,
};

export function macKeyCode(name: string): number | undefined {
  const ansi = MAC_ANSI_CODES[name];
  if (ansi !== undefined) return ansi;
  const key = macKey(name);
  return key && 'keyCode' in key ? key.keyCode : undefined;
}

// CGEventFlags masks. `win` is ⌘ on a Mac, as in MAC_MODIFIERS.
const MAC_FLAG: Readonly<Record<Modifier, number>> = {
  shift: 0x20000,
  ctrl: 0x40000,
  alt: 0x80000,
  cmd: 0x100000,
  win: 0x100000,
};

export function macModifierFlags(modifiers: readonly Modifier[]): number {
  return modifiers.reduce((flags, m) => flags | MAC_FLAG[m], 0);
}

// ---- Windows ----

// Virtual-key codes (WinUser.h). SendInput, unlike SendKeys, can press the Windows key, so
// cmd and win both map to it.
const WINDOWS_NAMED_VK: Readonly<Record<string, number>> = {
  enter: 0x0d,
  tab: 0x09,
  space: 0x20,
  escape: 0x1b,
  backspace: 0x08,
  delete: 0x2e,
  up: 0x26,
  down: 0x28,
  left: 0x25,
  right: 0x27,
  home: 0x24,
  end: 0x23,
  pageup: 0x21,
  pagedown: 0x22,
  '[': 0xdb, // VK_OEM_4
  ']': 0xdd, // VK_OEM_6
  '/': 0xbf, // VK_OEM_2
};

export function windowsVirtualKey(name: string): number | undefined {
  if (/^[a-z]$/.test(name)) return name.toUpperCase().charCodeAt(0);
  if (/^[0-9]$/.test(name)) return name.charCodeAt(0);
  const fkey = /^f(\d{1,2})$/.exec(name);
  if (fkey) {
    const n = Number(fkey[1]);
    return n >= 1 && n <= 24 ? 0x6f + n : undefined; // VK_F1 = 0x70 … VK_F24 = 0x87
  }
  return WINDOWS_NAMED_VK[name];
}

const WINDOWS_MODIFIER_VK: Readonly<Record<Modifier, number>> = {
  shift: 0x10,
  ctrl: 0x11,
  alt: 0x12,
  cmd: 0x5b, // VK_LWIN
  win: 0x5b,
};

/** Modifier virtual keys to hold around the key, de-duplicated (cmd and win are the same key). */
export function windowsModifierKeys(modifiers: readonly Modifier[]): number[] {
  return [...new Set(modifiers.map((m) => WINDOWS_MODIFIER_VK[m]))];
}

// ---- replies ----

export type HelperReply = { kind: 'ok'; detail: string } | { kind: 'ax' } | { kind: 'err'; message: string };

export function parseHelperReply(line: string): HelperReply {
  const trimmed = line.trim();
  if (trimmed === 'ok' || trimmed.startsWith('ok ')) return { kind: 'ok', detail: trimmed.slice(3) };
  if (trimmed === 'ax') return { kind: 'ax' };
  if (trimmed.startsWith('err')) return { kind: 'err', message: trimmed.slice(4).slice(0, 200) || 'Input failed' };
  return { kind: 'err', message: `Unexpected reply from the input helper` };
}
