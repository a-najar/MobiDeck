// v1.4 deck-editor transforms for folders and follow-the-frontmost-app (track T3).
//
// Like profile-editor.ts, these work on a *copy* of the raw profile.json object (unknown fields
// survive) and never validate on their own: `applyEdit` re-validates every result with the normal
// config validator before anything is written. The window is untrusted, so `parseT3EditRequest`
// checks every field before an edit is even attempted.

import { LIMITS } from '../config.ts';
import { firstFreeSlot, fitText, slugify, uniqueId } from '../profile-editor.ts';
import { FOLLOW_LIMITS } from './config.ts';

type Raw = Record<string, unknown>;

export type T3Edit =
  /** A folder key on `pageId` plus a new hidden page (with a Back key in slot 0) it opens. */
  | { kind: 'addFolder'; pageId: string; slot?: number; name: string }
  /** Removes a folder key and its folder page (only when the folder holds nothing but Back keys). */
  | { kind: 'removeFolder'; keyId: string }
  /** Shows `pageId` when the app `match` comes to the front (replaces that app's previous page). */
  | { kind: 'setFollowApp'; pageId: string; match: string }
  | { kind: 'removeFollowApp'; match: string }
  /** `defaultPage: null` removes the default (apps without an entry leave the phone where it is). */
  | { kind: 'setFollowApps'; enabled?: boolean; defaultPage?: string | null };

export type T3Draft = { ok: true; profile: Raw; pageId?: string; keyId?: string } | { ok: false; message: string };

const ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;
const MAX_SLOTS = LIMITS.maxColumns * LIMITS.maxRows;
const fail = (message: string): T3Draft => ({ ok: false, message });

const isRecord = (value: unknown): value is Raw => typeof value === 'object' && value !== null && !Array.isArray(value);
const pagesOf = (profile: Raw): Raw[] => profile['pages'] as Raw[];
const keysOf = (page: Raw): Raw[] => page['keys'] as Raw[];
const findPage = (profile: Raw, pageId: string): Raw | undefined => pagesOf(profile).find((p) => p['id'] === pageId);
const allPageIds = (profile: Raw): Set<string> => new Set(pagesOf(profile).map((p) => String(p['id'])));
const allKeyIds = (profile: Raw): Set<string> => new Set(pagesOf(profile).flatMap((p) => keysOf(p).map((k) => String(k['id']))));

function locateKey(profile: Raw, keyId: string): { page: Raw; index: number; key: Raw } | undefined {
  for (const page of pagesOf(profile)) {
    const index = keysOf(page).findIndex((k) => k['id'] === keyId);
    if (index >= 0) return { page, index, key: keysOf(page)[index] as Raw };
  }
  return undefined;
}

// ---------------------------------------------------------------------------------------------
// Folders

function addFolder(profile: Raw, edit: Extract<T3Edit, { kind: 'addFolder' }>): T3Draft {
  const pages = pagesOf(profile);
  const parentIndex = pages.findIndex((p) => p['id'] === edit.pageId);
  if (parentIndex < 0) return fail('That page no longer exists.');
  if (pages.length >= LIMITS.maxPages) return fail(`A profile can have at most ${LIMITS.maxPages} pages, and a folder is a page.`);
  const name = edit.name.replace(/\s+/g, ' ').trim();
  if (name.length === 0 || name.length > LIMITS.maxPageName) return fail(`Folder names must be 1–${LIMITS.maxPageName} characters.`);

  const parent = pages[parentIndex] as Raw;
  const slots = (profile['columns'] as number) * (profile['rows'] as number);
  let slot = edit.slot;
  if (slot === undefined) {
    slot = firstFreeSlot(parent, slots);
    if (slot === undefined) return fail(`“${String(parent['name'])}” is full. Make room for the folder key first.`);
  } else {
    if (!Number.isInteger(slot) || slot < 0 || slot >= slots) return fail('That slot is outside the grid.');
    if (keysOf(parent).some((k) => k['slot'] === slot)) return fail('That slot is already taken.');
  }

  const base = slugify(name, 'folder');
  const pageId = uniqueId(base, allPageIds(profile));
  const keyIds = allKeyIds(profile);
  const folderKeyId = uniqueId(`folder-${base}`.slice(0, 56).replace(/-+$/, ''), keyIds);
  keyIds.add(folderKeyId);
  const backKeyId = uniqueId(`${pageId.slice(0, 56).replace(/-+$/, '')}-back`, keyIds);

  keysOf(parent).push({ id: folderKeyId, slot, label: fitText(name, LIMITS.maxLabel), folder: pageId });
  // Right after its parent, so the editor's tabs keep a folder next to where it lives.
  pages.splice(parentIndex + 1, 0, { id: pageId, name, hidden: true, keys: [{ id: backKeyId, slot: 0, label: 'Back', back: true }] });
  return { ok: true, profile, pageId, keyId: folderKeyId };
}

function removeFolder(profile: Raw, keyId: string): T3Draft {
  const found = locateKey(profile, keyId);
  if (!found) return fail('That key no longer exists.');
  const target = found.key['folder'];
  if (typeof target !== 'string') return fail('That key is not a folder.');
  keysOf(found.page).splice(found.index, 1);
  const parentId = String(found.page['id']);

  // Another folder key may open the same page; then only this key goes.
  const stillUsed = pagesOf(profile).some((p) => keysOf(p).some((k) => k['folder'] === target));
  const pages = pagesOf(profile);
  const pageIndex = pages.findIndex((p) => p['id'] === target);
  if (stillUsed || pageIndex < 0) return { ok: true, profile, pageId: parentId };
  const folderPage = pages[pageIndex] as Raw;
  if (keysOf(folderPage).some((k) => k['back'] !== true)) {
    return fail(`“${String(folderPage['name'])}” still has keys. Move or remove them first.`);
  }
  pages.splice(pageIndex, 1);
  dropFollowAppsFor(profile, target);
  return { ok: true, profile, pageId: parentId };
}

// ---------------------------------------------------------------------------------------------
// Follow the frontmost app

function followBlock(profile: Raw): Raw {
  const existing = profile['followApps'];
  if (isRecord(existing)) {
    if (!Array.isArray(existing['apps'])) existing['apps'] = [];
    return existing;
  }
  const block: Raw = { apps: [] };
  profile['followApps'] = block;
  return block;
}

const sameMatch = (a: unknown, b: string): boolean => typeof a === 'string' && a.trim().toLowerCase() === b.trim().toLowerCase();

function setFollowApp(profile: Raw, edit: Extract<T3Edit, { kind: 'setFollowApp' }>): T3Draft {
  if (!findPage(profile, edit.pageId)) return fail('That page no longer exists.');
  const match = edit.match.trim();
  if (match.length === 0 || match.length > FOLLOW_LIMITS.maxMatch || CONTROL_CHARS.test(match)) return fail('Pick an app from the list.');
  const block = followBlock(profile);
  const apps = (block['apps'] as unknown[]).filter((entry) => !(isRecord(entry) && sameMatch(entry['match'], match)));
  if (apps.length >= FOLLOW_LIMITS.maxApps) return fail(`At most ${FOLLOW_LIMITS.maxApps} apps can switch pages.`);
  apps.push({ match, page: edit.pageId });
  block['apps'] = apps;
  return { ok: true, profile, pageId: edit.pageId };
}

function removeFollowApp(profile: Raw, match: string): T3Draft {
  const block = profile['followApps'];
  if (!isRecord(block) || !Array.isArray(block['apps'])) return fail('That app no longer switches pages.');
  const entry = (block['apps'] as unknown[]).find((e) => isRecord(e) && sameMatch(e['match'], match));
  if (!entry) return fail('That app no longer switches pages.');
  block['apps'] = (block['apps'] as unknown[]).filter((e) => e !== entry);
  const page = (entry as Raw)['page'];
  return { ok: true, profile, ...(typeof page === 'string' ? { pageId: page } : {}) };
}

function setFollowApps(profile: Raw, edit: Extract<T3Edit, { kind: 'setFollowApps' }>): T3Draft {
  const block = followBlock(profile);
  if (edit.enabled !== undefined) block['enabled'] = edit.enabled;
  if (edit.defaultPage === null) delete block['defaultPage'];
  else if (edit.defaultPage !== undefined) {
    if (!findPage(profile, edit.defaultPage)) return fail('That page no longer exists.');
    block['defaultPage'] = edit.defaultPage;
  }
  return { ok: true, profile };
}

/**
 * Removes every follow-app entry (and the default) that points at `pageId`, so deleting a page
 * never leaves a mapping the validator would reject.
 */
export function dropFollowAppsFor(profile: Raw, pageId: string): void {
  const block = profile['followApps'];
  if (!isRecord(block)) return;
  if (Array.isArray(block['apps'])) block['apps'] = (block['apps'] as unknown[]).filter((e) => !(isRecord(e) && e['page'] === pageId));
  if (block['defaultPage'] === pageId) delete block['defaultPage'];
}

/** Applies one T3 edit to `profile` (already a copy; mutated in place). */
export function applyT3Edit(profile: Raw, edit: T3Edit): T3Draft {
  switch (edit.kind) {
    case 'addFolder':
      return addFolder(profile, edit);
    case 'removeFolder':
      return removeFolder(profile, edit.keyId);
    case 'setFollowApp':
      return setFollowApp(profile, edit);
    case 'removeFollowApp':
      return removeFollowApp(profile, edit.match);
    case 'setFollowApps':
      return setFollowApps(profile, edit);
  }
}

// ---------------------------------------------------------------------------------------------
// IPC input check (the window is untrusted). Undefined for anything malformed.

const isId = (value: unknown): value is string => typeof value === 'string' && ID_RE.test(value);
const isSlot = (value: unknown): value is number => typeof value === 'number' && Number.isInteger(value) && value >= 0 && value < MAX_SLOTS;
const isText = (value: unknown, max: number): value is string => typeof value === 'string' && value.length <= max && !CONTROL_CHARS.test(value);

export function parseT3EditRequest(r: Raw): T3Edit | undefined {
  switch (r['kind']) {
    case 'addFolder':
      if (!isId(r['pageId']) || !isText(r['name'], 256) || (r['slot'] !== undefined && !isSlot(r['slot']))) return undefined;
      return { kind: 'addFolder', pageId: r['pageId'], name: r['name'], ...(r['slot'] === undefined ? {} : { slot: r['slot'] as number }) };
    case 'removeFolder':
      return isId(r['keyId']) ? { kind: 'removeFolder', keyId: r['keyId'] } : undefined;
    case 'setFollowApp':
      return isId(r['pageId']) && isText(r['match'], FOLLOW_LIMITS.maxMatch) ? { kind: 'setFollowApp', pageId: r['pageId'], match: r['match'] } : undefined;
    case 'removeFollowApp':
      return isText(r['match'], FOLLOW_LIMITS.maxMatch) ? { kind: 'removeFollowApp', match: r['match'] } : undefined;
    case 'setFollowApps': {
      const enabled = r['enabled'];
      const defaultPage = r['defaultPage'];
      if (enabled !== undefined && typeof enabled !== 'boolean') return undefined;
      if (defaultPage !== undefined && defaultPage !== null && !isId(defaultPage)) return undefined;
      if (enabled === undefined && defaultPage === undefined) return undefined;
      return {
        kind: 'setFollowApps',
        ...(enabled === undefined ? {} : { enabled }),
        ...(defaultPage === undefined ? {} : { defaultPage: defaultPage as string | null }),
      };
    }
    default:
      return undefined;
  }
}
