// Turns an action into the exact processes to spawn. PURE: nothing is executed here.
//
// Security invariant: every script string below is a constant or is assembled only from
// whitelisted tokens (keys.ts). User-supplied values (text, app names, URLs) travel as
// environment variables or as separate argv entries, never spliced into script source.

import type { Action, BuildResult, Command, MediaCommand, Platform } from './types.ts';
import { MAC_MODIFIERS, WINDOWS_MODIFIERS, hotkeyUnavailableReason, macKey, splitHotkey, windowsKey } from './keys.ts';
import { buildMeetingCommands } from '../live/meeting.ts';

export const NOT_AVAILABLE = 'Not available on this computer';
export const UNSUPPORTED_PLATFORM = 'Unsupported platform';
/** Reply for v1.4 actions whose behaviour hasn't landed yet. */
export const NOT_IMPLEMENTED = 'Not implemented yet in this version of MobiDeck';
export const DEFAULT_MAC_MEDIA_APP = 'Music';

const OSASCRIPT = '/usr/bin/osascript';
const OPEN = '/usr/bin/open';
const POSIX_SHELL = '/bin/sh';
const POWERSHELL = 'powershell.exe';
const RUNDLL32 = 'rundll32.exe';
const POWERSHELL_FLAGS = ['-NoProfile', '-NonInteractive', '-Command'];

// `system attribute` decodes the environment as MacRoman and mangles non-ASCII text, so read
// variables through Foundation instead, which decodes UTF-8 correctly.
export const MAC_ENV_PRELUDE: readonly string[] = [
  'use framework "Foundation"',
  'use scripting additions',
  'on mdEnv(varName)',
  "return (current application's NSProcessInfo's processInfo()'s environment()'s objectForKey:varName) as text",
  'end mdEnv',
];

const MAC_MEDIA_SCRIPTS: Readonly<Record<'volumeUp' | 'volumeDown' | 'mute', string[]>> = {
  volumeUp: ['set volume output volume ((output volume of (get volume settings)) + 6)'],
  volumeDown: ['set volume output volume ((output volume of (get volume settings)) - 6)'],
  mute: ['set volume output muted (not (output muted of (get volume settings)))'],
};

// Borrow Music's dictionary so the verbs compile against a target chosen at run time;
// Spotify and other players share these Apple-event codes.
const MAC_PLAYER_VERBS: Readonly<Record<'playPause' | 'next' | 'previous', string>> = {
  playPause: 'playpause',
  next: 'next track',
  previous: 'previous track',
};

// macOS media keys (NX_KEYTYPE_*): the same events as the ⏯ ⏭ ⏮ keys on a Mac keyboard, so they
// go to whatever is playing ("Now Playing": Spotify, a browser tab, Music, …) and never launch
// an app. Posting events needs Accessibility; without it macOS drops them silently, so we check
// first and fail with the wording the executor recognises as an Accessibility block.
const MAC_MEDIA_KEY_CODES: Readonly<Record<'playPause' | 'next' | 'previous', number>> = {
  playPause: 16,
  next: 17,
  previous: 18,
};

export const MAC_MEDIA_KEY_JXA = `ObjC.import('AppKit');
ObjC.import('CoreGraphics');
ObjC.import('ApplicationServices');
function run() {
  if (!$.AXIsProcessTrusted()) throw new Error('not allowed assistive access (-25211)');
  var code = parseInt(ObjC.unwrap($.NSProcessInfo.processInfo.environment.objectForKey('MD_MEDIA_KEY')), 10);
  if (!(code >= 0 && code < 32)) throw new Error('bad MD_MEDIA_KEY');
  [true, false].forEach(function (down) {
    var event = $.NSEvent.otherEventWithTypeLocationModifierFlagsTimestampWindowNumberContextSubtypeData1Data2(
      14, $.NSMakePoint(0, 0), down ? 0xa00 : 0xb00, 0, 0, $(), 8, (code << 16) | ((down ? 0xa : 0xb) << 8), -1);
    $.CGEventPost(0, event.CGEvent);
  });
  return 'ok';
}`;

// Typing text on macOS. System Events' `keystroke` maps each character to a key on the current
// layout, so anything not on the keyboard — emoji, most symbols, other scripts — comes out as the
// wrong characters. Instead post keyboard events that carry the Unicode text itself
// (CGEventKeyboardSetUnicodeString), in chunks of whole composed characters (an emoji with a skin
// tone or a ZWJ family is never split). Return and Tab go as real keys so apps treat them as such.
// The text comes from MD_TEXT as UTF-16 bytes; it is never part of the script source.
export const MAC_TYPE_TEXT_JXA = `ObjC.import('AppKit');
ObjC.import('CoreGraphics');
ObjC.import('ApplicationServices');
ObjC.bindFunction('CGEventKeyboardSetUnicodeString', ['void', ['void *', 'unsigned long', 'void *']]);
var UTF16LE = 0x94000100;
var MAX_UNITS = 16;
function post(keyCode, chunk) {
  [true, false].forEach(function (down) {
    var event = $.CGEventCreateKeyboardEvent($(), keyCode, down);
    $.CGEventSetFlags(event, 0); // never inherit a held modifier
    if (chunk) {
      var bytes = chunk.dataUsingEncoding(UTF16LE);
      $.CGEventKeyboardSetUnicodeString(event, Number(bytes.length) / 2, bytes.bytes);
    }
    $.CGEventPost(0, event);
  });
  $.NSThread.sleepForTimeInterval(0.004);
}
function run() {
  if (!$.AXIsProcessTrusted()) throw new Error('not allowed assistive access (-25211)');
  var text = $.NSProcessInfo.processInfo.environment.objectForKey('MD_TEXT');
  var length = Number(text.length); // the bridge hands numbers back as strings
  var start = 0, i = 0;
  function flush(end) { if (end > start) post(0, text.substringWithRange($.NSMakeRange(start, end - start))); }
  while (i < length) {
    var range = text.rangeOfComposedCharacterSequenceAtIndex(i);
    var end = Number(range.location) + Number(range.length);
    var ch = ObjC.unwrap(text.substringWithRange(range));
    if (ch === '\\n' || ch === '\\r' || ch === '\\r\\n' || ch === '\\t') {
      flush(i);
      post(ch === '\\t' ? 48 : 36);
      start = end;
    } else if (end - start > MAX_UNITS) {
      flush(i);
      start = i;
    }
    i = end;
  }
  flush(length);
  return 'ok';
}`;

// Virtual-key codes for media keys, sent through WScript.Shell.
const WINDOWS_MEDIA_CHARS: Readonly<Record<MediaCommand, number>> = {
  playPause: 179,
  next: 176,
  previous: 177,
  volumeUp: 175,
  volumeDown: 174,
  mute: 173,
};

export const WINDOWS_SENDKEYS_SCRIPT = 'Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait($env:MD_KEYS)';
export const WINDOWS_START_APP_SCRIPT = 'Start-Process -FilePath $env:MD_APP';

export function buildCommands(action: Action, platform: Platform): BuildResult {
  if (platform === 'unsupported') return { ok: false, message: UNSUPPORTED_PLATFORM };
  return build(action, platform);
}

function build(action: Action, platform: 'mac' | 'windows'): BuildResult {
  if (action.type === undefined) {
    const chosen = platform === 'mac' ? action.mac : action.windows;
    return chosen ? build(chosen, platform) : { ok: false, message: NOT_AVAILABLE };
  }
  if (action.type === 'multi') {
    const commands: Command[] = [];
    // v1.4: `delay` steps add to the pause before the next real step (a trailing one is dropped).
    let pendingDelay = 0;
    let stepIndex = 0;
    for (const child of action.actions) {
      if (child.type === 'delay') {
        pendingDelay += child.ms;
        continue;
      }
      // Resolve everything up front: a multi that can't fully run shouldn't half-run.
      const built = build(child, platform);
      if (!built.ok) return built;
      const [first, ...rest] = built.commands;
      const pause = stepIndex > 0 ? action.delayMs + pendingDelay : pendingDelay;
      if (first) commands.push(pause > 0 ? { ...first, delayBeforeMs: (first.delayBeforeMs ?? 0) + pause } : first);
      commands.push(...rest);
      pendingDelay = 0;
      stepIndex++;
    }
    return { ok: true, commands };
  }
  if (action.type === 'delay') return { ok: false, message: 'A delay is only valid inside a multi action' };
  // v1.4 contracts whose behaviour lands with its feature track (see protocol/v1.4-plan.md).
  // `snippet` / `pasteClip` are turned into plain actions by actions/prepare.ts before this.
  if (action.type === 'meeting') return buildMeetingCommands(action, platform);
  if (action.type === 'snippet' || action.type === 'pasteClip') return { ok: false, message: NOT_IMPLEMENTED };
  // v1.6: run by the relay service (server.ts), never as a process.
  if (action.type === 'sendClipboard' || action.type === 'sendFiles') return { ok: false, message: NOT_AVAILABLE };
  const single = platform === 'mac' ? buildMac(action) : buildWindows(action);
  return typeof single === 'string' ? { ok: false, message: single } : { ok: true, commands: [single] };
}

type LeafAction = Exclude<Action, { type: 'multi' | 'delay' | 'meeting' | 'snippet' | 'pasteClip' | 'sendClipboard' | 'sendFiles' } | { type?: undefined }>;

function osascript(lines: string[], env: Record<string, string> = {}): Command {
  return { file: OSASCRIPT, args: lines.flatMap((line) => ['-e', line]), env };
}

function powershell(script: string, env: Record<string, string> = {}): Command {
  return { file: POWERSHELL, args: [...POWERSHELL_FLAGS, script], env };
}

function buildMac(action: LeafAction): Command | string {
  switch (action.type) {
    case 'hotkey': {
      const split = splitHotkey(action.keys);
      if (typeof split === 'string') return `Invalid hotkey: ${split}`;
      const reason = hotkeyUnavailableReason(split, 'mac');
      const key = macKey(split.key);
      if (reason || !key) return `${NOT_AVAILABLE}: ${reason ?? split.key}`;
      const verb = 'keystroke' in key ? `keystroke "${key.keystroke}"` : `key code ${key.keyCode}`;
      const mods = [...new Set(split.modifiers.map((m) => MAC_MODIFIERS[m]))];
      const using = mods.length > 0 ? ` using {${mods.join(', ')}}` : '';
      return osascript([`tell application "System Events" to ${verb}${using}`]);
    }
    case 'text':
      return { file: OSASCRIPT, args: ['-l', 'JavaScript', '-e', MAC_TYPE_TEXT_JXA], env: { MD_TEXT: action.text } };
    case 'openUrl':
      return { file: OPEN, args: [action.url], env: {} };
    case 'openApp':
      return { file: OPEN, args: ['-a', action.app], env: {} };
    case 'media': {
      if (action.command === 'volumeUp' || action.command === 'volumeDown' || action.command === 'mute') {
        return osascript(MAC_MEDIA_SCRIPTS[action.command]);
      }
      if (action.app === undefined) {
        // No player named: behave like the keyboard's media keys (controls what's playing).
        return { file: OSASCRIPT, args: ['-l', 'JavaScript', '-e', MAC_MEDIA_KEY_JXA], env: { MD_MEDIA_KEY: String(MAC_MEDIA_KEY_CODES[action.command]) } };
      }
      return osascript(
        [
          ...MAC_ENV_PRELUDE,
          'set mdApp to mdEnv("MD_APP")',
          'using terms from application "Music"',
          `tell application mdApp to ${MAC_PLAYER_VERBS[action.command]}`,
          'end using terms from',
        ],
        { MD_APP: action.app },
      );
    }
    case 'shell':
      // The one deliberate shell: the command is the user's own config, not phone input.
      return { file: POSIX_SHELL, args: ['-c', action.command], env: {} };
  }
}

function buildWindows(action: LeafAction): Command | string {
  switch (action.type) {
    case 'hotkey': {
      const split = splitHotkey(action.keys);
      if (typeof split === 'string') return `Invalid hotkey: ${split}`;
      const reason = hotkeyUnavailableReason(split, 'windows');
      const key = windowsKey(split.key);
      if (reason || key === undefined) return `${NOT_AVAILABLE}: ${reason ?? split.key}`;
      const prefix = [...new Set(split.modifiers.map((m) => WINDOWS_MODIFIERS[m] ?? ''))].join('');
      return powershell(WINDOWS_SENDKEYS_SCRIPT, { MD_KEYS: `${prefix}${key}` });
    }
    case 'text':
      return powershell(WINDOWS_SENDKEYS_SCRIPT, { MD_KEYS: escapeSendKeysText(action.text) });
    case 'openUrl':
      return { file: RUNDLL32, args: ['url.dll,FileProtocolHandler', action.url], env: {} };
    case 'openApp':
      return powershell(WINDOWS_START_APP_SCRIPT, { MD_APP: action.app });
    case 'media':
      // The `app` field is ignored on Windows: media keys go to whichever player has the session.
      return powershell(`(New-Object -ComObject WScript.Shell).SendKeys([char]${WINDOWS_MEDIA_CHARS[action.command]})`);
    case 'shell':
      return powershell(action.command);
  }
}

/** Makes literal text safe for SendKeys, where + ^ % ~ ( ) { } [ ] are control syntax. */
export function escapeSendKeysText(text: string): string {
  let out = '';
  for (const ch of text.replace(/\r\n?/g, '\n')) {
    if ('+^%~(){}[]'.includes(ch)) out += `{${ch}}`;
    else if (ch === '\n') out += '{ENTER}';
    else if (ch === '\t') out += '{TAB}';
    else if (ch < ' ' || ch === '\u007f') continue; // other control chars have no sensible keystroke
    else out += ch;
  }
  return out;
}
