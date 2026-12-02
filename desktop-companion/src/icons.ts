// v1.3 named icons: the normative name list (PROTOCOL.md "v1.3 — named icons, calm colours") and
// the automatic icon a key gets from its action. PURE: no I/O.

import type { Action, Platform } from './actions/types.ts';
import { splitHotkey } from './actions/keys.ts';

export const ICON_NAMES = [
  // media
  'play-pause', 'play', 'pause', 'stop', 'previous', 'next', 'rewind', 'fast-forward', 'shuffle', 'repeat',
  // audio
  'volume', 'volume-down', 'volume-up', 'mute', 'mic', 'mic-off',
  // display
  'brightness', 'brightness-down', 'brightness-up', 'screenshot', 'window', 'grid', 'mission-control',
  // system
  'escape', 'lock', 'sleep', 'power', 'settings', 'search', 'keyboard', 'emoji', 'fn',
  // web / files
  'globe', 'back', 'forward', 'reload', 'new-tab', 'close', 'home', 'link', 'folder', 'file', 'download',
  // edit
  'copy', 'paste', 'cut', 'undo', 'redo', 'bold', 'italic', 'underline', 'checklist', 'comment', 'duplicate',
  // dev
  'terminal', 'code', 'run', 'debug', 'split', 'clear',
  // comms
  'message', 'mail', 'camera', 'record', 'phone',
  // generic
  'star', 'heart', 'bolt', 'bell', 'text', 'command',
  // v1.4 live
  'cpu', 'memory', 'battery', 'battery-charging', 'clock', 'calendar', 'timer', 'music',
  // v1.4 meeting
  'camera-off', 'hand', 'phone-off', 'bell-off', 'coffee',
  // v1.4 input
  'clipboard', 'snippet', 'trackpad', 'mouse',
  // v1.4 deck
  'folder-open', 'profile', 'qr-code', 'layers', 'share', 'import', 'export',
] as const;

export type IconName = (typeof ICON_NAMES)[number];

const ICON_SET: ReadonlySet<string> = new Set(ICON_NAMES);

export function isIconName(value: unknown): value is IconName {
  return typeof value === 'string' && ICON_SET.has(value);
}

const MEETING_ICONS: Readonly<Record<string, IconName>> = {
  toggleMute: 'mic-off',
  toggleVideo: 'camera-off',
  raiseHand: 'hand',
  leave: 'phone-off',
};

const MEDIA_ICONS: Readonly<Record<string, IconName>> = {
  playPause: 'play-pause',
  next: 'next',
  previous: 'previous',
  volumeUp: 'volume-up',
  volumeDown: 'volume-down',
  mute: 'mute',
};

/** Shortcuts recognisable on either OS: "<primary> + key" where primary is cmd (mac) or ctrl. */
const EDIT_SHORTCUTS: Readonly<Record<string, IconName>> = {
  c: 'copy',
  v: 'paste',
  x: 'cut',
  z: 'undo',
  y: 'redo',
  f: 'search',
  t: 'new-tab',
  w: 'close',
  r: 'reload',
  b: 'bold',
  i: 'italic',
  u: 'underline',
};

function hotkeyIcon(keys: readonly string[]): IconName {
  const split = splitHotkey(keys);
  if (typeof split === 'string') return 'keyboard';
  const mods = new Set(split.modifiers.map((m) => (m === 'win' ? 'cmd' : m)));
  const { key } = split;
  if (mods.size === 0 && key === 'escape') return 'escape';
  // macOS cmd+shift+3/4/5, Windows win+shift+s (written as cmd/win) and the common ctrl+alt+s tools.
  if (mods.has('cmd') && mods.has('shift') && (key === '3' || key === '4' || key === '5' || key === 's') && mods.size === 2) return 'screenshot';
  if (mods.has('ctrl') && mods.has('alt') && key === 's' && mods.size === 2) return 'screenshot';
  if ((mods.has('cmd') || mods.has('ctrl')) && mods.has('shift') && key === 'z' && mods.size === 2) return 'redo';
  if (mods.size === 1 && (mods.has('cmd') || mods.has('ctrl'))) return EDIT_SHORTCUTS[key] ?? 'keyboard';
  return 'keyboard';
}

/**
 * The icon a key gets when its author set neither `image` nor `icon`. `undefined` for openApp
 * (it gets the app's real icon as its image) and for actions not available on `platform`.
 */
export function deriveIcon(action: Action | undefined, platform: Platform = 'unsupported'): IconName | undefined {
  if (action === undefined) return undefined;
  switch (action.type) {
    case undefined: {
      const chosen = platform === 'mac' ? action.mac : platform === 'windows' ? action.windows : (action.mac ?? action.windows);
      return chosen ? deriveIcon(chosen, platform) : undefined;
    }
    case 'media':
      return MEDIA_ICONS[action.command];
    case 'openUrl':
      return 'globe';
    case 'text':
      return 'text';
    case 'shell':
      return 'terminal';
    case 'hotkey':
      return hotkeyIcon(action.keys);
    case 'openApp':
      return undefined;
    case 'multi': {
      // One icon when every step agrees (e.g. a multi of copy steps); otherwise a generic one.
      const icons = new Set(action.actions.filter((a) => a.type !== 'delay').map((a) => deriveIcon(a, platform)));
      return icons.size === 1 ? ([...icons][0] ?? 'command') : 'command';
    }
    case 'delay':
      return 'timer';
    case 'meeting':
      return MEETING_ICONS[action.command];
    case 'snippet':
      return 'snippet';
    case 'pasteClip':
      return 'clipboard';
    case 'sendClipboard':
      return 'clipboard';
    case 'sendFiles':
      return 'share';
  }
}
