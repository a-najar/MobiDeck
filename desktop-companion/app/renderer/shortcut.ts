// Shortcut recorder: turns a keydown in the window into hotkey key names (the same names
// profile.json uses, see src/actions/keys.ts). DATA + PURE functions only (no DOM), so
// app/shortcut.test.ts can check every produced name against the companion's key list. The main
// process validates the result again before anything is written.

export type RecorderPlatform = 'mac' | 'windows' | 'unsupported';

/** The parts of a KeyboardEvent the recorder looks at. */
export interface KeyPress {
  key: string;
  /** Physical key (layout-independent): "KeyA", "Digit4", "BracketLeft", "F5", … */
  code: string;
  metaKey: boolean;
  ctrlKey: boolean;
  altKey: boolean;
  shiftKey: boolean;
}

export type RecordResult =
  /** Only modifiers held so far: keep listening. `keys` are the modifiers, for live display. */
  | { kind: 'pending'; keys: string[] }
  | { kind: 'done'; keys: string[] }
  | { kind: 'unsupported'; message: string };

const NAMED_CODES: Readonly<Record<string, string>> = {
  Enter: 'enter',
  NumpadEnter: 'enter',
  Tab: 'tab',
  Space: 'space',
  Escape: 'escape',
  Backspace: 'backspace',
  Delete: 'delete',
  ArrowUp: 'up',
  ArrowDown: 'down',
  ArrowLeft: 'left',
  ArrowRight: 'right',
  Home: 'home',
  End: 'end',
  PageUp: 'pageup',
  PageDown: 'pagedown',
  BracketLeft: '[',
  BracketRight: ']',
  Slash: '/',
};

const MODIFIER_CODES = new Set(['MetaLeft', 'MetaRight', 'OSLeft', 'OSRight', 'ControlLeft', 'ControlRight', 'AltLeft', 'AltRight', 'ShiftLeft', 'ShiftRight', 'CapsLock', 'Fn', 'FnLock']);

/** The key name for the physical key, or undefined if profile.json has no name for it. */
export function keyNameForCode(code: string): string | undefined {
  const letter = /^Key([A-Z])$/.exec(code);
  if (letter) return letter[1]!.toLowerCase();
  const digit = /^(?:Digit|Numpad)([0-9])$/.exec(code);
  if (digit) return digit[1];
  const fkey = /^F([1-9]|1[0-9]|2[0-4])$/.exec(code);
  if (fkey) return `f${fkey[1]}`;
  return NAMED_CODES[code];
}

/** Modifier names in a fixed order (ctrl, alt, shift, then cmd/win). */
function modifiers(press: KeyPress, platform: RecorderPlatform): string[] {
  const out: string[] = [];
  if (press.ctrlKey) out.push('ctrl');
  if (press.altKey) out.push('alt');
  if (press.shiftKey) out.push('shift');
  if (press.metaKey) out.push(platform === 'mac' ? 'cmd' : 'win');
  return out;
}

export function recordShortcut(press: KeyPress, platform: RecorderPlatform): RecordResult {
  const mods = modifiers(press, platform);
  if (MODIFIER_CODES.has(press.code) || press.key === 'Meta' || press.key === 'Control' || press.key === 'Alt' || press.key === 'Shift') {
    return { kind: 'pending', keys: mods };
  }
  const name = keyNameForCode(press.code);
  if (!name) return { kind: 'unsupported', message: `“${press.key || press.code}” can’t be used in a shortcut. Use letters, digits, F1–F24, arrows, Enter, Tab, Space, Esc, [ ] or /.` };
  if (platform === 'windows' && mods.includes('win')) return { kind: 'unsupported', message: 'The Windows key can’t be sent by MobiDeck. Use Ctrl, Alt and Shift.' };
  if (platform === 'windows' && /^f(1[7-9]|2[0-4])$/.test(name)) return { kind: 'unsupported', message: 'Windows can only receive F1–F16 from MobiDeck.' };
  if (platform === 'mac' && /^f(2[1-4])$/.test(name)) return { kind: 'unsupported', message: 'F21–F24 do not exist on macOS.' };
  return { kind: 'done', keys: [...mods, name] };
}

const MAC_SYMBOLS: Readonly<Record<string, string>> = { ctrl: '⌃', alt: '⌥', shift: '⇧', cmd: '⌘', win: '⌘' };
const WIN_NAMES: Readonly<Record<string, string>> = { ctrl: 'Ctrl', alt: 'Alt', shift: 'Shift', cmd: 'Win', win: 'Win' };
const KEY_TEXT: Readonly<Record<string, string>> = {
  enter: 'Enter', tab: 'Tab', space: 'Space', escape: 'Esc', backspace: 'Backspace', delete: 'Delete',
  up: '↑', down: '↓', left: '←', right: '→', home: 'Home', end: 'End', pageup: 'PgUp', pagedown: 'PgDn',
};

/** "⌘⇧4" on macOS, "Ctrl+Shift+S" elsewhere (same as src/action-catalog.ts formatShortcut). */
export function formatKeys(keys: readonly string[], platform: RecorderPlatform): string {
  const order = ['ctrl', 'alt', 'shift', 'cmd', 'win'];
  const mods = keys.filter((k) => order.includes(k)).sort((a, b) => order.indexOf(a) - order.indexOf(b));
  const rest = keys.filter((k) => !order.includes(k)).map((k) => KEY_TEXT[k] ?? k.toUpperCase());
  if (platform === 'mac') return [...mods.map((m) => MAC_SYMBOLS[m] ?? m), ...rest].join('');
  return [...mods.map((m) => WIN_NAMES[m] ?? m), ...rest].join('+');
}
