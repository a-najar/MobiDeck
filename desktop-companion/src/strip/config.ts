// v1.2 Touch strip: the `touchStrip` block of profile.json — types, defaults and PURE validation.
// Like keys, every strip item carries its action here; only labels/icons ever reach the phone.

import type { Action } from '../actions/types.ts';
import { validateAction } from '../actions/validate.ts';
import type { ValidationError } from '../actions/validate.ts';
import { checkImageSpec } from '../images/source.ts';
import { isIconName } from '../icons.ts';
import type { IconName } from '../icons.ts';

/** Built-in control-strip entries, in the order the window lists them. */
export const CONTROL_IDS = ['brightness', 'volume', 'mute', 'playPause', 'previous', 'next'] as const;
export type ControlId = (typeof CONTROL_IDS)[number];
export type SliderId = 'brightness' | 'volume';
export const SLIDER_IDS: readonly SliderId[] = ['brightness', 'volume'];

/** Built-ins that may also be placed in an app region (`items` / `apps`), written as a string. */
export const ITEM_BUILTIN_IDS = ['emoji', 'mute', 'playPause', 'previous', 'next'] as const;
export type ItemBuiltinId = (typeof ITEM_BUILTIN_IDS)[number];

export const DEFAULT_CONTROLS: readonly ControlId[] = ['brightness', 'volume', 'mute', 'playPause'];

export const STRIP_LIMITS = {
  maxItems: 12,
  maxControls: 6,
  maxScrubberItems: 64,
  maxLabel: 24,
  maxGlyph: 4,
  maxApps: 100,
  maxAppKey: 256,
} as const;

/** User item ids that would collide with the server's own strip ids. */
export const RESERVED_ITEM_IDS: ReadonlySet<string> = new Set(['esc', 'app', ...CONTROL_IDS, ...ITEM_BUILTIN_IDS]);

export interface StripButtonConfig {
  kind: 'button';
  id: string;
  label: string;
  icon?: IconName;
  glyph?: string;
  background?: string;
  /** Image source like a key's (path, "app:<name>", or null). */
  image?: string | null;
  action: Action;
}

export interface StripScrubberEntryConfig {
  label: string;
  icon?: IconName;
  glyph?: string;
  action: Action;
}

export interface StripScrubberConfig {
  kind: 'scrubber';
  id: string;
  label: string;
  icon?: IconName;
  glyph?: string;
  items: StripScrubberEntryConfig[];
}

export interface StripBuiltinRef {
  kind: 'builtin';
  id: ItemBuiltinId;
}

export type StripItemConfig = StripButtonConfig | StripScrubberConfig | StripBuiltinRef;

export interface StripAppEntry {
  /** App name, macOS bundle id, or Windows exe name — matched case-insensitively. */
  match: string;
  items: StripItemConfig[];
}

export interface StripConfig {
  enabled: boolean;
  escape: boolean;
  functionKeys: boolean;
  controls: ControlId[];
  /** Use the built-in per-app defaults (browsers, Finder, IDEs, …) for apps not in `apps`. */
  builtInApps: boolean;
  /** The user's default app region; undefined → the built-in fallback (media buttons). */
  items?: StripItemConfig[];
  apps: StripAppEntry[];
}

export const DEFAULT_STRIP_CONFIG: StripConfig = Object.freeze({
  enabled: true,
  escape: true,
  functionKeys: true,
  controls: [...DEFAULT_CONTROLS],
  builtInApps: true,
  apps: [],
}) as StripConfig;

type Raw = Record<string, unknown>;

const ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
const COLOR_RE = /^#[0-9A-Fa-f]{6}$/;
// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

const KNOWN_FIELDS = 'enabled, escape, functionKeys, controls, builtInApps, items, apps';

/** Validates the `touchStrip` block; pushes errors and returns the normalised config when valid. */
export function validateStripConfig(input: unknown, path: string, errors: ValidationError[]): StripConfig | undefined {
  const before = errors.length;
  const err = (p: string, message: string): void => {
    errors.push({ path: p, message });
  };
  if (!isRecord(input)) {
    err(path, `must be an object with any of: ${KNOWN_FIELDS}`);
    return undefined;
  }
  const flag = (name: 'enabled' | 'escape' | 'functionKeys' | 'builtInApps'): boolean => {
    const value = input[name];
    if (value === undefined) return true;
    if (typeof value !== 'boolean') err(`${path}.${name}`, 'must be true or false');
    return value === true;
  };
  const config: StripConfig = {
    enabled: flag('enabled'),
    escape: flag('escape'),
    functionKeys: flag('functionKeys'),
    builtInApps: flag('builtInApps'),
    controls: [...DEFAULT_CONTROLS],
    apps: [],
  };

  const controls = input['controls'];
  if (controls !== undefined) {
    if (!Array.isArray(controls) || controls.length > STRIP_LIMITS.maxControls) {
      err(`${path}.controls`, `must be an array of at most ${STRIP_LIMITS.maxControls} of: ${CONTROL_IDS.join(', ')}`);
    } else {
      const seen = new Set<string>();
      config.controls = [];
      controls.forEach((c, i) => {
        if (typeof c !== 'string' || !(CONTROL_IDS as readonly string[]).includes(c)) err(`${path}.controls[${i}]`, `must be one of ${CONTROL_IDS.join(', ')}`);
        else if (seen.has(c)) err(`${path}.controls[${i}]`, `"${c}" is listed twice`);
        else {
          seen.add(c);
          config.controls.push(c as ControlId);
        }
      });
    }
  }

  if (input['items'] !== undefined) {
    const items = validateItemList(input['items'], `${path}.items`, errors);
    if (items) config.items = items;
  }

  const apps = input['apps'];
  if (apps !== undefined) {
    if (!isRecord(apps) || Object.keys(apps).length > STRIP_LIMITS.maxApps) {
      err(`${path}.apps`, `must be an object of at most ${STRIP_LIMITS.maxApps} entries: { "<app name, bundle id or exe>": [items…] }`);
    } else {
      for (const [match, list] of Object.entries(apps)) {
        const p = `${path}.apps[${JSON.stringify(match.slice(0, 40))}]`;
        if (match.trim().length === 0 || match.length > STRIP_LIMITS.maxAppKey || CONTROL_CHARS.test(match)) {
          err(p, `app names must be 1..${STRIP_LIMITS.maxAppKey} chars without control characters`);
          continue;
        }
        const items = validateItemList(list, p, errors);
        if (items) config.apps.push({ match: match.trim(), items });
      }
    }
  }

  // Unknown fields are ignored, as everywhere else in profile.json.
  return errors.length === before ? config : undefined;
}

function validateItemList(input: unknown, path: string, errors: ValidationError[]): StripItemConfig[] | undefined {
  if (!Array.isArray(input) || input.length > STRIP_LIMITS.maxItems) {
    errors.push({ path, message: `must be an array of at most ${STRIP_LIMITS.maxItems} items` });
    return undefined;
  }
  const before = errors.length;
  const ids = new Set<string>();
  const items: StripItemConfig[] = [];
  input.forEach((raw, i) => {
    const item = validateItem(raw, `${path}[${i}]`, errors);
    if (!item) return;
    if (ids.has(item.id)) {
      errors.push({ path: `${path}[${i}]`, message: `duplicate id "${item.id}" in this list` });
      return;
    }
    ids.add(item.id);
    items.push(item);
  });
  return errors.length === before ? items : undefined;
}

function validateItem(raw: unknown, path: string, errors: ValidationError[]): StripItemConfig | undefined {
  if (typeof raw === 'string') {
    if ((ITEM_BUILTIN_IDS as readonly string[]).includes(raw)) return { kind: 'builtin', id: raw as ItemBuiltinId };
    errors.push({ path, message: `built-in items are ${ITEM_BUILTIN_IDS.map((b) => `"${b}"`).join(', ')}; anything else needs an object with id, label and action` });
    return undefined;
  }
  if (!isRecord(raw)) {
    errors.push({ path, message: 'must be an object or a built-in name such as "emoji"' });
    return undefined;
  }
  const before = errors.length;
  const err = (field: string, message: string): void => {
    errors.push({ path: `${path}.${field}`, message });
  };
  const kind = raw['kind'] ?? 'button';
  if (kind !== 'button' && kind !== 'scrubber') err('kind', 'must be "button" or "scrubber" (sliders are built-in controls)');

  const id = raw['id'];
  if (typeof id !== 'string' || !ID_RE.test(id)) err('id', 'must match [A-Za-z0-9_-]{1,64}');
  else if (RESERVED_ITEM_IDS.has(id)) err('id', `"${id}" is reserved for a built-in; use the string "${id}" to place the built-in, or pick another id`);

  const common = validateFace(raw, path, errors);

  if (kind === 'scrubber') {
    const entriesRaw = raw['items'];
    const entries: StripScrubberEntryConfig[] = [];
    if (!Array.isArray(entriesRaw) || entriesRaw.length === 0 || entriesRaw.length > STRIP_LIMITS.maxScrubberItems) {
      err('items', `must be an array of 1..${STRIP_LIMITS.maxScrubberItems} entries`);
    } else {
      entriesRaw.forEach((entryRaw, i) => {
        const p = `${path}.items[${i}]`;
        if (!isRecord(entryRaw)) return void errors.push({ path: p, message: 'must be an object with label/glyph/icon and action' });
        const face = validateFace(entryRaw, p, errors, false);
        const action = entryRaw['action'] === undefined ? (errors.push({ path: `${p}.action`, message: 'is required' }), undefined) : validateAction(entryRaw['action'], `${p}.action`, errors);
        if (face && action) entries.push({ ...face, action });
      });
    }
    if (raw['action'] !== undefined) err('action', 'a scrubber has no action of its own; each entry in "items" has one');
    if (errors.length !== before || !common) return undefined;
    const { background: _bg, image: _img, ...face } = common;
    return { kind: 'scrubber', id: id as string, ...face, items: entries };
  }

  const action = raw['action'] === undefined ? (err('action', 'is required'), undefined) : validateAction(raw['action'], `${path}.action`, errors);
  if (errors.length !== before || !common || !action) return undefined;
  return { kind: 'button', id: id as string, ...common, action };
}

interface Face {
  label: string;
  icon?: IconName;
  glyph?: string;
  background?: string;
  image?: string | null;
}

/** label / icon / glyph (+ background / image when `full`). */
function validateFace(raw: Raw, path: string, errors: ValidationError[], full = true): Face | undefined {
  const before = errors.length;
  const err = (field: string, message: string): void => {
    errors.push({ path: `${path}.${field}`, message });
  };
  const label = raw['label'] ?? '';
  if (typeof label !== 'string' || label.length > STRIP_LIMITS.maxLabel) err('label', `must be a string of at most ${STRIP_LIMITS.maxLabel} chars`);
  const icon = raw['icon'];
  if (icon !== undefined && !isIconName(icon)) err('icon', 'must be one of the icon names in PROTOCOL.md v1.3 (e.g. "back", "reload")');
  const glyph = raw['glyph'];
  if (glyph !== undefined && (typeof glyph !== 'string' || glyph.length === 0 || glyph.length > STRIP_LIMITS.maxGlyph)) err('glyph', `must be a string of 1..${STRIP_LIMITS.maxGlyph} chars`);
  const background = raw['background'];
  const image = raw['image'];
  if (full) {
    if (background !== undefined && (typeof background !== 'string' || !COLOR_RE.test(background))) err('background', 'must be a #RRGGBB hex colour');
    const imageProblem = image === undefined ? undefined : checkImageSpec(image);
    if (imageProblem) err('image', imageProblem);
  } else if (background !== undefined || image !== undefined) {
    err(background !== undefined ? 'background' : 'image', 'is not supported on scrubber entries');
  }
  if (errors.length !== before) return undefined;
  const face: Face = { label: label as string };
  if (icon !== undefined) face.icon = icon as IconName;
  if (glyph !== undefined) face.glyph = glyph as string;
  if (full && background !== undefined) face.background = background as string;
  if (full && image !== undefined) face.image = image as string | null;
  return face;
}
