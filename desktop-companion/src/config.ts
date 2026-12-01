// Profile config: validation (pure), conversion to the wire profile (pure), and a file
// watcher that hot-reloads while keeping the last good config when an edit is invalid.

import { readFileSync, watch } from 'node:fs';
import type { FSWatcher } from 'node:fs';
import { basename, dirname } from 'node:path';
import type { WireKey, WireProfile } from './protocol.ts';
import type { Action } from './actions/types.ts';
import { validateAction } from './actions/validate.ts';
import type { ValidationError } from './actions/validate.ts';
import { checkImageSpec } from './images/source.ts';
import type { Platform } from './actions/types.ts';
import { ICON_NAMES, deriveIcon, isIconName } from './icons.ts';
import type { IconName } from './icons.ts';
import { validateStripConfig } from './strip/config.ts';
import type { StripConfig } from './strip/config.ts';
import { validateLiveConfig, validateToggleConfig } from './live/config.ts';
import type { LiveKeyConfig, LiveSourceId, ToggleBuiltinId, ToggleConfig } from './live/config.ts';
import { validateFollowApps } from './follow/config.ts';
import type { FollowAppsConfig } from './follow/config.ts';
import { validateSnippets } from './snippets/config.ts';
import type { SnippetConfig } from './snippets/config.ts';
import type { ExtraGesture } from './protocol.ts';

export type { ValidationError } from './actions/validate.ts';

export const LIMITS = {
  minColumns: 1,
  maxColumns: 8,
  minRows: 1,
  maxRows: 6,
  minPages: 1,
  maxPages: 20,
  maxProfileName: 64,
  maxPageName: 32,
  maxLabel: 24,
  maxGlyph: 4,
  maxImagePath: 1024,
} as const;

// Lengths are measured in UTF-16 code units (JS/Kotlin String.length) so desktop and phone agree.
const ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
const COLOR_RE = /^#[0-9A-Fa-f]{6}$/;
// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

export interface ConfigKey extends Omit<WireKey, 'image' | 'icon' | 'toggle' | 'gestures' | 'folder' | 'back'> {
  /** v1.3 named icon as written by the user (validated against ICON_NAMES). */
  icon?: IconName;
  /**
   * What a tap does. v1.4: optional for `folder`/`back` keys (phone-side navigation), `toggle`
   * keys (the toggle defines what runs) and `live` keys (display only unless they have one).
   */
  action?: Action;
  /** v1.4: second action, on press-and-hold (wire: gestures contains "hold"). */
  holdAction?: Action;
  /** v1.4: third action, on double-tap (wire: gestures contains "double"). */
  doubleAction?: Action;
  /** v1.4: on/off key (track T1). Mutually exclusive with `action`. */
  toggle?: ToggleConfig;
  /** v1.4: live display (track T1); the key's `action`, if any, still runs on tap. */
  live?: LiveKeyConfig;
  /** v1.4: opens this hidden page on the phone (track T3). No action/toggle/gestures. */
  folder?: string;
  /** v1.4: returns from a folder on the phone (track T3). Only on hidden pages. */
  back?: true;
  /**
   * Image *source* as written in profile.json (a file path or "app:<name>"); `null` disables the
   * automatic openApp icon. Resolved to a hash asynchronously, after loading (see images/).
   */
  image?: string | null;
}

export interface ConfigPage {
  id: string;
  name: string;
  keys: ConfigKey[];
  /** v1.4: a folder page — not in the phone's page swipe, opened by a `folder` key. */
  hidden?: true;
}

export interface ProfileConfig {
  name: string;
  columns: number;
  rows: number;
  pages: ConfigPage[];
  /** v1.2 Touch strip; absent when profile.json has no `touchStrip` block (built-in defaults apply). */
  touchStrip?: StripConfig;
  /** v1.4 frontmost app → page (track T3). */
  followApps?: FollowAppsConfig;
  /** v1.4 snippet library (track T4), referenced by `{ "type": "snippet" }` actions. */
  snippets?: SnippetConfig[];
}

export type ConfigResult = { ok: true; config: ProfileConfig } | { ok: false; errors: ValidationError[] };

type Raw = Record<string, unknown>;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isIntIn(value: unknown, min: number, max: number): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max;
}

export function validateProfileConfig(input: unknown): ConfigResult {
  const errors: ValidationError[] = [];
  const err = (path: string, message: string): void => {
    errors.push({ path, message });
  };
  if (!isRecord(input)) return { ok: false, errors: [{ path: '$', message: 'profile must be a JSON object' }] };

  const name = input['name'];
  if (typeof name !== 'string' || name.trim().length === 0 || name.length > LIMITS.maxProfileName) {
    err('name', `must be a non-empty string of at most ${LIMITS.maxProfileName} chars`);
  }
  const columns = input['columns'];
  const rows = input['rows'];
  if (!isIntIn(columns, LIMITS.minColumns, LIMITS.maxColumns)) err('columns', `must be an integer ${LIMITS.minColumns}..${LIMITS.maxColumns}`);
  if (!isIntIn(rows, LIMITS.minRows, LIMITS.maxRows)) err('rows', `must be an integer ${LIMITS.minRows}..${LIMITS.maxRows}`);
  // Slot checks are meaningless without a valid grid; stop here so errors stay readable.
  if (!isIntIn(columns, LIMITS.minColumns, LIMITS.maxColumns) || !isIntIn(rows, LIMITS.minRows, LIMITS.maxRows)) {
    return { ok: false, errors };
  }
  const slotCount = columns * rows;

  const pagesRaw = input['pages'];
  if (!Array.isArray(pagesRaw) || pagesRaw.length < LIMITS.minPages || pagesRaw.length > LIMITS.maxPages) {
    err('pages', `must be an array of ${LIMITS.minPages}..${LIMITS.maxPages} pages`);
    return { ok: false, errors };
  }

  const pageIds = new Set<string>();
  const keyIds = new Set<string>();
  const pages: ConfigPage[] = [];
  // v1.4 cross-references, checked once every page is known.
  const folderRefs: Array<{ path: string; page: string }> = [];
  const backKeys: Array<{ path: string; pageIndex: number }> = [];
  const snippetRefs: Array<{ path: string; snippet: string }> = [];

  pagesRaw.forEach((pageRaw, p) => {
    const pagePath = `pages[${p}]`;
    if (!isRecord(pageRaw)) return err(pagePath, 'must be an object');
    const pageId = pageRaw['id'];
    if (typeof pageId !== 'string' || !ID_RE.test(pageId)) err(`${pagePath}.id`, 'must match [A-Za-z0-9_-]{1,64}');
    else if (pageIds.has(pageId)) err(`${pagePath}.id`, `duplicate page id "${pageId}"`);
    else pageIds.add(pageId);
    const pageName = pageRaw['name'];
    if (typeof pageName !== 'string' || pageName.trim().length === 0 || pageName.length > LIMITS.maxPageName) {
      err(`${pagePath}.name`, `must be a non-empty string of at most ${LIMITS.maxPageName} chars`);
    }
    const hidden = pageRaw['hidden'];
    if (hidden !== undefined && typeof hidden !== 'boolean') err(`${pagePath}.hidden`, 'must be true or false');
    const keysRaw = pageRaw['keys'];
    if (!Array.isArray(keysRaw) || keysRaw.length > slotCount) {
      return err(`${pagePath}.keys`, `must be an array of at most ${slotCount} keys (columns × rows)`);
    }

    const slots = new Set<number>();
    const keys: ConfigKey[] = [];
    keysRaw.forEach((keyRaw, k) => {
      const keyPath = `${pagePath}.keys[${k}]`;
      const key = validateKey(keyRaw, keyPath, slotCount, slots, keyIds, errors);
      if (!key) return;
      keys.push(key);
      if (key.folder !== undefined) folderRefs.push({ path: `${keyPath}.folder`, page: key.folder });
      if (key.back) backKeys.push({ path: `${keyPath}.back`, pageIndex: p });
      for (const [field, action] of [['action', key.action], ['holdAction', key.holdAction], ['doubleAction', key.doubleAction]] as const) {
        for (const snippet of snippetIds(action)) snippetRefs.push({ path: `${keyPath}.${field}`, snippet });
      }
    });
    const page: ConfigPage = { id: String(pageId), name: String(pageName), keys };
    if (hidden === true) page.hidden = true;
    pages.push(page);
  });

  // v1.4 folders: a folder key must open a hidden page of this profile; back keys only make sense
  // on hidden pages; at least one page must stay visible (the phone needs something to swipe).
  const hiddenIds = new Set(pages.filter((pg) => pg.hidden).map((pg) => pg.id));
  for (const ref of folderRefs) {
    if (!hiddenIds.has(ref.page)) err(ref.path, `must be the id of a hidden page of this profile (add "hidden": true to page "${ref.page.slice(0, 64)}")`);
  }
  for (const ref of backKeys) {
    if (!pages[ref.pageIndex]?.hidden) err(ref.path, 'back keys are only allowed on hidden (folder) pages');
  }
  if (pages.length > 0 && pages.every((pg) => pg.hidden)) err('pages', 'at least one page must not be hidden');

  let touchStrip: StripConfig | undefined;
  if (input['touchStrip'] !== undefined) touchStrip = validateStripConfig(input['touchStrip'], 'touchStrip', errors);

  let followApps: FollowAppsConfig | undefined;
  if (input['followApps'] !== undefined) followApps = validateFollowApps(input['followApps'], 'followApps', pageIds, errors);

  let snippets: SnippetConfig[] | undefined;
  if (input['snippets'] !== undefined) snippets = validateSnippets(input['snippets'], 'snippets', errors);
  const snippetIdSet = new Set((snippets ?? []).map((sn) => sn.id));
  if (input['snippets'] === undefined || snippets) {
    for (const ref of snippetRefs) {
      if (!snippetIdSet.has(ref.snippet)) err(ref.path, `snippet "${ref.snippet}" is not in the profile's "snippets" list`);
    }
  }

  if (errors.length > 0) return { ok: false, errors };
  const config: ProfileConfig = { name: name as string, columns, rows, pages };
  if (touchStrip) config.touchStrip = touchStrip;
  if (followApps) config.followApps = followApps;
  if (snippets) config.snippets = snippets;
  return { ok: true, config };
}

/** Snippet ids referenced anywhere inside an action (multi steps, platform variants, toggles…). */
function snippetIds(action: Action | undefined): string[] {
  if (action === undefined) return [];
  if (action.type === undefined) return [...snippetIds(action.mac), ...snippetIds(action.windows)];
  if (action.type === 'multi') return action.actions.flatMap(snippetIds);
  return action.type === 'snippet' ? [action.snippet] : [];
}

function validateKey(
  keyRaw: unknown,
  path: string,
  slotCount: number,
  slots: Set<number>,
  keyIds: Set<string>,
  errors: ValidationError[],
): ConfigKey | undefined {
  const before = errors.length;
  const err = (field: string, message: string): void => {
    errors.push({ path: `${path}.${field}`, message });
  };
  if (!isRecord(keyRaw)) {
    errors.push({ path, message: 'must be an object' });
    return undefined;
  }
  const id = keyRaw['id'];
  if (typeof id !== 'string' || !ID_RE.test(id)) err('id', 'must match [A-Za-z0-9_-]{1,64}');
  else if (keyIds.has(id)) err('id', `duplicate key id "${id}" (ids must be unique across the whole profile)`);
  else keyIds.add(id);

  const slot = keyRaw['slot'];
  if (!isIntIn(slot, 0, slotCount - 1)) err('slot', `must be an integer 0..${slotCount - 1}`);
  else if (slots.has(slot)) err('slot', `slot ${slot} is already used on this page`);
  else slots.add(slot);

  const label = keyRaw['label'];
  if (typeof label !== 'string' || label.length > LIMITS.maxLabel) err('label', `must be a string of at most ${LIMITS.maxLabel} chars (may be "")`);

  const glyph = keyRaw['glyph'];
  if (glyph !== undefined && (typeof glyph !== 'string' || glyph.length === 0 || glyph.length > LIMITS.maxGlyph)) {
    err('glyph', `must be a string of 1..${LIMITS.maxGlyph} chars (UTF-16 units)`);
  }
  for (const field of ['background', 'foreground'] as const) {
    const colour = keyRaw[field];
    if (colour !== undefined && (typeof colour !== 'string' || !COLOR_RE.test(colour))) err(field, 'must be a #RRGGBB hex colour');
  }

  const icon = keyRaw['icon'];
  if (icon !== undefined && !isIconName(icon)) err('icon', `must be one of the icon names (${ICON_NAMES.length} names, e.g. "play-pause", "globe"; see PROTOCOL.md v1.3)`);

  const image = keyRaw['image'];
  const imageProblem = image === undefined ? undefined : checkImageSpec(image);
  if (imageProblem) err('image', imageProblem);

  // v1.4: what the key is. Exactly one of action / toggle / folder / back (live may add an action).
  const folder = keyRaw['folder'];
  if (folder !== undefined && (typeof folder !== 'string' || !ID_RE.test(folder))) err('folder', 'must be a page id ([A-Za-z0-9_-]{1,64})');
  const back = keyRaw['back'];
  if (back !== undefined && back !== true) err('back', 'must be true (or left out)');
  const toggle = keyRaw['toggle'] === undefined ? undefined : validateToggleConfig(keyRaw['toggle'], `${path}.toggle`, errors);
  const live = keyRaw['live'] === undefined ? undefined : validateLiveConfig(keyRaw['live'], `${path}.live`, errors);
  const kinds = (['action', 'toggle', 'folder', 'back'] as const).filter((field) => keyRaw[field] !== undefined);
  if (kinds.length > 1) err(kinds[1]!, `cannot be combined with "${kinds[0]}" on one key`);
  else if (kinds.length === 0 && keyRaw['live'] === undefined) err('action', 'is required (or make the key a "toggle", "live", "folder" or "back" key)');
  if ((folder !== undefined || back !== undefined) && keyRaw['live'] !== undefined) err('live', 'cannot be combined with "folder" / "back"');

  const action = keyRaw['action'] === undefined ? undefined : validateAction(keyRaw['action'], `${path}.action`, errors);
  const gestureActions: Partial<Record<'holdAction' | 'doubleAction', Action>> = {};
  for (const field of ['holdAction', 'doubleAction'] as const) {
    if (keyRaw[field] === undefined) continue;
    if (folder !== undefined || back !== undefined) {
      err(field, 'folder and back keys cannot have gesture actions');
      continue;
    }
    const gestureAction = validateAction(keyRaw[field], `${path}.${field}`, errors);
    if (gestureAction) gestureActions[field] = gestureAction;
  }

  if (errors.length !== before) return undefined;
  const key: ConfigKey = { id: id as string, slot: slot as number, label: label as string };
  if (action) key.action = action;
  if (gestureActions.holdAction) key.holdAction = gestureActions.holdAction;
  if (gestureActions.doubleAction) key.doubleAction = gestureActions.doubleAction;
  if (toggle) key.toggle = toggle;
  if (live) key.live = live;
  if (folder !== undefined) key.folder = folder as string;
  if (back === true) key.back = true;
  if (icon !== undefined) key.icon = icon as IconName;
  if (glyph !== undefined) key.glyph = glyph as string;
  if (keyRaw['background'] !== undefined) key.background = keyRaw['background'] as string;
  if (keyRaw['foreground'] !== undefined) key.foreground = keyRaw['foreground'] as string;
  if (image !== undefined) key.image = image as string | null;
  return key;
}

/**
 * Builds the wire profile by copying an explicit allow-list of fields, so neither `action`
 * nor any stray field from the config file can ever leak to a phone. `imageHashes` maps key id
 * → hash of a resolved image; the image *source* (a local path) never goes on the wire.
 * v1.3: a key without an explicit `image` or `icon` gets an icon derived from its action.
 */
export function toWireProfile(config: ProfileConfig, imageHashes: ReadonlyMap<string, string> = new Map(), platform: Platform = 'unsupported'): WireProfile {
  return {
    name: config.name,
    columns: config.columns,
    rows: config.rows,
    pages: config.pages.map((page) => ({
      id: page.id,
      name: page.name,
      keys: page.keys.map((key) => {
        const wire: WireKey = { id: key.id, slot: key.slot, label: key.label };
        const icon = keyIcon(key, platform);
        if (icon !== undefined) wire.icon = icon;
        if (key.glyph !== undefined) wire.glyph = key.glyph;
        if (key.background !== undefined) wire.background = key.background;
        if (key.foreground !== undefined) wire.foreground = key.foreground;
        const hash = imageHashes.get(key.id);
        if (hash !== undefined) wire.image = hash;
        // v1.4
        if (key.toggle) wire.toggle = true;
        const gestures = keyGestures(key);
        if (gestures.length > 0) wire.gestures = gestures;
        if (key.folder !== undefined) wire.folder = key.folder;
        if (key.back) wire.back = true;
        return wire;
      }),
      ...(page.hidden ? { hidden: true as const } : {}),
    })),
  };
}

/** v1.4: the gestures a key advertises on the wire (tap is implied). */
export function keyGestures(key: ConfigKey): ExtraGesture[] {
  const gestures: ExtraGesture[] = [];
  if (key.holdAction) gestures.push('hold');
  if (key.doubleAction) gestures.push('double');
  return gestures;
}

const TOGGLE_ICONS: Readonly<Record<ToggleBuiltinId, IconName>> = {
  mute: 'mute',
  micMute: 'mic',
  keepAwake: 'coffee',
  doNotDisturb: 'bell-off',
  meetingMute: 'mic',
  meetingCamera: 'camera',
  meetingHand: 'hand',
};

const LIVE_ICONS: Readonly<Record<LiveSourceId, IconName>> = {
  cpu: 'cpu',
  memory: 'memory',
  battery: 'battery',
  clock: 'clock',
  nowPlaying: 'music',
  unreadMail: 'mail',
};

/**
 * The icon a key shows when its author set none: v1.3 derives it from the action (unless the key
 * has a picture); v1.4 keys without an action get one from what they are.
 */
export function keyIcon(key: ConfigKey, platform: Platform = 'unsupported'): IconName | undefined {
  if (key.icon !== undefined) return key.icon;
  if (key.image !== undefined) return undefined;
  if (key.folder !== undefined) return 'folder';
  if (key.back) return 'back';
  if (key.toggle) return 'builtin' in key.toggle ? TOGGLE_ICONS[key.toggle.builtin] : (deriveIcon(key.toggle.on, platform) ?? 'command');
  if (key.live) return LIVE_ICONS[key.live.source];
  return deriveIcon(key.action, platform);
}

export function findKey(config: ProfileConfig, keyId: string): ConfigKey | undefined {
  for (const page of config.pages) {
    const key = page.keys.find((k) => k.id === keyId);
    if (key) return key;
  }
  return undefined;
}

export function formatErrors(errors: ValidationError[]): string {
  return errors.map((e) => `  - ${e.path}: ${e.message}`).join('\n');
}

export function parseConfigText(text: string): ConfigResult {
  let json: unknown;
  try {
    json = JSON.parse(text);
  } catch (error) {
    return { ok: false, errors: [{ path: '$', message: `invalid JSON: ${(error as Error).message}` }] };
  }
  return validateProfileConfig(json);
}

export function loadConfigFile(path: string): ConfigResult {
  let text: string;
  try {
    text = readFileSync(path, 'utf8');
  } catch (error) {
    return { ok: false, errors: [{ path: '$', message: `cannot read ${path}: ${(error as Error).message}` }] };
  }
  return parseConfigText(text);
}

export interface ConfigWatcherLogger {
  info(message: string): void;
  error(message: string): void;
}

/**
 * Watches the profile file and calls `onValid` with each good version. Invalid edits are
 * logged and ignored, so the server keeps serving the last good config.
 */
export function watchConfigFile(
  path: string,
  onValid: (config: ProfileConfig) => void,
  logger: ConfigWatcherLogger,
  debounceMs = 200,
): { close(): void } {
  let timer: NodeJS.Timeout | undefined;
  let lastText: string | undefined;
  const fileName = basename(path);

  const reload = (): void => {
    let text: string;
    try {
      text = readFileSync(path, 'utf8');
    } catch {
      return; // mid-save (editor removed the file before writing the new one); next event retries
    }
    if (text === lastText) return;
    lastText = text;
    const result = parseConfigText(text);
    if (result.ok) {
      logger.info(`Reloaded ${path}`);
      onValid(result.config);
    } else {
      logger.error(`Ignoring invalid edit to ${path} (keeping the last good config):\n${formatErrors(result.errors)}`);
    }
  };

  // Watch the directory, not the file: many editors save by writing a temp file and renaming,
  // which silently ends a watch on the original inode.
  const watcher: FSWatcher = watch(dirname(path), (_event, changed) => {
    if (changed !== null && changed.toString() !== fileName) return;
    if (timer) clearTimeout(timer);
    timer = setTimeout(reload, debounceMs);
  });
  try {
    lastText = readFileSync(path, 'utf8');
  } catch {
    lastText = undefined;
  }

  return {
    close() {
      if (timer) clearTimeout(timer);
      watcher.close();
    },
  };
}
