// Hotkey whitelist. Every token that can reach an AppleScript or SendKeys string comes from
// these tables, never from the config file directly — that is what makes hotkeys injection-proof.

export type Modifier = 'cmd' | 'ctrl' | 'alt' | 'shift' | 'win';

/** AppleScript `using {…}` terms. `win` maps to ⌘, the key in the same physical position. */
export const MAC_MODIFIERS: Readonly<Record<Modifier, string>> = {
  cmd: 'command down',
  win: 'command down',
  ctrl: 'control down',
  alt: 'option down',
  shift: 'shift down',
};

/** SendKeys prefixes. SendKeys cannot press the Windows key, so cmd/win are absent on purpose. */
export const WINDOWS_MODIFIERS: Readonly<Partial<Record<Modifier, string>>> = {
  ctrl: '^',
  alt: '%',
  shift: '+',
};

export type MacKey = { keystroke: string } | { keyCode: number };

const LETTERS = 'abcdefghijklmnopqrstuvwxyz'.split('');
const DIGITS = '0123456789'.split('');
// Punctuation used by common shortcuts (cmd-[ back, cmd-/ comment). Safe inside an AppleScript
// string literal; SendKeys needs brackets in braces.
const PUNCTUATION: Readonly<Record<string, string>> = { '[': '{[}', ']': '{]}', '/': '/' };

// macOS virtual key codes (HIToolbox Events.h). F21–F24 do not exist on macOS.
const MAC_FKEY_CODES = [122, 120, 99, 118, 96, 97, 98, 100, 101, 109, 103, 111, 105, 107, 113, 106, 64, 79, 80, 90];

const MAC_NAMED: Record<string, number> = {
  enter: 36,
  tab: 48,
  space: 49,
  escape: 53,
  backspace: 51,
  delete: 117,
  up: 126,
  down: 125,
  left: 123,
  right: 124,
  home: 115,
  end: 119,
  pageup: 116,
  pagedown: 121,
};

const WINDOWS_NAMED: Record<string, string> = {
  enter: '{ENTER}',
  tab: '{TAB}',
  space: ' ',
  escape: '{ESC}',
  backspace: '{BACKSPACE}',
  delete: '{DELETE}',
  up: '{UP}',
  down: '{DOWN}',
  left: '{LEFT}',
  right: '{RIGHT}',
  home: '{HOME}',
  end: '{END}',
  pageup: '{PGUP}',
  pagedown: '{PGDN}',
};

/** All key names accepted in config, platform-independent. */
export const KEY_NAMES: ReadonlySet<string> = new Set([
  ...LETTERS,
  ...DIGITS,
  ...Object.keys(PUNCTUATION),
  ...Array.from({ length: 24 }, (_, i) => `f${i + 1}`),
  ...Object.keys(MAC_NAMED),
]);

export const MODIFIER_NAMES: ReadonlySet<string> = new Set<Modifier>(['cmd', 'ctrl', 'alt', 'shift', 'win']);

export function isModifier(token: string): token is Modifier {
  return MODIFIER_NAMES.has(token);
}

export function macKey(name: string): MacKey | undefined {
  if (LETTERS.includes(name) || DIGITS.includes(name) || PUNCTUATION[name] !== undefined) return { keystroke: name };
  const fkey = /^f(\d{1,2})$/.exec(name);
  if (fkey) {
    const code = MAC_FKEY_CODES[Number(fkey[1]) - 1];
    return code === undefined ? undefined : { keyCode: code };
  }
  const code = MAC_NAMED[name];
  return code === undefined ? undefined : { keyCode: code };
}

export function windowsKey(name: string): string | undefined {
  if (LETTERS.includes(name) || DIGITS.includes(name)) return name;
  if (PUNCTUATION[name] !== undefined) return PUNCTUATION[name];
  const fkey = /^f(\d{1,2})$/.exec(name);
  if (fkey) {
    // SendKeys only knows F1–F16.
    const n = Number(fkey[1]);
    return n >= 1 && n <= 16 ? `{F${n}}` : undefined;
  }
  return WINDOWS_NAMED[name];
}

export interface SplitHotkey {
  modifiers: Modifier[];
  key: string;
}

/** Shape check only (platform-independent). Returns an error string or the split hotkey. */
export function splitHotkey(keys: readonly string[]): SplitHotkey | string {
  if (keys.length === 0 || keys.length > 6) return 'must list 1 to 6 keys';
  const seen = new Set<string>();
  const modifiers: Modifier[] = [];
  let key: string | undefined;
  for (const raw of keys) {
    const token = raw.toLowerCase();
    if (seen.has(token)) return `repeats "${token}"`;
    seen.add(token);
    if (isModifier(token)) {
      modifiers.push(token);
    } else if (KEY_NAMES.has(token)) {
      if (key !== undefined) return 'must contain exactly one non-modifier key';
      key = token;
    } else {
      return `unknown key name "${raw.slice(0, 24)}"`;
    }
  }
  if (key === undefined) return 'must contain exactly one non-modifier key';
  return { modifiers, key };
}

/** Why this hotkey cannot run on the given platform, or undefined if it can. */
export function hotkeyUnavailableReason(hotkey: SplitHotkey, platform: 'mac' | 'windows'): string | undefined {
  if (platform === 'mac') {
    return macKey(hotkey.key) ? undefined : `"${hotkey.key}" does not exist on macOS`;
  }
  const missing = hotkey.modifiers.find((m) => WINDOWS_MODIFIERS[m] === undefined);
  if (missing) return `"${missing}" cannot be simulated on Windows (SendKeys has no Windows/Command key)`;
  return windowsKey(hotkey.key) ? undefined : `"${hotkey.key}" cannot be sent on Windows (SendKeys supports F1–F16)`;
}
