// The window's action picker: a fixed catalogue of user-level actions ("Play/Pause", "Lock
// screen", "Keyboard shortcut…"), and the ONLY place a key's action is built from what the window
// sends. PURE: no I/O.
//
// Security: the window never sends an action object. It sends a catalogue entry id plus a few
// typed parameters (a label, a URL, recorded key names, …); every action below is assembled here,
// from constants and from parameters that were checked first. A file/folder path is accepted only
// when the main process itself got it from the native dialog (see `findPickedPath`).

import type { LiveKeyConfig, ToggleConfig } from './live/config.ts';
import type { Action, MediaCommand, MeetingApp, MeetingCommand } from './actions/types.ts';
import { MEETING_APP_NAMES, MEETING_SHORTCUTS } from './live/meeting.ts';
import { MAX_SHELL_LENGTH, MAX_TEXT_LENGTH, MAX_URL_LENGTH, MAX_APP_LENGTH, normaliseHttpUrl } from './actions/validate.ts';
import { DEFAULT_MULTI_DELAY_MS, MAX_CLIP_INDEX, MAX_DELAY_STEP_MS, MAX_MULTI_ACTIONS, MAX_MULTI_DELAY_MS, MAX_MULTI_TOTAL_DELAY_MS } from './actions/validate.ts';
import { hotkeyUnavailableReason, splitHotkey } from './actions/keys.ts';
import { deriveIcon } from './icons.ts';
import type { IconName } from './icons.ts';
import { slugify } from './profile-editor.ts';
import type { PlatformKey } from './profile-editor.ts';

export type CategoryId = 'media' | 'sound' | 'system' | 'custom' | 'advanced' | 'live' | 'meeting' | 'clipboard' | 'relay';
/** Which form the window shows before adding (every form also has a label field). */
export type ActionForm = 'none' | 'media' | 'shortcut' | 'text' | 'url' | 'path' | 'shell' | 'snippet' | 'clip' | 'peer';

export const CATEGORIES: ReadonlyArray<{ id: CategoryId; name: string }> = [
  { id: 'media', name: 'Media' },
  { id: 'sound', name: 'Sound' },
  { id: 'system', name: 'System' },
  { id: 'custom', name: 'Custom' },
  { id: 'advanced', name: 'Advanced' },
  // v1.4 (track T1)
  { id: 'live', name: 'Live & toggles' },
  { id: 'meeting', name: 'Meetings' },
  { id: 'clipboard', name: 'Clipboard & snippets' },
  // v1.6
  { id: 'relay', name: 'Other computers' },
];

/** macOS players the media keys can target (Windows media keys go to whichever player is active). */
export const MEDIA_PLAYERS = ['Music', 'Spotify'] as const;
export const MAX_PARAM_LABEL = 256;
export const MAX_PICKED_PATH = 1024;

/** What the window may send with an entry id. Every field is optional and checked per entry. */
export interface ActionParams {
  label?: string;
  /** Recorded shortcut, as hotkey key names (["cmd", "shift", "4"]). */
  keys?: string[];
  text?: string;
  url?: string;
  /** A path the main process returned from its own open dialog. */
  path?: string;
  command?: string;
  /** macOS media player (one of MEDIA_PLAYERS); absent = whatever is playing (system media keys). */
  player?: string;
  /** v1.4 (T4): id of a snippet of the profile's library. */
  snippet?: string;
  /** v1.4 (T4): which recent clipboard item to paste, 1-based ("1" = newest). */
  clip?: string;
  /** v1.6: target computer, a serverId from the current peers list, or "other". */
  peer?: string;
}

export interface PickedPath {
  path: string;
  isDirectory: boolean;
}

export interface BuildContext {
  platform: PlatformKey;
  /** Only paths the main process got from its own dialog (short-lived allow-list). */
  findPickedPath(path: string): PickedPath | undefined;
  /** v1.6: the other computers the phone is connected to right now (for "Send to …" keys). */
  peers?(): ReadonlyArray<{ id: string; name: string }>;
}

/** A key ready for the profile editor: it picks the final unique id and slot. */
export interface NewKey {
  /** `<kind>-<slug>`; the editor appends `-2`, `-3`, … on collision. */
  idBase: string;
  label: string;
  icon?: IconName;
  /** What a tap runs. v1.4: absent for toggle keys (the toggle defines what runs). */
  action?: Action;
  /** v1.4 (track T1): an on/off key instead of an action. */
  toggle?: ToggleConfig;
  /** v1.4 (track T1): a self-updating key (its `action`, if any, still runs on tap). */
  live?: LiveKeyConfig;
  /** `null` turns off the automatic app picture of an openApp action that is not really an app. */
  image?: null;
}

export type BuildResult = { ok: true; key: NewKey } | { ok: false; message: string };

type PerPlatform<T> = Readonly<Partial<Record<PlatformKey, T>>>;

interface Entry {
  id: string;
  category: CategoryId;
  name: string;
  /** Platform-specific name ("Task view" on Windows). */
  names?: PerPlatform<string>;
  icon: IconName;
  defaultLabel: string;
  /** Platform-specific default label. */
  labels?: PerPlatform<string>;
  /** Short explanation shown in the list (the shortcut it sends, …). */
  hints?: PerPlatform<string>;
  form: ActionForm;
  /** Id prefix for keys made from this entry. */
  kind: string;
  /** Platforms the entry works on. */
  platforms: readonly PlatformKey[];
  build(params: ActionParams, ctx: BuildContext): BuildResult;
}

// ---------------------------------------------------------------------------------------------
// Parameter checks

// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;
// Multi-line fields: tab and newline are fine, other control characters are not.
// eslint-disable-next-line no-control-regex
const CONTROL_EXCEPT_TAB_NL = /[\u0000-\u0008\u000b-\u001f\u007f]/;

const fail = (message: string): BuildResult => ({ ok: false, message });

function labelOr(params: ActionParams, fallback: string): string {
  const label = params.label?.replace(/\s+/g, ' ').trim();
  return label ? label : fallback;
}

function key(kind: string, label: string, slugFallback: string, icon: IconName | undefined, action: Action, extra: Partial<NewKey> = {}): BuildResult {
  return { ok: true, key: { idBase: `${kind}-${slugify(label, slugFallback)}`, label, ...(icon ? { icon } : {}), action, ...extra } };
}

function mediaAction(command: MediaCommand, player: string | undefined): Action {
  // The `app` only matters on macOS; Windows sends a media key to the active player.
  return player === undefined ? { type: 'media', command } : { type: 'media', command, app: player };
}

function checkPlayer(params: ActionParams): string | undefined | false {
  if (params.player === undefined || params.player === '') return undefined;
  return (MEDIA_PLAYERS as readonly string[]).includes(params.player) ? params.player : false;
}

/** Display form of key names: "⌘⇧4" on macOS, "Ctrl+Shift+S" on Windows. */
export function formatShortcut(keys: readonly string[], platform: PlatformKey): string {
  const mac: Record<string, string> = { ctrl: '⌃', alt: '⌥', shift: '⇧', cmd: '⌘', win: '⌘' };
  const names: Record<string, string> = {
    enter: 'Enter', tab: 'Tab', space: 'Space', escape: 'Esc', backspace: 'Backspace', delete: 'Delete',
    up: '↑', down: '↓', left: '←', right: '→', home: 'Home', end: 'End', pageup: 'PgUp', pagedown: 'PgDn',
  };
  const keyName = (k: string): string => names[k] ?? k.toUpperCase();
  const order = ['ctrl', 'alt', 'shift', 'cmd', 'win'];
  const mods = keys.filter((k) => order.includes(k)).sort((a, b) => order.indexOf(a) - order.indexOf(b));
  const rest = keys.filter((k) => !order.includes(k)).map(keyName);
  if (platform === 'mac') return [...mods.map((m) => mac[m] ?? m), ...rest].join('');
  const win: Record<string, string> = { ctrl: 'Ctrl', alt: 'Alt', shift: 'Shift', cmd: 'Win', win: 'Win' };
  return [...mods.map((m) => win[m] ?? m), ...rest].join('+');
}

/** POSIX single-quoting: the only way a path reaches a shell string, and it cannot break out. */
export function shellQuote(value: string): string {
  return `'${value.replace(/'/g, `'\\''`)}'`;
}

function baseName(path: string): string {
  const parts = path.split(/[\\/]+/).filter(Boolean);
  return parts[parts.length - 1] ?? path;
}

// ---------------------------------------------------------------------------------------------
// Builders

function fixed(kind: string, icon: IconName, action: Action, fallbackLabel: string) {
  return (params: ActionParams): BuildResult => {
    const label = labelOr(params, fallbackLabel);
    return key(kind, label, kind, icon, action);
  };
}

function media(command: MediaCommand, icon: IconName, defaultLabel: string, kind: string) {
  return (params: ActionParams): BuildResult => {
    const player = checkPlayer(params);
    if (player === false) return fail(`Choose a player: ${MEDIA_PLAYERS.join(' or ')}.`);
    return key(kind, labelOr(params, defaultLabel), kind, icon, mediaAction(command, player));
  };
}

const hk = (...keys: string[]): Action => ({ type: 'hotkey', keys });
/** Windows "open" of a shell URI or CLSID through Start-Process (openApp); no app picture. */
const winOpen = (target: string): Action => ({ type: 'openApp', app: target });

function system(icon: IconName, defaultLabel: string, variant: { mac?: Action; windows?: Action }) {
  return (params: ActionParams): BuildResult => {
    const label = labelOr(params, defaultLabel);
    // The other platform's variant is written too, so a profile copied to another computer works.
    const action: Action = { ...(variant.mac ? { mac: variant.mac } : {}), ...(variant.windows ? { windows: variant.windows } : {}) };
    // A Windows openApp of a shell URI has no app picture to extract: keep the named icon.
    return key('system', label, 'system', icon, action, variant.windows?.type === 'openApp' ? { image: null } : {});
  };
}

// v1.4 (track T1): toggle and live keys. Their behaviour is defined by `toggle` / `live`, not by
// an action; see live/service.ts.

function toggle(icon: IconName, defaultLabel: string, config: ToggleConfig) {
  return (params: ActionParams): BuildResult => {
    const label = labelOr(params, defaultLabel);
    return { ok: true, key: { idBase: `toggle-${slugify(label, 'toggle')}`, label, icon, toggle: { ...config } } };
  };
}

function liveKey(icon: IconName, defaultLabel: string, live: (ctx: BuildContext) => LiveKeyConfig, action?: Action) {
  return (params: ActionParams, ctx: BuildContext): BuildResult => {
    const label = labelOr(params, defaultLabel);
    return { ok: true, key: { idBase: `live-${slugify(label, 'live')}`, label, icon, live: live(ctx), ...(action ? { action } : {}) } };
  };
}

function meeting(command: MeetingCommand, app: MeetingApp | undefined, icon: IconName, defaultLabel: string) {
  return (params: ActionParams): BuildResult => {
    const label = labelOr(params, defaultLabel);
    const action: Action = app === undefined ? { type: 'meeting', command } : { type: 'meeting', command, app };
    return key('meeting', label, 'meeting', icon, action);
  };
}

function buildShortcut(params: ActionParams, ctx: BuildContext): BuildResult {
  const keys = params.keys;
  if (!keys || keys.length === 0) return fail('Press the shortcut first.');
  const split = splitHotkey(keys);
  if (typeof split === 'string') return fail(`That shortcut can't be used: it ${split}.`);
  const reason = hotkeyUnavailableReason(split, ctx.platform);
  if (reason) return fail(`That shortcut can't be sent on this computer: ${reason}.`);
  const normalised = [...split.modifiers, split.key];
  const action: Action = { type: 'hotkey', keys: normalised };
  const label = labelOr(params, formatShortcut(normalised, ctx.platform));
  return {
    ok: true,
    key: {
      idBase: `hotkey-${normalised.map((k) => slugify(k, 'key')).join('-')}`,
      label,
      icon: deriveIcon(action, ctx.platform) ?? 'keyboard',
      // Recorded on this computer, for this computer (⌘ shortcuts mean nothing on Windows).
      action: { [ctx.platform]: action },
    },
  };
}

function buildText(params: ActionParams): BuildResult {
  const text = params.text?.replace(/\r\n?/g, '\n');
  if (!text || text.trim().length === 0) return fail('Enter the text to type.');
  if (text.length > MAX_TEXT_LENGTH) return fail(`The text can be at most ${MAX_TEXT_LENGTH} characters.`);
  if (CONTROL_EXCEPT_TAB_NL.test(text)) return fail('The text contains control characters.');
  const firstLine = text.trim().split('\n')[0] ?? '';
  return key('text', labelOr(params, firstLine.length > 0 ? firstLine : 'Text'), 'text', 'text', { type: 'text', text });
}

function buildUrl(params: ActionParams): BuildResult {
  const raw = params.url?.trim() ?? '';
  if (raw.length === 0) return fail('Enter a web address.');
  if (raw.length > MAX_URL_LENGTH) return fail(`Web addresses can be at most ${MAX_URL_LENGTH} characters.`);
  // "example.com" is what people type: assume https.
  const withScheme = /^[a-z][a-z0-9+.-]*:/i.test(raw) ? raw : `https://${raw}`;
  const url = normaliseHttpUrl(withScheme);
  if (!url) return fail('Enter a web address starting with http:// or https://.');
  const host = new URL(url).hostname.replace(/^www\./, '');
  return key('url', labelOr(params, host), 'link', 'globe', { type: 'openUrl', url });
}

function buildPath(params: ActionParams, ctx: BuildContext): BuildResult {
  if (!params.path) return fail('Choose a file or folder first.');
  const picked = ctx.findPickedPath(params.path);
  if (!picked) return fail('Choose the file or folder again (only paths from the Choose… dialog can be used).');
  const { path, isDirectory } = picked;
  const name = baseName(path).replace(/\.app$/i, '');
  const label = labelOr(params, name);
  if (ctx.platform === 'mac') {
    // An application bundle opens as an app, with its own icon.
    if (isDirectory && /\.app\/?$/i.test(path)) return key('app', label, 'app', undefined, { mac: { type: 'openApp', app: path } });
    // `open -a` only opens applications, so documents and folders go through /usr/bin/open,
    // with the dialog's path single-quoted (the one shell string here, and it cannot break out).
    return key('open', label, 'path', isDirectory ? 'folder' : 'file', { mac: { type: 'shell', command: `/usr/bin/open -- ${shellQuote(path)}` } });
  }
  // Windows: Start-Process opens a file with its default app and a folder in Explorer.
  if (path.length > MAX_APP_LENGTH) return fail(`That path is too long (at most ${MAX_APP_LENGTH} characters on Windows).`);
  return key('open', label, 'path', isDirectory ? 'folder' : 'file', { windows: { type: 'openApp', app: path } }, { image: null });
}

function buildShell(params: ActionParams, ctx: BuildContext): BuildResult {
  const command = params.command?.replace(/\r\n?/g, '\n') ?? '';
  if (command.trim().length === 0) return fail('Enter a command.');
  if (command.length > MAX_SHELL_LENGTH) return fail(`Commands can be at most ${MAX_SHELL_LENGTH} characters.`);
  if (CONTROL_EXCEPT_TAB_NL.test(command)) return fail('The command contains control characters.');
  const firstWord = command.trim().split(/\s+/)[0] ?? 'command';
  return key('shell', labelOr(params, baseName(firstWord)), 'command', 'terminal', { [ctx.platform]: { type: 'shell', command } });
}

// v1.4 (T4). The snippet id is checked against the profile's library when the edit is validated.
const SNIPPET_ID = /^[A-Za-z0-9_-]{1,64}$/;

function buildSnippet(params: ActionParams): BuildResult {
  const id = params.snippet;
  if (!id) return fail('Choose a snippet first (add one under Snippets if the list is empty).');
  if (!SNIPPET_ID.test(id)) return fail('That snippet is not in the list.');
  return key('snippet', labelOr(params, 'Snippet'), 'snippet', 'snippet', { type: 'snippet', snippet: id });
}

function buildPasteClip(params: ActionParams): BuildResult {
  const raw = params.clip ?? '1';
  const n = /^[1-9][0-9]?$/.test(raw) ? Number(raw) : NaN;
  if (!(n >= 1 && n <= MAX_CLIP_INDEX + 1)) return fail(`Choose a clipboard item from 1 to ${MAX_CLIP_INDEX + 1}.`);
  return key('clip', labelOr(params, `Clip ${n}`), 'clip', 'clipboard', { type: 'pasteClip', index: n - 1 });
}

// v1.6: send to another computer through the phone. The target is "other" (the only other
// computer) or one picked from the CURRENT peers list; its id and name are stored in the action.
const SERVER_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function relay(type: 'sendClipboard' | 'sendFiles', kind: string, icon: IconName, defaultLabel: string) {
  return (params: ActionParams, ctx: BuildContext): BuildResult => {
    const choice = params.peer === undefined || params.peer === '' ? 'other' : params.peer;
    if (choice === 'other') return key(kind, labelOr(params, defaultLabel), kind, icon, { type, to: 'other' });
    if (!SERVER_ID.test(choice)) return fail('Choose a computer from the list.');
    const peer = ctx.peers?.().find((p) => p.id.toLowerCase() === choice.toLowerCase());
    if (!peer) return fail('That computer is no longer connected to your phone. Choose another, or “Other computer”.');
    const toName = peer.name.replace(/[\u0000-\u001f\u007f]/g, ' ').trim().slice(0, 64) || 'Computer';
    return key(kind, labelOr(params, `${defaultLabel.split(' ')[0]} → ${toName}`.slice(0, 24)), kind, icon, { type, to: peer.id.toLowerCase(), toName });
  };
}

// ---------------------------------------------------------------------------------------------
// The catalogue

const BOTH: readonly PlatformKey[] = ['mac', 'windows'];
const MAC_ONLY: readonly PlatformKey[] = ['mac'];

// Windows targets for things SendKeys cannot press (it has no Windows key): shell URIs opened with
// Start-Process. Both are standard Windows 10/11 URIs.
const WINDOWS_SNIP = 'ms-screenclip:';
const WINDOWS_TASK_VIEW = 'shell:::{3080F90E-D7AD-11D9-BD98-0000947B0257}';
const WINDOWS_SHOW_DESKTOP = 'shell:::{3080F90D-D7AD-11D9-BD98-0000947B0257}';
// Quoted so PowerShell passes "user32.dll,LockWorkStation" as one argument.
const WINDOWS_LOCK = "rundll32.exe 'user32.dll,LockWorkStation'";
// Display power (macOS). Sleeping the display keeps the Mac awake; if "Require password after
// screen saver begins or display is turned off" is on, it also locks.
export const MAC_SLEEP_DISPLAY = '/usr/bin/pmset displaysleepnow';
// Declares user activity for 2 s: turns the display on (at the login prompt when locked), ready
// for Touch ID / Apple Watch. Never types or enters a password.
export const MAC_WAKE_DISPLAY = '/usr/bin/caffeinate -u -t 2';
// Keep awake is a toggle: one press starts a caffeinate with this exact argument list (our
// marker), the next press stops it. Capped at 12 h so a forgotten toggle can't run forever.
export const MAC_KEEP_AWAKE_ARGS = '-dimsu -t 43200';
export const MAC_KEEP_AWAKE =
  `if /usr/bin/pkill -f -x '/usr/bin/caffeinate ${MAC_KEEP_AWAKE_ARGS}'; then :; ` +
  `else /usr/bin/nohup /usr/bin/caffeinate ${MAC_KEEP_AWAKE_ARGS} >/dev/null 2>&1 & fi`;

const LIVE_ENTRIES: readonly Entry[] = [
  { id: 'live-cpu', category: 'live', name: 'CPU load', icon: 'cpu', defaultLabel: 'CPU', form: 'none', kind: 'live', platforms: BOTH, hints: { mac: 'Live % · gauge', windows: 'Live % · gauge' }, build: liveKey('cpu', 'CPU', () => ({ source: 'cpu' })) },
  { id: 'live-memory', category: 'live', name: 'Memory in use', icon: 'memory', defaultLabel: 'RAM', form: 'none', kind: 'live', platforms: BOTH, hints: { mac: 'Live % · gauge', windows: 'Live % · gauge' }, build: liveKey('memory', 'RAM', () => ({ source: 'memory' })) },
  { id: 'live-battery', category: 'live', name: 'Battery', icon: 'battery', defaultLabel: 'Battery', form: 'none', kind: 'live', platforms: BOTH, hints: { mac: 'Level · charging', windows: 'Level · charging' }, build: liveKey('battery', 'Battery', () => ({ source: 'battery' })) },
  { id: 'live-clock', category: 'live', name: 'Clock', icon: 'clock', defaultLabel: 'Clock', form: 'none', kind: 'live', platforms: BOTH, hints: { mac: 'Time and date', windows: 'Time and date' }, build: liveKey('clock', 'Clock', () => ({ source: 'clock' })) },
  {
    id: 'live-now-playing', category: 'live', name: 'Now playing', icon: 'music', defaultLabel: 'Now playing', form: 'none', kind: 'live', platforms: MAC_ONLY,
    hints: { mac: 'Spotify / Music · artwork · tap = play/pause' },
    build: liveKey('music', 'Now playing', () => ({ source: 'nowPlaying' }), { type: 'media', command: 'playPause' }),
  },
  {
    id: 'live-unread-mail', category: 'live', name: 'Unread mail', icon: 'mail', defaultLabel: 'Mail', form: 'none', kind: 'live', platforms: BOTH,
    hints: { mac: 'Mail, while it is open', windows: 'Outlook, while it is open' },
    build: liveKey('mail', 'Mail', (ctx) => (ctx.platform === 'windows' ? { source: 'unreadMail', app: 'Outlook' } : { source: 'unreadMail' })),
  },
  { id: 'toggle-mute', category: 'live', name: 'Mute (on/off)', icon: 'volume', defaultLabel: 'Sound', form: 'none', kind: 'toggle', platforms: BOTH, hints: { mac: 'Lit while muted', windows: 'Mute key (no state)' }, build: toggle('volume', 'Sound', { builtin: 'mute', onLabel: 'Muted', onIcon: 'mute' }) },
  { id: 'toggle-mic', category: 'live', name: 'Microphone (on/off)', icon: 'mic', defaultLabel: 'Mic', form: 'none', kind: 'toggle', platforms: MAC_ONLY, hints: { mac: 'Input volume 0 · lit while muted' }, build: toggle('mic', 'Mic', { builtin: 'micMute', onLabel: 'Mic off', onIcon: 'mic-off' }) },
  { id: 'toggle-focus', category: 'live', name: 'Focus / Do Not Disturb', icon: 'bell', defaultLabel: 'Focus', form: 'none', kind: 'toggle', platforms: MAC_ONLY, hints: { mac: 'Shows Focus (needs Full Disk Access)' }, build: toggle('bell', 'Focus', { builtin: 'doNotDisturb', onLabel: 'Focus on', onIcon: 'bell-off' }) },
];

const MEETING_COMMAND_LOOK: Readonly<Record<MeetingCommand, { icon: IconName; name: string; label: string }>> = {
  toggleMute: { icon: 'mic-off', name: 'mute', label: 'Mute' },
  toggleVideo: { icon: 'camera-off', name: 'camera', label: 'Camera' },
  raiseHand: { icon: 'hand', name: 'raise hand', label: 'Hand' },
  leave: { icon: 'phone-off', name: 'leave', label: 'Leave' },
};

/** One entry per app and command it has a shortcut for; hints show the shortcut sent. */
function meetingAppEntries(app: MeetingApp): Entry[] {
  const shortcuts = MEETING_SHORTCUTS[app];
  return (Object.keys(MEETING_COMMAND_LOOK) as MeetingCommand[]).flatMap((command) => {
    const mac = shortcuts.mac[command];
    const windows = shortcuts.windows[command];
    if (!mac && !windows) return [];
    const look = MEETING_COMMAND_LOOK[command];
    const appName = MEETING_APP_NAMES[app];
    const short = app === 'meet' ? 'Meet' : appName.replace(/^Microsoft /, '');
    const hints = { ...(mac ? { mac: formatShortcut(mac, 'mac') } : {}), ...(windows ? { windows: formatShortcut(windows, 'windows') } : {}) };
    const platforms = (['mac', 'windows'] as const).filter((p) => shortcuts[p][command] !== undefined);
    return [{
      id: `meeting-${app}-${command === 'toggleMute' ? 'mute' : command === 'toggleVideo' ? 'camera' : command === 'raiseHand' ? 'hand' : 'leave'}`,
      category: 'meeting' as const, name: `${appName}: ${look.name}`, icon: look.icon, defaultLabel: `${short} ${look.label}`.slice(0, 24),
      hints, form: 'none' as const, kind: 'meeting', platforms,
      build: meeting(command, app, look.icon, `${short} ${look.label}`.slice(0, 24)),
    }];
  });
}

const MEETING_ENTRIES: readonly Entry[] = [
  // Whichever of Zoom / Teams is running; the toggles light up where Zoom lets us read its state.
  { id: 'meeting-mute', category: 'meeting', name: 'Mic mute (Zoom or Teams)', icon: 'mic', defaultLabel: 'Mic', form: 'none', kind: 'toggle', platforms: BOTH, hints: { mac: 'Lit while muted (Zoom)', windows: 'Zoom or Teams' }, build: toggle('mic', 'Mic', { builtin: 'meetingMute', onLabel: 'Muted', onIcon: 'mic-off' }) },
  { id: 'meeting-camera', category: 'meeting', name: 'Camera (Zoom or Teams)', icon: 'camera', defaultLabel: 'Camera', form: 'none', kind: 'toggle', platforms: BOTH, hints: { mac: 'Lit while on (Zoom)', windows: 'Zoom or Teams' }, build: toggle('camera', 'Camera', { builtin: 'meetingCamera', onLabel: 'Camera on' }) },
  { id: 'meeting-hand', category: 'meeting', name: 'Raise hand (Zoom or Teams)', icon: 'hand', defaultLabel: 'Hand', form: 'none', kind: 'toggle', platforms: BOTH, hints: { mac: 'Lit while raised (Zoom)', windows: 'Zoom or Teams' }, build: toggle('hand', 'Hand', { builtin: 'meetingHand', onLabel: 'Hand up' }) },
  { id: 'meeting-leave', category: 'meeting', name: 'Leave meeting (Zoom or Teams)', icon: 'phone-off', defaultLabel: 'Leave', form: 'none', kind: 'meeting', platforms: BOTH, hints: { mac: 'Zoom asks to confirm', windows: 'Zoom asks to confirm' }, build: meeting('leave', undefined, 'phone-off', 'Leave') },
  ...meetingAppEntries('zoom'),
  ...meetingAppEntries('teams'),
  ...meetingAppEntries('meet'),
];

const ENTRIES: readonly Entry[] = [
  // Media (the media action works on both; the macOS player can be chosen).
  { id: 'play-pause', category: 'media', name: 'Play/Pause', icon: 'play-pause', defaultLabel: 'Play/Pause', form: 'media', kind: 'media', platforms: BOTH, build: media('playPause', 'play-pause', 'Play/Pause', 'media') },
  { id: 'next-track', category: 'media', name: 'Next track', icon: 'next', defaultLabel: 'Next', form: 'media', kind: 'media', platforms: BOTH, build: media('next', 'next', 'Next', 'media') },
  { id: 'previous-track', category: 'media', name: 'Previous track', icon: 'previous', defaultLabel: 'Previous', form: 'media', kind: 'media', platforms: BOTH, build: media('previous', 'previous', 'Previous', 'media') },
  // Sound
  { id: 'volume-up', category: 'sound', name: 'Volume up', icon: 'volume-up', defaultLabel: 'Vol +', form: 'none', kind: 'sound', platforms: BOTH, build: fixed('sound', 'volume-up', { type: 'media', command: 'volumeUp' }, 'Vol +') },
  { id: 'volume-down', category: 'sound', name: 'Volume down', icon: 'volume-down', defaultLabel: 'Vol -', form: 'none', kind: 'sound', platforms: BOTH, build: fixed('sound', 'volume-down', { type: 'media', command: 'volumeDown' }, 'Vol -') },
  { id: 'mute', category: 'sound', name: 'Mute', icon: 'mute', defaultLabel: 'Mute', form: 'none', kind: 'sound', platforms: BOTH, build: fixed('sound', 'mute', { type: 'media', command: 'mute' }, 'Mute') },
  // System (per-platform variants, like the example profile)
  {
    id: 'screenshot-area', category: 'system', name: 'Screenshot (selection)', icon: 'screenshot', defaultLabel: 'Screenshot', form: 'none', kind: 'system', platforms: BOTH,
    hints: { mac: '⌘⇧4', windows: 'Snipping (Win+Shift+S)' },
    build: system('screenshot', 'Screenshot', { mac: hk('cmd', 'shift', '4'), windows: winOpen(WINDOWS_SNIP) }),
  },
  {
    id: 'screenshot-full', category: 'system', name: 'Screenshot (full screen)', icon: 'screenshot', defaultLabel: 'Full screen', form: 'none', kind: 'system', platforms: MAC_ONLY,
    hints: { mac: '⌘⇧3' },
    build: system('screenshot', 'Full screen', { mac: hk('cmd', 'shift', '3') }),
  },
  {
    id: 'lock-screen', category: 'system', name: 'Lock screen', icon: 'lock', defaultLabel: 'Lock', form: 'none', kind: 'system', platforms: BOTH,
    hints: { mac: '⌃⌘Q', windows: 'Locks the PC' },
    build: system('lock', 'Lock', { mac: hk('cmd', 'ctrl', 'q'), windows: { type: 'shell', command: WINDOWS_LOCK } }),
  },
  {
    id: 'sleep-display', category: 'system', name: 'Sleep display', icon: 'sleep', defaultLabel: 'Display off', form: 'none', kind: 'system', platforms: MAC_ONLY,
    hints: { mac: 'Screen off' },
    build: system('sleep', 'Display off', { mac: { type: 'shell', command: MAC_SLEEP_DISPLAY } }),
  },
  {
    id: 'wake-display', category: 'system', name: 'Wake display', icon: 'brightness-up', defaultLabel: 'Wake', form: 'none', kind: 'system', platforms: MAC_ONLY,
    hints: { mac: 'Screen on' },
    build: system('brightness-up', 'Wake', { mac: { type: 'shell', command: MAC_WAKE_DISPLAY } }),
  },
  {
    // v1.4: a toggle key, lit while the marked caffeinate runs (live/toggles.ts reads it).
    id: 'keep-awake', category: 'system', name: 'Keep awake (on/off)', icon: 'coffee', defaultLabel: 'Keep awake', form: 'none', kind: 'toggle', platforms: MAC_ONLY,
    hints: { mac: 'On/off · 12 h max · lit while on' },
    build: toggle('coffee', 'Keep awake', { builtin: 'keepAwake', onLabel: 'Awake' }),
  },
  {
    id: 'mission-control', category: 'system', name: 'Mission Control', names: { windows: 'Task view' }, icon: 'mission-control', defaultLabel: 'Mission Ctrl', labels: { windows: 'Task view' }, form: 'none', kind: 'system', platforms: BOTH,
    hints: { mac: '⌃↑', windows: 'Win+Tab' },
    build: (params, ctx) => system('mission-control', ctx.platform === 'windows' ? 'Task view' : 'Mission Ctrl', { mac: hk('ctrl', 'up'), windows: winOpen(WINDOWS_TASK_VIEW) })(params),
  },
  {
    id: 'show-desktop', category: 'system', name: 'Show desktop', icon: 'window', defaultLabel: 'Desktop', form: 'none', kind: 'system', platforms: BOTH,
    hints: { mac: 'F11', windows: 'Win+D' },
    build: system('window', 'Desktop', { mac: hk('f11'), windows: winOpen(WINDOWS_SHOW_DESKTOP) }),
  },
  {
    id: 'emoji', category: 'system', name: 'Emoji & symbols', icon: 'emoji', defaultLabel: 'Emoji', form: 'none', kind: 'system', platforms: MAC_ONLY,
    hints: { mac: '⌃⌘Space' },
    build: system('emoji', 'Emoji', { mac: hk('cmd', 'ctrl', 'space') }),
  },
  {
    id: 'search', category: 'system', name: 'Spotlight', names: { windows: 'Start / Search' }, icon: 'search', defaultLabel: 'Spotlight', labels: { windows: 'Search' }, form: 'none', kind: 'system', platforms: BOTH,
    hints: { mac: '⌘Space', windows: 'Ctrl+Esc' },
    build: (params, ctx) => system('search', ctx.platform === 'windows' ? 'Search' : 'Spotlight', { mac: hk('cmd', 'space'), windows: hk('ctrl', 'escape') })(params),
  },
  // Custom: forms
  { id: 'shortcut', category: 'custom', name: 'Keyboard shortcut…', icon: 'keyboard', defaultLabel: 'Shortcut', form: 'shortcut', kind: 'hotkey', platforms: BOTH, build: buildShortcut },
  { id: 'type-text', category: 'custom', name: 'Type text…', icon: 'text', defaultLabel: 'Text', form: 'text', kind: 'text', platforms: BOTH, build: buildText },
  { id: 'open-website', category: 'custom', name: 'Open website…', icon: 'globe', defaultLabel: 'Website', form: 'url', kind: 'url', platforms: BOTH, build: buildUrl },
  { id: 'open-path', category: 'custom', name: 'Open file or folder…', icon: 'folder', defaultLabel: 'Open', form: 'path', kind: 'open', platforms: BOTH, build: buildPath },
  // Advanced
  { id: 'shell-command', category: 'advanced', name: 'Run shell command…', icon: 'terminal', defaultLabel: 'Command', form: 'shell', kind: 'shell', platforms: BOTH, build: buildShell },
  // v1.4 (track T1)
  ...LIVE_ENTRIES,
  ...MEETING_ENTRIES,
  // v1.4 (T4) Clipboard & snippets
  { id: 'snippet', category: 'clipboard', name: 'Snippet…', icon: 'snippet', defaultLabel: 'Snippet', form: 'snippet', kind: 'snippet', platforms: BOTH, hints: { mac: 'Types a saved text', windows: 'Types a saved text' }, build: buildSnippet },
  { id: 'paste-clip', category: 'clipboard', name: 'Paste recent clipboard item…', icon: 'clipboard', defaultLabel: 'Clip 1', form: 'clip', kind: 'clip', platforms: BOTH, hints: { mac: 'Needs clipboard history', windows: 'Needs clipboard history' }, build: buildPasteClip },
  // v1.6 Other computers (through the phone)
  { id: 'send-clipboard', category: 'relay', name: 'Send clipboard to…', icon: 'clipboard', defaultLabel: 'Send clip', form: 'peer', kind: 'send', platforms: BOTH, hints: { mac: 'Copy here, paste there', windows: 'Copy here, paste there' }, build: relay('sendClipboard', 'send', 'clipboard', 'Send clip') },
  { id: 'send-files', category: 'relay', name: 'Send files to…', icon: 'share', defaultLabel: 'Send files', form: 'peer', kind: 'send', platforms: BOTH, hints: { mac: 'Opens a file picker here', windows: 'Opens a file picker here' }, build: relay('sendFiles', 'send', 'share', 'Send files') },
];

const BY_ID: ReadonlyMap<string, Entry> = new Map(ENTRIES.map((e) => [e.id, e]));

export const CATALOG_ENTRY_IDS: readonly string[] = ENTRIES.map((e) => e.id);

export function catalogEntryPlatforms(entryId: string): readonly PlatformKey[] | undefined {
  return BY_ID.get(entryId)?.platforms;
}

/** Builds the key for a catalogue entry. Unknown ids, other-platform-only entries and bad params fail. */
export function buildCatalogKey(entryId: string, params: ActionParams, ctx: BuildContext): BuildResult {
  const entry = BY_ID.get(entryId);
  if (!entry) return fail('That action is not in the list.');
  if (!entry.platforms.includes(ctx.platform)) return fail(`“${entry.name}” is not available on ${ctx.platform === 'mac' ? 'macOS' : 'Windows'}.`);
  return entry.build(params, ctx);
}

// ---------------------------------------------------------------------------------------------
// What the window gets (no actions, just what to show).

export interface ActionEntryView {
  id: string;
  name: string;
  icon: IconName;
  defaultLabel: string;
  form: ActionForm;
  hint?: string;
  available: boolean;
}

export interface ActionCategoryView {
  id: CategoryId;
  name: string;
  entries: ActionEntryView[];
}

export interface ActionCatalogView {
  platform: PlatformKey | 'unsupported';
  categories: ActionCategoryView[];
  players: string[];
  limits: { label: number; text: number; url: number; command: number };
  /** v1.4 (T2): limits of the multi-step editor (steps include pauses; all values in ms). */
  multiStep: { maxSteps: number; maxDelayMs: number; maxStepDelayMs: number; maxTotalDelayMs: number; defaultDelayMs: number };
}

export function actionCatalogView(platform: PlatformKey | 'unsupported', maxLabel: number): ActionCatalogView {
  const pick = <T>(map: PerPlatform<T> | undefined): T | undefined => (platform === 'unsupported' ? undefined : map?.[platform]);
  return {
    platform,
    categories: CATEGORIES.map((c) => ({
      id: c.id,
      name: c.name,
      entries: ENTRIES.filter((e) => e.category === c.id).map((e) => {
        const hint = pick(e.hints);
        return {
          id: e.id,
          name: pick(e.names) ?? e.name,
          icon: e.icon,
          defaultLabel: pick(e.labels) ?? e.defaultLabel,
          form: e.form,
          ...(hint ? { hint } : {}),
          available: platform !== 'unsupported' && e.platforms.includes(platform),
        };
      }),
    })),
    players: [...MEDIA_PLAYERS],
    limits: { label: maxLabel, text: MAX_TEXT_LENGTH, url: MAX_URL_LENGTH, command: MAX_SHELL_LENGTH },
    multiStep: {
      maxSteps: MAX_MULTI_ACTIONS,
      maxDelayMs: MAX_MULTI_DELAY_MS,
      maxStepDelayMs: MAX_DELAY_STEP_MS,
      maxTotalDelayMs: MAX_MULTI_TOTAL_DELAY_MS,
      defaultDelayMs: DEFAULT_MULTI_DELAY_MS,
    },
  };
}

// ---------------------------------------------------------------------------------------------
// IPC input check for the parameters (shape only; the builders check meaning).

const PARAM_LIMITS: Readonly<Record<Exclude<keyof ActionParams, 'keys'>, number>> = {
  label: MAX_PARAM_LABEL,
  text: MAX_TEXT_LENGTH,
  url: MAX_URL_LENGTH,
  path: MAX_PICKED_PATH,
  command: MAX_SHELL_LENGTH,
  player: 32,
  snippet: 64,
  clip: 2,
  peer: 36,
};
const SINGLE_LINE = new Set(['label', 'url', 'path', 'player', 'peer']);

/** Returns the params, or undefined for anything malformed or any field that isn't a known param. */
export function parseActionParams(input: unknown): ActionParams | undefined {
  if (input === undefined) return {};
  if (typeof input !== 'object' || input === null || Array.isArray(input)) return undefined;
  const out: ActionParams = {};
  for (const [name, value] of Object.entries(input as Record<string, unknown>)) {
    if (value === undefined) continue;
    if (name === 'keys') {
      if (!Array.isArray(value) || value.length === 0 || value.length > 6) return undefined;
      if (!value.every((k): k is string => typeof k === 'string' && k.length > 0 && k.length <= 16 && !CONTROL_CHARS.test(k))) return undefined;
      out.keys = value.map((k) => k.toLowerCase());
      continue;
    }
    if (!Object.hasOwn(PARAM_LIMITS, name)) return undefined; // e.g. a raw `action`: never accepted
    const field = name as Exclude<keyof ActionParams, 'keys'>;
    if (typeof value !== 'string' || value.length > PARAM_LIMITS[field]) return undefined;
    if ((SINGLE_LINE.has(field) ? CONTROL_CHARS : CONTROL_EXCEPT_TAB_NL).test(value.replace(/\r\n?/g, '\n'))) return undefined;
    out[field] = value;
  }
  return out;
}
