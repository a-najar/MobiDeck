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

export interface ConfigKey extends Omit<WireKey, 'image' | 'icon'> {
  /** v1.3 named icon as written by the user (validated against ICON_NAMES). */
  icon?: IconName;
  action: Action;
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
}

export interface ProfileConfig {
  name: string;
  columns: number;
  rows: number;
  pages: ConfigPage[];
  /** v1.2 Touch strip; absent when profile.json has no `touchStrip` block (built-in defaults apply). */
  touchStrip?: StripConfig;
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
    const keysRaw = pageRaw['keys'];
    if (!Array.isArray(keysRaw) || keysRaw.length > slotCount) {
      return err(`${pagePath}.keys`, `must be an array of at most ${slotCount} keys (columns × rows)`);
    }

    const slots = new Set<number>();
    const keys: ConfigKey[] = [];
    keysRaw.forEach((keyRaw, k) => {
      const key = validateKey(keyRaw, `${pagePath}.keys[${k}]`, slotCount, slots, keyIds, errors);
      if (key) keys.push(key);
    });
    pages.push({ id: String(pageId), name: String(pageName), keys });
  });

  let touchStrip: StripConfig | undefined;
  if (input['touchStrip'] !== undefined) touchStrip = validateStripConfig(input['touchStrip'], 'touchStrip', errors);

  if (errors.length > 0) return { ok: false, errors };
  const config: ProfileConfig = { name: name as string, columns, rows, pages };
  if (touchStrip) config.touchStrip = touchStrip;
  return { ok: true, config };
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

  if (keyRaw['action'] === undefined) err('action', 'is required');
  const action = keyRaw['action'] === undefined ? undefined : validateAction(keyRaw['action'], `${path}.action`, errors);

  if (errors.length !== before || !action) return undefined;
  const key: ConfigKey = { id: id as string, slot: slot as number, label: label as string, action };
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
        const icon = key.icon ?? (key.image === undefined ? deriveIcon(key.action, platform) : undefined);
        if (icon !== undefined) wire.icon = icon;
        if (key.glyph !== undefined) wire.glyph = key.glyph;
        if (key.background !== undefined) wire.background = key.background;
        if (key.foreground !== undefined) wire.foreground = key.foreground;
        const hash = imageHashes.get(key.id);
        if (hash !== undefined) wire.image = hash;
        return wire;
      }),
    })),
  };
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
