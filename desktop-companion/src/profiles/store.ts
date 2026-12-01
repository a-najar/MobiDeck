// v1.4 profile index (track T6): several decks on one desktop.
//
// - <dataDir>/profile.json is the profile with id "default". It never moves, so upgrading from
//   v1.3 needs no migration: the existing profile simply becomes the default deck (and stays
//   active until the user picks another one).
// - Every further deck is <dataDir>/profiles/<id>.json, same schema as profile.json.
// - A deck's display name is the `name` inside its file (so hand edits rename it too).
// - Ids are [a-z0-9-] slugs of the name, unique, never "default". Ids are validated before any
//   path is built from them, so an id can never escape the profiles directory.
//
// Everything is written atomically with private permissions (storage.ts).

import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, chmodSync } from 'node:fs';
import { join } from 'node:path';
import { LIMITS, formatErrors, parseConfigText, validateProfileConfig } from '../config.ts';
import type { ConfigResult } from '../config.ts';
import { DIR_MODE, writePrivateFile } from '../storage.ts';

export const DEFAULT_PROFILE_ID = 'default';
export const PROFILE_FILE = 'profile.json';
export const PROFILES_DIR = 'profiles';
/** Same cap as the wire `profiles` message (PROTOCOL.md: ≤ 50 profiles). */
export const MAX_PROFILES = 50;

const PROFILE_ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
const SLUG_MAX = 40;
// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

export interface ProfileEntry {
  id: string;
  /** The `name` in the file; the id when the file can't be read. */
  name: string;
  path: string;
  /** False when the file is not a valid profile (it can't be switched to until fixed). */
  valid: boolean;
  error?: string;
}

export type StoreResult<T> = { ok: true; value: T } | { ok: false; message: string };

export interface ProfileStore {
  readonly dataDir: string;
  /** Default first, then the others by name. */
  list(): ProfileEntry[];
  has(id: string): boolean;
  /** Path of an existing deck, or undefined (also for ids that aren't well-formed). */
  pathFor(id: string): string | undefined;
  load(id: string): ConfigResult | undefined;
  /** Raw JSON of a deck (for export), or undefined. */
  readJson(id: string): Record<string, unknown> | undefined;
  /** Writes a new deck from a profile object (its `name` is replaced by [name]). */
  add(name: string, profile: Record<string, unknown>): StoreResult<string>;
  /** A new deck with one empty page and the given grid. */
  create(name: string, grid?: { columns: number; rows: number }): StoreResult<string>;
  duplicate(id: string, name: string): StoreResult<string>;
  rename(id: string, name: string): StoreResult<void>;
  /** Deletes a deck file. The default deck can't be deleted. */
  remove(id: string): StoreResult<void>;
}

export function isProfileId(id: unknown): id is string {
  return typeof id === 'string' && PROFILE_ID_RE.test(id);
}

/** Display-name rule (same as profile.json `name`). Returns the trimmed name or an error. */
export function checkProfileName(name: unknown): StoreResult<string> {
  if (typeof name !== 'string') return { ok: false, message: 'The name must be text.' };
  const trimmed = name.trim();
  if (trimmed.length === 0) return { ok: false, message: 'The name must not be empty.' };
  if (trimmed.length > LIMITS.maxProfileName) return { ok: false, message: `The name is longer than ${LIMITS.maxProfileName} characters.` };
  if (CONTROL_CHARS.test(trimmed)) return { ok: false, message: 'The name must not contain control characters.' };
  return { ok: true, value: trimmed };
}

/** "My Stream Deck!" → "my-stream-deck"; never empty, never "default". */
export function slugify(name: string): string {
  const slug = name
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, SLUG_MAX)
    .replace(/-+$/g, '');
  return slug.length === 0 || slug === DEFAULT_PROFILE_ID ? 'deck' : slug;
}

type Raw = Record<string, unknown>;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function createProfileStore(dataDir: string): ProfileStore {
  const dir = join(dataDir, PROFILES_DIR);
  const defaultPath = join(dataDir, PROFILE_FILE);

  const pathFor = (id: string): string | undefined => {
    if (!isProfileId(id)) return undefined;
    const path = id === DEFAULT_PROFILE_ID ? defaultPath : join(dir, `${id}.json`);
    return existsSync(path) ? path : undefined;
  };

  const otherIds = (): string[] => {
    if (!existsSync(dir)) return [];
    return readdirSync(dir)
      .filter((file) => file.endsWith('.json'))
      .map((file) => file.slice(0, -'.json'.length))
      .filter((id) => isProfileId(id) && id !== DEFAULT_PROFILE_ID);
  };

  const entry = (id: string, path: string): ProfileEntry => {
    let text: string;
    try {
      text = readFileSync(path, 'utf8');
    } catch (error) {
      return { id, name: id, path, valid: false, error: (error as Error).message };
    }
    const result = parseConfigText(text);
    if (result.ok) return { id, name: result.config.name, path, valid: true };
    let name = id;
    try {
      const json: unknown = JSON.parse(text);
      if (isRecord(json) && typeof json['name'] === 'string' && json['name'].trim().length > 0) name = json['name'].slice(0, LIMITS.maxProfileName);
    } catch {
      // keep the id as the name
    }
    return { id, name, path, valid: false, error: formatErrors(result.errors) };
  };

  const readJson = (id: string): Raw | undefined => {
    const path = pathFor(id);
    if (!path) return undefined;
    try {
      const json: unknown = JSON.parse(readFileSync(path, 'utf8'));
      return isRecord(json) ? json : undefined;
    } catch {
      return undefined;
    }
  };

  const ensureDir = (): void => {
    mkdirSync(dir, { recursive: true, mode: DIR_MODE });
    chmodSync(dir, DIR_MODE);
  };

  const uniqueId = (name: string): string => {
    const base = slugify(name);
    const taken = new Set([DEFAULT_PROFILE_ID, ...otherIds()]);
    if (!taken.has(base)) return base;
    for (let n = 2; ; n++) {
      const candidate = `${base}-${n}`;
      if (!taken.has(candidate)) return candidate;
    }
  };

  const writeValidated = (path: string, profile: Raw): StoreResult<void> => {
    const validated = validateProfileConfig(profile);
    if (!validated.ok) return { ok: false, message: `Not a valid deck:\n${formatErrors(validated.errors)}` };
    writePrivateFile(path, `${JSON.stringify(profile, null, 2)}\n`);
    return { ok: true, value: undefined };
  };

  const add = (name: string, profile: Raw): StoreResult<string> => {
    const checked = checkProfileName(name);
    if (!checked.ok) return checked;
    if (otherIds().length + 1 >= MAX_PROFILES) return { ok: false, message: `You can have at most ${MAX_PROFILES} decks.` };
    ensureDir();
    const id = uniqueId(checked.value);
    const written = writeValidated(join(dir, `${id}.json`), { ...profile, name: checked.value });
    return written.ok ? { ok: true, value: id } : written;
  };

  return {
    dataDir,
    list() {
      const others = otherIds()
        .map((id) => entry(id, join(dir, `${id}.json`)))
        .sort((a, b) => a.name.localeCompare(b.name) || a.id.localeCompare(b.id));
      const all = existsSync(defaultPath) ? [entry(DEFAULT_PROFILE_ID, defaultPath), ...others] : others;
      return all.slice(0, MAX_PROFILES);
    },
    has: (id) => pathFor(id) !== undefined,
    pathFor,
    load(id) {
      const path = pathFor(id);
      if (!path) return undefined;
      try {
        return parseConfigText(readFileSync(path, 'utf8'));
      } catch (error) {
        return { ok: false, errors: [{ path: '$', message: (error as Error).message }] };
      }
    },
    readJson,
    add,
    create(name, grid) {
      const columns = grid?.columns ?? 5;
      const rows = grid?.rows ?? 3;
      return add(name, { name, columns, rows, pages: [{ id: 'main', name: 'Main', keys: [] }] });
    },
    duplicate(id, name) {
      const source = readJson(id);
      if (!source) return { ok: false, message: 'That deck no longer exists.' };
      return add(name, structuredClone(source));
    },
    rename(id, name) {
      const checked = checkProfileName(name);
      if (!checked.ok) return checked;
      const path = pathFor(id);
      const json = readJson(id);
      if (!path || !json) return { ok: false, message: 'That deck no longer exists or is not valid JSON.' };
      return writeValidated(path, { ...json, name: checked.value });
    },
    remove(id) {
      if (id === DEFAULT_PROFILE_ID) return { ok: false, message: 'The default deck (profile.json) can’t be deleted.' };
      const path = pathFor(id);
      if (!path) return { ok: false, message: 'That deck no longer exists.' };
      rmSync(path, { force: true });
      return { ok: true, value: undefined };
    },
  };
}
