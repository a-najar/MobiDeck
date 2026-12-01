// Built-in, per-app Touch strip contents, modelled on what Apple's own apps (and popular
// third-party ones) put on the MacBook Pro Touch Bar. DATA-DRIVEN: one table, matched against the
// frontmost app. Used for apps the profile's `touchStrip.apps` doesn't mention.
//
// Shortcuts are written as platform variants: ⌘ on macOS, Ctrl (or the Windows convention) on
// Windows. Every hotkey goes through the normal whitelist (actions/keys.ts).

import type { Action, MediaCommand } from '../actions/types.ts';
import type { IconName } from '../icons.ts';
import type { StripButtonConfig, StripItemConfig } from './config.ts';
import type { FrontmostApp } from './frontmost.ts';

export interface AppMatcher {
  /** Display names (case-insensitive), e.g. "Safari". */
  names?: string[];
  /** macOS bundle ids (case-insensitive). */
  bundleIds?: string[];
  /** macOS bundle id prefixes, e.g. "com.jetbrains." for every JetBrains IDE. */
  bundlePrefixes?: string[];
  /** Windows executable names without ".exe" (case-insensitive). */
  exes?: string[];
}

export interface AppDefault {
  /** Name of the group, for tests and the README. */
  group: string;
  match: AppMatcher;
  items: StripItemConfig[];
}

const hk = (mac: string[] | undefined, windows: string[] | undefined): Action => {
  const action: { mac?: Action; windows?: Action } = {};
  if (mac) action.mac = { type: 'hotkey', keys: mac };
  if (windows) action.windows = { type: 'hotkey', keys: windows };
  return action;
};

const button = (id: string, label: string, icon: IconName, action: Action): StripButtonConfig => ({ kind: 'button', id, label, icon, action });

const media = (command: MediaCommand, app?: string): Action => {
  // `app` picks the macOS player (Music by default); Windows sends the system media key.
  const mac: Action = app ? { type: 'media', command, app } : { type: 'media', command };
  return { mac, windows: { type: 'media', command } };
};

const mediaButtons = (app?: string): StripItemConfig[] => [
  button('track-previous', 'Previous', 'previous', media('previous', app)),
  button('track-play', 'Play/Pause', 'play-pause', media('playPause', app)),
  button('track-next', 'Next', 'next', media('next', app)),
];

const EMOJI: StripItemConfig = { kind: 'builtin', id: 'emoji' };

const BROWSER_ITEMS: StripItemConfig[] = [
  button('back', 'Back', 'back', hk(['cmd', '['], ['alt', 'left'])),
  button('forward', 'Forward', 'forward', hk(['cmd', ']'], ['alt', 'right'])),
  button('reload', 'Reload', 'reload', hk(['cmd', 'r'], ['ctrl', 'r'])),
  button('address', 'Address', 'search', hk(['cmd', 'l'], ['ctrl', 'l'])),
  button('new-tab', 'New Tab', 'new-tab', hk(['cmd', 't'], ['ctrl', 't'])),
  button('tab-left', 'Prev Tab', 'previous', hk(['ctrl', 'shift', 'tab'], ['ctrl', 'shift', 'tab'])),
  button('tab-right', 'Next Tab', 'next', hk(['ctrl', 'tab'], ['ctrl', 'tab'])),
];

const IDE_FIND = button('find', 'Find', 'search', hk(['cmd', 'f'], ['ctrl', 'f']));
const IDE_COMMENT = button('comment', 'Comment', 'comment', hk(['cmd', '/'], ['ctrl', '/']));

export const APP_DEFAULTS: readonly AppDefault[] = [
  {
    group: 'browser',
    match: {
      names: ['Safari', 'Google Chrome', 'Chrome', 'Firefox', 'Arc', 'Microsoft Edge', 'Brave Browser'],
      bundleIds: ['com.apple.Safari', 'com.apple.SafariTechnologyPreview', 'com.google.Chrome', 'org.mozilla.firefox', 'company.thebrowser.Browser', 'com.microsoft.edgemac', 'com.brave.Browser'],
      exes: ['chrome', 'firefox', 'msedge', 'brave', 'arc'],
    },
    items: BROWSER_ITEMS,
  },
  {
    group: 'finder',
    match: { names: ['Finder'], bundleIds: ['com.apple.finder'] },
    items: [
      button('back', 'Back', 'back', hk(['cmd', '['], undefined)),
      button('forward', 'Forward', 'forward', hk(['cmd', ']'], undefined)),
      button('quick-look', 'Quick Look', 'search', hk(['space'], undefined)),
      button('new-folder', 'New Folder', 'folder', hk(['cmd', 'shift', 'n'], undefined)),
    ],
  },
  {
    group: 'explorer',
    match: { exes: ['explorer'] },
    items: [
      button('back', 'Back', 'back', hk(undefined, ['alt', 'left'])),
      button('forward', 'Forward', 'forward', hk(undefined, ['alt', 'right'])),
      button('up', 'Up', 'folder', hk(undefined, ['alt', 'up'])),
      button('new-folder', 'New Folder', 'folder', hk(undefined, ['ctrl', 'shift', 'n'])),
    ],
  },
  {
    group: 'terminal',
    match: { names: ['Terminal'], bundleIds: ['com.apple.Terminal'], exes: ['windowsterminal'] },
    items: [
      button('new-tab', 'New Tab', 'new-tab', hk(['cmd', 't'], ['ctrl', 'shift', 't'])),
      button('clear', 'Clear', 'clear', hk(['cmd', 'k'], ['ctrl', 'l'])),
      button('split', 'Split', 'split', hk(['cmd', 'd'], ['alt', 'shift', 'd'])),
    ],
  },
  {
    group: 'iterm',
    match: { names: ['iTerm2', 'iTerm'], bundleIds: ['com.googlecode.iterm2'] },
    items: [
      button('new-tab', 'New Tab', 'new-tab', hk(['cmd', 't'], undefined)),
      button('clear', 'Clear', 'clear', hk(['cmd', 'k'], undefined)),
      button('split', 'Split', 'split', hk(['cmd', 'd'], undefined)),
    ],
  },
  {
    group: 'vscode',
    match: {
      names: ['Code', 'Visual Studio Code', 'Cursor', 'VSCodium'],
      bundleIds: ['com.microsoft.VSCode', 'com.microsoft.VSCodeInsiders', 'com.todesktop.230313mzl4w4u92', 'com.vscodium'],
      exes: ['code', 'cursor', 'vscodium'],
    },
    items: [
      button('run', 'Run', 'run', hk(['ctrl', 'f5'], ['ctrl', 'f5'])),
      button('debug', 'Debug', 'debug', hk(['f5'], ['f5'])),
      IDE_FIND,
      IDE_COMMENT,
      button('go-to-file', 'Go to File', 'file', hk(['cmd', 'p'], ['ctrl', 'p'])),
    ],
  },
  {
    group: 'jetbrains',
    match: {
      names: ['Android Studio', 'IntelliJ IDEA', 'WebStorm', 'PyCharm', 'GoLand', 'CLion', 'Rider', 'PhpStorm', 'RubyMine', 'RustRover', 'DataGrip', 'Fleet'],
      bundleIds: ['com.google.android.studio', 'com.google.android.studio-EAP'],
      bundlePrefixes: ['com.jetbrains.'],
      exes: ['studio64', 'idea64', 'webstorm64', 'pycharm64', 'goland64', 'clion64', 'rider64', 'phpstorm64', 'rubymine64', 'rustrover64', 'datagrip64'],
    },
    items: [
      button('run', 'Run', 'run', hk(['ctrl', 'r'], ['shift', 'f10'])),
      button('debug', 'Debug', 'debug', hk(['ctrl', 'd'], ['shift', 'f9'])),
      IDE_FIND,
      IDE_COMMENT,
      button('go-to-file', 'Go to File', 'file', hk(['cmd', 'shift', 'o'], ['ctrl', 'shift', 'n'])),
    ],
  },
  {
    group: 'messaging',
    match: { names: ['Messages', 'Slack', 'Discord', 'WhatsApp', 'Telegram'], bundleIds: ['com.apple.MobileSMS', 'com.tinyspeck.slackmacgap', 'com.hnc.Discord', 'net.whatsapp.WhatsApp', 'ru.keepcoder.Telegram'], exes: ['slack', 'discord', 'whatsapp', 'telegram'] },
    items: [EMOJI],
  },
  {
    group: 'music',
    match: { names: ['Music', 'iTunes'], bundleIds: ['com.apple.Music', 'com.apple.iTunes'] },
    items: mediaButtons('Music'),
  },
  {
    group: 'spotify',
    match: { names: ['Spotify'], bundleIds: ['com.spotify.client'], exes: ['spotify'] },
    items: mediaButtons('Spotify'),
  },
  {
    group: 'notes',
    match: { names: ['Notes'], bundleIds: ['com.apple.Notes'] },
    items: [
      button('bold', 'Bold', 'bold', hk(['cmd', 'b'], undefined)),
      button('italic', 'Italic', 'italic', hk(['cmd', 'i'], undefined)),
      button('underline', 'Underline', 'underline', hk(['cmd', 'u'], undefined)),
      button('checklist', 'Checklist', 'checklist', hk(['cmd', 'shift', 'l'], undefined)),
      EMOJI,
    ],
  },
  {
    group: 'textedit',
    match: { names: ['TextEdit'], bundleIds: ['com.apple.TextEdit'] },
    items: [
      button('bold', 'Bold', 'bold', hk(['cmd', 'b'], undefined)),
      button('italic', 'Italic', 'italic', hk(['cmd', 'i'], undefined)),
      button('underline', 'Underline', 'underline', hk(['cmd', 'u'], undefined)),
      EMOJI,
    ],
  },
];

/** Unknown apps (and no app at all): media buttons, like the Touch Bar's default strip. */
export const FALLBACK_ITEMS: readonly StripItemConfig[] = mediaButtons();

/** "C:\\Program Files\\Google\\Chrome\\chrome.exe" → "chrome". */
export function exeName(path: string | undefined): string | undefined {
  if (!path) return undefined;
  const base = path.split(/[\\/]/).pop() ?? '';
  return /\.exe$/i.test(base) ? base.slice(0, -4) : undefined;
}

const eq = (a: string | undefined, b: string): boolean => a !== undefined && a.toLowerCase() === b.toLowerCase();

/** Whether a user-written `apps` key ("Safari", "com.apple.Safari", "chrome", "chrome.exe") names `app`. */
export function appKeyMatches(app: FrontmostApp, key: string): boolean {
  const k = key.trim();
  const exe = app.exe ?? exeName(app.path);
  return eq(app.name, k) || eq(app.bundleId, k) || eq(exe, k) || eq(exe === undefined ? undefined : `${exe}.exe`, k);
}

export function matcherMatches(app: FrontmostApp, matcher: AppMatcher): boolean {
  const exe = app.exe ?? exeName(app.path);
  if (matcher.bundleIds?.some((b) => eq(app.bundleId, b))) return true;
  if (app.bundleId && matcher.bundlePrefixes?.some((p) => app.bundleId!.toLowerCase().startsWith(p.toLowerCase()))) return true;
  if (matcher.exes?.some((e) => eq(exe, e))) return true;
  return matcher.names?.some((n) => eq(app.name, n)) ?? false;
}

export function builtInDefaultFor(app: FrontmostApp): AppDefault | undefined {
  return APP_DEFAULTS.find((entry) => matcherMatches(app, entry.match));
}
