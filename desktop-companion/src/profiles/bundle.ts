// v1.4 deck file — export / import of one profile as a single JSON file (PROTOCOL.md "Deck file").
// PURE validation of an incoming file; writing images and the profile is track T6's importer.
//
// Import is the risky direction: a shared deck is someone else's config. So the validator
//  - verifies every image's bytes against its hash and the PNG size limits,
//  - rejects `bundle:<hash>` references that have no image,
//  - validates the profile exactly like profile.json, and
//  - reports every shell / openApp action so the importer can make the user confirm them.

import { createHash } from 'node:crypto';
import { validateProfileConfig } from '../config.ts';
import type { ProfileConfig, ValidationError } from '../config.ts';
import type { Action } from '../actions/types.ts';
import { MAX_IMAGE_BYTES } from '../images/png.ts';
import type { StripItemConfig } from '../strip/config.ts';

export const DECK_FORMAT = 'mobideck-deck';
export const DECK_VERSION = 1;
export const DECK_LIMITS = {
  maxFileBytes: 8 * 1024 * 1024,
  maxImages: 200,
} as const;
export const BUNDLE_IMAGE_PREFIX = 'bundle:';

const HASH_RE = /^[0-9a-f]{64}$/;
const BASE64_RE = /^[A-Za-z0-9+/]*={0,2}$/;

export interface RiskyAction {
  /** Where in the profile, e.g. pages[0].keys[3].action. */
  path: string;
  kind: 'shell' | 'openApp';
  detail: string;
}

export interface DeckBundle {
  /** The profile as written in the file (image sources still `bundle:<hash>`). */
  profileJson: Record<string, unknown>;
  config: ProfileConfig;
  images: Map<string, Buffer>;
  risky: RiskyAction[];
}

export type BundleResult = { ok: true; bundle: DeckBundle } | { ok: false; errors: ValidationError[] };

type Raw = Record<string, unknown>;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function parseDeckBundle(text: string): BundleResult {
  if (Buffer.byteLength(text, 'utf8') > DECK_LIMITS.maxFileBytes) {
    return { ok: false, errors: [{ path: '$', message: `deck files are at most ${DECK_LIMITS.maxFileBytes} bytes` }] };
  }
  let json: unknown;
  try {
    json = JSON.parse(text);
  } catch (error) {
    return { ok: false, errors: [{ path: '$', message: `invalid JSON: ${(error as Error).message}` }] };
  }
  return validateDeckBundle(json);
}

export function validateDeckBundle(input: unknown): BundleResult {
  const errors: ValidationError[] = [];
  if (!isRecord(input)) return { ok: false, errors: [{ path: '$', message: 'must be a JSON object' }] };
  if (input['format'] !== DECK_FORMAT) errors.push({ path: 'format', message: `must be "${DECK_FORMAT}"` });
  if (input['version'] !== DECK_VERSION) errors.push({ path: 'version', message: `must be ${DECK_VERSION}` });

  const images = new Map<string, Buffer>();
  const imagesRaw = input['images'] ?? {};
  if (!isRecord(imagesRaw) || Object.keys(imagesRaw).length > DECK_LIMITS.maxImages) {
    errors.push({ path: 'images', message: `must be an object of at most ${DECK_LIMITS.maxImages} images` });
  } else {
    for (const [hash, data] of Object.entries(imagesRaw)) {
      const at = `images.${hash.slice(0, 64)}`;
      if (!HASH_RE.test(hash)) {
        errors.push({ path: at, message: 'key must be a sha256 (64 lowercase hex)' });
        continue;
      }
      if (typeof data !== 'string' || !BASE64_RE.test(data)) {
        errors.push({ path: at, message: 'must be base64 PNG data' });
        continue;
      }
      const bytes = Buffer.from(data, 'base64');
      if (bytes.length > MAX_IMAGE_BYTES) errors.push({ path: at, message: `image is larger than ${MAX_IMAGE_BYTES} bytes` });
      else if (createHash('sha256').update(bytes).digest('hex') !== hash) errors.push({ path: at, message: 'image bytes do not match their hash' });
      else images.set(hash, bytes);
    }
  }

  const profileJson = input['profile'];
  if (!isRecord(profileJson)) {
    errors.push({ path: 'profile', message: 'must be a profile object' });
    return { ok: false, errors };
  }

  // Swap every bundle reference for a placeholder that profile validation accepts, checking it
  // names an image of this file. (The importer writes the image and stores its real path.)
  const forValidation = structuredClone(profileJson);
  forEachImageField(forValidation, (holder, field, path) => {
    const value = holder[field];
    if (typeof value !== 'string' || !value.startsWith(BUNDLE_IMAGE_PREFIX)) return;
    const hash = value.slice(BUNDLE_IMAGE_PREFIX.length);
    if (!images.has(hash)) errors.push({ path: `profile.${path}`, message: `no image ${hash.slice(0, 64)} in this deck file` });
    holder[field] = `images/${hash}.png`;
  });

  const validated = validateProfileConfig(forValidation);
  if (!validated.ok) errors.push(...validated.errors.map((e) => ({ path: `profile.${e.path}`, message: e.message })));
  if (errors.length > 0 || !validated.ok) return { ok: false, errors };

  return { ok: true, bundle: { profileJson, config: validated.config, images, risky: riskyActions(validated.config) } };
}

/** Every `image` field of keys and strip buttons, with its path for error messages. */
export function forEachImageField(profile: Raw, visit: (holder: Raw, field: string, path: string) => void): void {
  const pages = Array.isArray(profile['pages']) ? profile['pages'] : [];
  pages.forEach((page, p) => {
    if (!isRecord(page) || !Array.isArray(page['keys'])) return;
    page['keys'].forEach((key, k) => {
      if (isRecord(key)) visit(key, 'image', `pages[${p}].keys[${k}].image`);
    });
  });
  const strip = profile['touchStrip'];
  if (!isRecord(strip)) return;
  const visitItems = (items: unknown, base: string): void => {
    if (!Array.isArray(items)) return;
    items.forEach((item, i) => {
      if (isRecord(item)) visit(item, 'image', `${base}[${i}].image`);
    });
  };
  visitItems(strip['items'], 'touchStrip.items');
  // profile.json writes per-app items as { "<app>": [items…] } (strip/config.ts).
  const apps = strip['apps'];
  if (isRecord(apps)) {
    for (const [match, list] of Object.entries(apps)) visitItems(list, `touchStrip.apps[${JSON.stringify(match.slice(0, 40))}]`);
  }
}

/** shell and openApp actions anywhere in the profile: keys (incl. gestures, toggles, multi) and the Touch strip. */
export function riskyActions(config: ProfileConfig): RiskyAction[] {
  const out: RiskyAction[] = [];
  const walk = (action: Action | undefined, path: string): void => {
    if (action === undefined) return;
    if (action.type === undefined) {
      walk(action.mac, `${path}.mac`);
      walk(action.windows, `${path}.windows`);
    } else if (action.type === 'multi') {
      action.actions.forEach((a, i) => walk(a, `${path}.actions[${i}]`));
    } else if (action.type === 'shell') {
      out.push({ path, kind: 'shell', detail: action.command });
    } else if (action.type === 'openApp') {
      out.push({ path, kind: 'openApp', detail: action.app });
    }
  };
  config.pages.forEach((page, p) => {
    page.keys.forEach((key, k) => {
      const base = `pages[${p}].keys[${k}]`;
      walk(key.action, `${base}.action`);
      walk(key.holdAction, `${base}.holdAction`);
      walk(key.doubleAction, `${base}.doubleAction`);
      if (key.toggle && 'on' in key.toggle) {
        walk(key.toggle.on, `${base}.toggle.on`);
        walk(key.toggle.off, `${base}.toggle.off`);
      }
    });
  });
  // Touch-strip buttons and scrubber entries run actions too.
  const strip = config.touchStrip;
  const walkItems = (items: StripItemConfig[] | undefined, base: string): void => {
    items?.forEach((item, i) => {
      if (item.kind === 'button') walk(item.action, `${base}[${i}].action`);
      else if (item.kind === 'scrubber') item.items.forEach((entry, e) => walk(entry.action, `${base}[${i}].items[${e}].action`));
    });
  };
  if (strip) {
    walkItems(strip.items, 'touchStrip.items');
    for (const app of strip.apps) walkItems(app.items, `touchStrip.apps[${JSON.stringify(app.match.slice(0, 40))}]`);
  }
  return out;
}
