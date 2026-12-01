// Visual deck editing: PURE transforms on the parsed profile.json object, plus one atomic writer.
//
// Transforms work on the raw JSON object (not the validated ProfileConfig), so fields this
// program doesn't know about — on the profile, pages or keys — survive an edit untouched. Every
// result is re-validated with the normal config validator before anything is written.

import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { LIMITS, formatErrors, validateProfileConfig } from './config.ts';
import type { ProfileConfig } from './config.ts';
import { singleOpenApp } from './images/source.ts';
import { writePrivateFile } from './storage.ts';
import { CONTROL_IDS, STRIP_LIMITS } from './strip/config.ts';
import type { ControlId } from './strip/config.ts';
import { isIconName } from './icons.ts';
import type { IconName } from './icons.ts';
import { parseActionParams } from './action-catalog.ts';
import type { ActionParams, NewKey } from './action-catalog.ts';
import type { Action } from './actions/types.ts';
import { GESTURE_FIELD, gestureBlocker, isDelayMs, isExtraGesture, isGestureSlot, mergeForPlatform, parseStepRequests } from './multi-step.ts';
import type { ExtraGestureSlot, KeyGestureSlot, StepRequest } from './multi-step.ts';
import { MAX_CLIP_INDEX, MAX_MULTI_DELAY_MS } from './actions/validate.ts';
import { applyT3Edit, dropFollowAppsFor, parseT3EditRequest } from './follow/editor.ts';
import type { T3Edit } from './follow/editor.ts';
import { removeSnippet, setSnippet } from './snippets/edit.ts';
import { SNIPPET_LIMITS } from './snippets/config.ts';
import { addClipboardPage } from './clipboard/page-edit.ts';

export type PlatformKey = 'mac' | 'windows';
type Raw = Record<string, unknown>;

export interface AppChoice {
  name: string;
  /** macOS .app path / Windows .lnk path. */
  path: string;
}

export type ProfileEdit =
  | { kind: 'addApp'; pageId: string; slot?: number; app: AppChoice }
  | { kind: 'setApp'; keyId: string; app: AppChoice }
  /** A key built by the action catalogue (never from the window directly). */
  | { kind: 'addKey'; pageId: string; slot?: number; key: NewKey }
  /** Gives an existing key the catalogue-built action, label and icon; keeps id, slot, colours. */
  | { kind: 'replaceAction'; keyId: string; key: NewKey }
  /** v1.3 named icon; `null` = automatic (derived from the action / the app's picture). */
  | { kind: 'setIcon'; keyId: string; icon: IconName | null }
  | { kind: 'moveKey'; keyId: string; toPageId: string; toSlot?: number }
  | { kind: 'removeKey'; keyId: string }
  | { kind: 'renameKey'; keyId: string; label: string }
  | { kind: 'addPage'; name: string }
  | { kind: 'renamePage'; pageId: string; name: string }
  | { kind: 'removePage'; pageId: string }
  /** v1.2 Touch strip switches and control-strip order; leaves `items` / `apps` untouched. */
  | { kind: 'setStrip'; enabled?: boolean; escape?: boolean; functionKeys?: boolean; controls?: ControlId[] }
  /**
   * v1.4 (T2): gives a key's tap / hold / double-tap an action built in main (from the catalogue or
   * the multi-step editor; never from the window). Keeps the key's face; `label` renames it (tap only).
   */
  | { kind: 'setGestureAction'; keyId: string; gesture: KeyGestureSlot; action: Action; label?: string }
  /** v1.4 (T2): removes a key's hold / double-tap action (the phone stops waiting for that gesture). */
  | { kind: 'clearGestureAction'; keyId: string; gesture: ExtraGestureSlot }

  /** v1.4 folders and follow-the-frontmost-app (track T3; see follow/editor.ts). */
  | T3Edit
  /** v1.4 (T4): adds a snippet to the library (no `id`) or changes the one with `id`. */
  | { kind: 'setSnippet'; id?: string; name: string; text: string }
  /** v1.4 (T4): removes a snippet no key uses. */
  | { kind: 'removeSnippet'; id: string }
  /** v1.4 (T4): a new page of "paste recent clipboard item n" keys. */
  | { kind: 'addClipboardPage'; count?: number };

/**
 * What the window may send: like ProfileEdit, but apps are named by path only (main looks them
 * up) and actions by catalogue entry id + parameters (main builds them; see action-catalog.ts).
 */
export type EditRequest =
  | { kind: 'addApp'; pageId: string; slot?: number; appPath: string }
  | { kind: 'setApp'; keyId: string; appPath: string }
  | { kind: 'addAction'; pageId: string; slot?: number; entryId: string; params: ActionParams }
  | { kind: 'setAction'; keyId: string; entryId: string; params: ActionParams }
  /** v1.4 (T2): a key's tap / hold / double-tap becomes these steps (one step: a plain action). */
  | { kind: 'setSteps'; keyId: string; gesture: KeyGestureSlot; steps: StepRequest[]; delayMs: number; label?: string }
  /** v1.4 (T2): a new key running these steps. */
  | { kind: 'addSteps'; pageId: string; slot?: number; steps: StepRequest[]; delayMs: number; label: string }
  | Exclude<ProfileEdit, { kind: 'addApp' } | { kind: 'setApp' } | { kind: 'addKey' } | { kind: 'replaceAction' } | { kind: 'setGestureAction' }>;

export type EditOutcome =
  | { ok: true; profile: Raw; config: ProfileConfig; pageId?: string; keyId?: string }
  | { ok: false; message: string };

const ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;
const MAX_SLOTS = LIMITS.maxColumns * LIMITS.maxRows;
const MAX_REQUEST_TEXT = 256;
export const MAX_APP_PATH = 1024;

// ---------------------------------------------------------------------------------------------
// Small helpers

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function pagesOf(profile: Raw): Raw[] {
  return profile['pages'] as Raw[];
}

function keysOf(page: Raw): Raw[] {
  return page['keys'] as Raw[];
}

function slotCount(profile: Raw): number {
  return (profile['columns'] as number) * (profile['rows'] as number);
}

function findPage(profile: Raw, pageId: string): Raw | undefined {
  return pagesOf(profile).find((p) => p['id'] === pageId);
}

function locateKey(profile: Raw, keyId: string): { page: Raw; index: number; key: Raw } | undefined {
  for (const page of pagesOf(profile)) {
    const index = keysOf(page).findIndex((k) => k['id'] === keyId);
    if (index >= 0) return { page, index, key: keysOf(page)[index] as Raw };
  }
  return undefined;
}

export function firstFreeSlot(page: Raw, slots: number): number | undefined {
  const used = new Set(keysOf(page).map((k) => k['slot']));
  for (let slot = 0; slot < slots; slot++) if (!used.has(slot)) return slot;
  return undefined;
}

/** "Visual Studio Code" → "visual-studio-code"; non-Latin names fall back to `fallback`. */
export function slugify(name: string, fallback: string): string {
  const slug = name
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 40)
    .replace(/-+$/, '');
  return slug || fallback;
}

/** `base`, else `base-2`, `base-3`, … — never colliding with `taken`. */
export function uniqueId(base: string, taken: ReadonlySet<string>): string {
  if (!taken.has(base)) return base;
  for (let n = 2; ; n++) {
    const candidate = `${base}-${n}`;
    if (!taken.has(candidate)) return candidate;
  }
}

/** Shortens to the label limit with an ellipsis, without splitting a surrogate pair. */
export function fitText(text: string, max: number): string {
  const clean = text.replace(/\s+/g, ' ').trim();
  if (clean.length <= max) return clean;
  let cut = max - 1;
  const code = clean.charCodeAt(cut - 1);
  if (code >= 0xd800 && code <= 0xdbff) cut -= 1;
  return `${clean.slice(0, cut).trimEnd()}…`;
}

function allKeyIds(profile: Raw): Set<string> {
  return new Set(pagesOf(profile).flatMap((p) => keysOf(p).map((k) => String(k['id']))));
}

function allPageIds(profile: Raw): Set<string> {
  return new Set(pagesOf(profile).map((p) => String(p['id'])));
}

function openAppAction(platform: PlatformKey, path: string): Raw {
  return { [platform]: { type: 'openApp', app: path } };
}

type Draft = { ok: true; profile: Raw; pageId?: string; keyId?: string } | { ok: false; message: string };
const fail = (message: string): Draft => ({ ok: false, message });

// ---------------------------------------------------------------------------------------------
// Transforms. Each takes a *copy* it may mutate; `applyEdit` does the copying and validation.

function newPage(profile: Raw, name: string): Draft {
  const pages = pagesOf(profile);
  if (pages.length >= LIMITS.maxPages) return fail(`A profile can have at most ${LIMITS.maxPages} pages.`);
  const trimmed = name.trim();
  if (trimmed.length === 0 || trimmed.length > LIMITS.maxPageName) return fail(`Page names must be 1–${LIMITS.maxPageName} characters.`);
  const id = uniqueId(slugify(trimmed, 'page'), allPageIds(profile));
  pages.push({ id, name: trimmed, keys: [] });
  return { ok: true, profile, pageId: id };
}

function nextPageName(profile: Raw, base: string): string {
  const names = new Set(pagesOf(profile).map((p) => String(p['name'])));
  if (!names.has(base)) return base;
  for (let n = 2; ; n++) if (!names.has(`${base} ${n}`)) return `${base} ${n}`;
}

/** The requested free slot, or the first free one — on a new page named `overflowPage` if full. */
function placeNewKey(profile: Raw, pageId: string, requested: number | undefined, overflowPage: string): { ok: true; page: Raw; slot: number } | { ok: false; message: string } {
  const page = findPage(profile, pageId);
  if (!page) return { ok: false, message: 'That page no longer exists.' };
  const slots = slotCount(profile);
  if (requested !== undefined) {
    if (!Number.isInteger(requested) || requested < 0 || requested >= slots) return { ok: false, message: 'That slot is outside the grid.' };
    if (keysOf(page).some((k) => k['slot'] === requested)) return { ok: false, message: 'That slot is already taken.' };
    return { ok: true, page, slot: requested };
  }
  const slot = firstFreeSlot(page, slots);
  if (slot !== undefined) return { ok: true, page, slot };
  // Current page is full: use an earlier overflow page ("Actions", "Actions 2", …) with room,
  // else put the key on a new one.
  const overflow = new RegExp(`^${overflowPage}( \\d+)?$`);
  for (const candidate of pagesOf(profile)) {
    if (!overflow.test(String(candidate['name']))) continue;
    const free = firstFreeSlot(candidate, slots);
    if (free !== undefined) return { ok: true, page: candidate, slot: free };
  }
  const created = newPage(profile, nextPageName(profile, overflowPage));
  if (!created.ok) return { ok: false, message: `This page is full and ${created.message.charAt(0).toLowerCase()}${created.message.slice(1)}` };
  return { ok: true, page: findPage(profile, created.pageId as string) as Raw, slot: 0 };
}

function addAppKey(profile: Raw, edit: Extract<ProfileEdit, { kind: 'addApp' }>, platform: PlatformKey): Draft {
  const placed = placeNewKey(profile, edit.pageId, edit.slot, 'Apps');
  if (!placed.ok) return placed;
  const id = uniqueId(`app-${slugify(edit.app.name, 'app')}`, allKeyIds(profile));
  // No glyph, colours or image: the icon comes automatically from the openApp action.
  keysOf(placed.page).push({ id, slot: placed.slot, label: fitText(edit.app.name, LIMITS.maxLabel), action: openAppAction(platform, edit.app.path) });
  return { ok: true, profile, pageId: String(placed.page['id']), keyId: id };
}

/** The fields a catalogue key contributes (no glyph, no colours). */
function keyFields(key: NewKey): Raw {
  return {
    label: fitText(key.label, LIMITS.maxLabel),
    ...(key.icon === undefined ? {} : { icon: key.icon }),
    ...(key.image === null ? { image: null } : {}),
    ...(key.action === undefined ? {} : { action: structuredClone(key.action) as unknown as Raw }),
    ...(key.toggle === undefined ? {} : { toggle: structuredClone(key.toggle) as unknown as Raw }),
    ...(key.live === undefined ? {} : { live: structuredClone(key.live) as unknown as Raw }),
  };
}

function addActionKey(profile: Raw, edit: Extract<ProfileEdit, { kind: 'addKey' }>): Draft {
  const placed = placeNewKey(profile, edit.pageId, edit.slot, 'Actions');
  if (!placed.ok) return placed;
  const base = ID_RE.test(edit.key.idBase) ? edit.key.idBase : 'key';
  const id = uniqueId(base.slice(0, 56).replace(/-+$/, ''), allKeyIds(profile));
  keysOf(placed.page).push({ id, slot: placed.slot, ...keyFields(edit.key) });
  return { ok: true, profile, pageId: String(placed.page['id']), keyId: id };
}

function changeKeyAction(profile: Raw, edit: Extract<ProfileEdit, { kind: 'replaceAction' }>): Draft {
  const found = locateKey(profile, edit.keyId);
  if (!found) return fail('That key no longer exists.');
  const { key } = found;
  // The old face belonged to the old action; v1.4: so did a toggle / live definition.
  delete key['glyph'];
  delete key['icon'];
  delete key['image'];
  delete key['action'];
  delete key['toggle'];
  delete key['live'];
  Object.assign(key, keyFields(edit.key));
  return { ok: true, profile, pageId: String(found.page['id']), keyId: edit.keyId };
}

function setKeyIcon(profile: Raw, config: ProfileConfig, edit: Extract<ProfileEdit, { kind: 'setIcon' }>, platform: PlatformKey): Draft {
  const found = locateKey(profile, edit.keyId);
  if (!found) return fail('That key no longer exists.');
  const { key } = found;
  if (edit.icon === null) {
    delete key['icon'];
    // `image: null` only hid the picture so the chosen icon showed; automatic brings it back.
    if (key['image'] === null) delete key['image'];
  } else {
    if (!isIconName(edit.icon)) return fail('That icon is not in the list.');
    key['icon'] = edit.icon;
    // A picture wins over an icon on the phone, so a chosen icon replaces the key's picture
    // (an image file, or an app's automatic icon).
    const parsed = config.pages.flatMap((p) => p.keys).find((k) => k.id === edit.keyId);
    const hasAutoPicture = key['image'] === undefined && parsed !== undefined && singleOpenApp(parsed.action, platform) !== undefined;
    if (typeof key['image'] === 'string' || hasAutoPicture) key['image'] = null;
  }
  return { ok: true, profile, pageId: String(found.page['id']), keyId: edit.keyId };
}

function setKeyApp(profile: Raw, config: ProfileConfig, edit: Extract<ProfileEdit, { kind: 'setApp' }>, platform: PlatformKey): Draft {
  const found = locateKey(profile, edit.keyId);
  if (!found) return fail('That key no longer exists.');
  const parsed = config.pages.flatMap((p) => p.keys).find((k) => k.id === edit.keyId);
  const { key } = found;
  const action = key['action'] as Raw;
  if (parsed && singleOpenApp(parsed.action, platform) !== undefined && action['type'] === undefined) {
    action[platform] = { type: 'openApp', app: edit.app.path }; // keep the other platform's app
  } else {
    key['action'] = openAppAction(platform, edit.app.path);
  }
  if (!parsed || singleOpenApp(parsed.action, platform) === undefined) {
    // Was another kind of action: its icon and glyph described that action, not the app.
    delete key['icon'];
    delete key['glyph'];
  }
  key['label'] = fitText(edit.app.name, LIMITS.maxLabel);
  delete key['image']; // a different app → its own automatic icon
  return { ok: true, profile, pageId: String(found.page['id']), keyId: edit.keyId };
}

function moveKey(profile: Raw, edit: Extract<ProfileEdit, { kind: 'moveKey' }>): Draft {
  const source = locateKey(profile, edit.keyId);
  if (!source) return fail('That key no longer exists.');
  const target = findPage(profile, edit.toPageId);
  if (!target) return fail('That page no longer exists.');
  const slots = slotCount(profile);
  const fromSlot = source.key['slot'] as number;
  const samePage = target === source.page;

  let toSlot = edit.toSlot;
  if (toSlot === undefined) {
    if (samePage) return { ok: true, profile, pageId: edit.toPageId, keyId: edit.keyId };
    toSlot = firstFreeSlot(target, slots);
    if (toSlot === undefined) return fail(`“${String(target['name'])}” is full.`);
  }
  if (!Number.isInteger(toSlot) || toSlot < 0 || toSlot >= slots) return fail('That slot is outside the grid.');
  if (samePage && toSlot === fromSlot) return { ok: true, profile, pageId: edit.toPageId, keyId: edit.keyId };

  const targetKeys = keysOf(target);
  const occupantIndex = targetKeys.findIndex((k) => k['slot'] === toSlot);
  const occupant = occupantIndex >= 0 ? (targetKeys[occupantIndex] as Raw) : undefined;
  if (samePage) {
    if (occupant) occupant['slot'] = fromSlot;
    source.key['slot'] = toSlot;
  } else if (occupant) {
    // Swap across pages, each key taking the other's place in its array.
    occupant['slot'] = fromSlot;
    source.key['slot'] = toSlot;
    keysOf(source.page)[source.index] = occupant;
    targetKeys[occupantIndex] = source.key;
  } else {
    keysOf(source.page).splice(source.index, 1);
    source.key['slot'] = toSlot;
    targetKeys.push(source.key);
  }
  return { ok: true, profile, pageId: edit.toPageId, keyId: edit.keyId };
}

function removeKey(profile: Raw, keyId: string): Draft {
  const found = locateKey(profile, keyId);
  if (!found) return fail('That key no longer exists.');
  keysOf(found.page).splice(found.index, 1);
  return { ok: true, profile, pageId: String(found.page['id']) };
}

function renameKey(profile: Raw, keyId: string, label: string): Draft {
  const found = locateKey(profile, keyId);
  if (!found) return fail('That key no longer exists.');
  const trimmed = label.replace(/\s+/g, ' ').trim();
  if (trimmed.length > LIMITS.maxLabel) return fail(`Labels can be at most ${LIMITS.maxLabel} characters.`);
  found.key['label'] = trimmed;
  return { ok: true, profile, pageId: String(found.page['id']), keyId };
}

function renamePage(profile: Raw, pageId: string, name: string): Draft {
  const page = findPage(profile, pageId);
  if (!page) return fail('That page no longer exists.');
  const trimmed = name.trim();
  if (trimmed.length === 0 || trimmed.length > LIMITS.maxPageName) return fail(`Page names must be 1–${LIMITS.maxPageName} characters.`);
  page['name'] = trimmed;
  return { ok: true, profile, pageId };
}

function removePage(profile: Raw, pageId: string): Draft {
  const pages = pagesOf(profile);
  const index = pages.findIndex((p) => p['id'] === pageId);
  if (index < 0) return fail('That page no longer exists.');
  if (keysOf(pages[index] as Raw).length > 0) return fail('Only empty pages can be deleted. Move or remove its keys first.');
  if (pages.length <= LIMITS.minPages) return fail('A profile needs at least one page.');
  pages.splice(index, 1);
  dropFollowAppsFor(profile, pageId); // v1.4: a deleted page can't stay a follow-app target
  const neighbour = pages[Math.min(index, pages.length - 1)] as Raw;
  return { ok: true, profile, pageId: String(neighbour['id']) };
}

function setStrip(profile: Raw, edit: Extract<ProfileEdit, { kind: 'setStrip' }>): Draft {
  const existing = profile['touchStrip'];
  const strip: Raw = isRecord(existing) ? existing : {};
  for (const field of ['enabled', 'escape', 'functionKeys'] as const) {
    if (edit[field] !== undefined) strip[field] = edit[field];
  }
  if (edit.controls !== undefined) strip['controls'] = [...edit.controls];
  profile['touchStrip'] = strip;
  return { ok: true, profile };
}

function setGestureAction(profile: Raw, config: ProfileConfig, edit: Extract<ProfileEdit, { kind: 'setGestureAction' }>, platform: PlatformKey): Draft {
  const found = locateKey(profile, edit.keyId);
  const parsed = config.pages.flatMap((p) => p.keys).find((k) => k.id === edit.keyId);
  if (!found || !parsed) return fail('That key no longer exists.');
  const blocked = gestureBlocker(parsed, edit.gesture);
  if (blocked) return fail(blocked);
  const field = GESTURE_FIELD[edit.gesture];
  found.key[field] = structuredClone(mergeForPlatform(parsed[field], edit.action, platform)) as unknown as Raw;
  if (edit.label !== undefined && edit.gesture === 'tap') {
    const label = edit.label.replace(/\s+/g, ' ').trim();
    if (label.length > LIMITS.maxLabel) return fail(`Labels can be at most ${LIMITS.maxLabel} characters.`);
    found.key['label'] = label;
  }
  return { ok: true, profile, pageId: String(found.page['id']), keyId: edit.keyId };
}

function clearGestureAction(profile: Raw, edit: Extract<ProfileEdit, { kind: 'clearGestureAction' }>): Draft {
  const found = locateKey(profile, edit.keyId);
  if (!found) return fail('That key no longer exists.');
  delete found.key[GESTURE_FIELD[edit.gesture]];
  return { ok: true, profile, pageId: String(found.page['id']), keyId: edit.keyId };
}

/**
 * Applies one edit to a copy of `profile` (the parsed profile.json) and re-validates the result.
 * The input is never mutated. `profile` must itself be a valid profile.
 */
export function applyEdit(profile: unknown, edit: ProfileEdit, platform: PlatformKey): EditOutcome {
  const before = validateProfileConfig(profile);
  if (!before.ok) return { ok: false, message: `profile.json has errors; fix them first:\n${formatErrors(before.errors)}` };
  const copy = structuredClone(profile) as Raw;
  let draft: Draft;
  switch (edit.kind) {
    case 'addApp':
      draft = addAppKey(copy, edit, platform);
      break;
    case 'setApp':
      draft = setKeyApp(copy, before.config, edit, platform);
      break;
    case 'addKey':
      draft = addActionKey(copy, edit);
      break;
    case 'replaceAction':
      draft = changeKeyAction(copy, edit);
      break;
    case 'setIcon':
      draft = setKeyIcon(copy, before.config, edit, platform);
      break;
    case 'moveKey':
      draft = moveKey(copy, edit);
      break;
    case 'removeKey':
      draft = removeKey(copy, edit.keyId);
      break;
    case 'renameKey':
      draft = renameKey(copy, edit.keyId, edit.label);
      break;
    case 'addPage':
      draft = newPage(copy, edit.name);
      break;
    case 'renamePage':
      draft = renamePage(copy, edit.pageId, edit.name);
      break;
    case 'removePage':
      draft = removePage(copy, edit.pageId);
      break;
    case 'setStrip':
      draft = setStrip(copy, edit);
      break;
    case 'setGestureAction':
      draft = setGestureAction(copy, before.config, edit, platform);
      break;
    case 'clearGestureAction':
      draft = clearGestureAction(copy, edit);
      break;
    case 'addFolder':
    case 'removeFolder':
    case 'setFollowApp':
    case 'removeFollowApp':
    case 'setFollowApps':
      draft = applyT3Edit(copy, edit);
      break;
    case 'setSnippet':
      draft = setSnippet(copy, edit);
      break;
    case 'removeSnippet':
      draft = removeSnippet(copy, edit.id);
      break;
    case 'addClipboardPage':
      draft = addClipboardPage(copy, edit.count);
      break;
  }
  if (!draft.ok) return draft;
  const after = validateProfileConfig(draft.profile);
  if (!after.ok) return { ok: false, message: `That change would make profile.json invalid:\n${formatErrors(after.errors)}` };
  return {
    ok: true,
    profile: draft.profile,
    config: after.config,
    ...(draft.pageId === undefined ? {} : { pageId: draft.pageId }),
    ...(draft.keyId === undefined ? {} : { keyId: draft.keyId }),
  };
}

// ---------------------------------------------------------------------------------------------
// IPC input check: the window is untrusted. Returns undefined for anything malformed.

function isId(value: unknown): value is string {
  return typeof value === 'string' && ID_RE.test(value);
}

function isText(value: unknown, max = MAX_REQUEST_TEXT): value is string {
  return typeof value === 'string' && value.length <= max && !CONTROL_CHARS.test(value);
}

function isSlot(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value < MAX_SLOTS;
}

function isAppPath(value: unknown): value is string {
  return typeof value === 'string' && value.length > 0 && value.length <= MAX_APP_PATH && !CONTROL_CHARS.test(value);
}

export function parseEditRequest(input: unknown): EditRequest | undefined {
  if (!isRecord(input)) return undefined;
  const r = input;
  switch (r['kind']) {
    case 'addApp':
      if (!isId(r['pageId']) || !isAppPath(r['appPath']) || (r['slot'] !== undefined && !isSlot(r['slot']))) return undefined;
      return { kind: 'addApp', pageId: r['pageId'], appPath: r['appPath'], ...(r['slot'] === undefined ? {} : { slot: r['slot'] as number }) };
    case 'setApp':
      return isId(r['keyId']) && isAppPath(r['appPath']) ? { kind: 'setApp', keyId: r['keyId'], appPath: r['appPath'] } : undefined;
    case 'addAction': {
      // Never a raw action: only an entry id and parameters the catalogue knows.
      if ('action' in r || !isId(r['pageId']) || !isId(r['entryId']) || (r['slot'] !== undefined && !isSlot(r['slot']))) return undefined;
      const params = parseActionParams(r['params']);
      if (!params) return undefined;
      return { kind: 'addAction', pageId: r['pageId'], entryId: r['entryId'], params, ...(r['slot'] === undefined ? {} : { slot: r['slot'] as number }) };
    }
    case 'setAction': {
      if ('action' in r || !isId(r['keyId']) || !isId(r['entryId'])) return undefined;
      const params = parseActionParams(r['params']);
      return params ? { kind: 'setAction', keyId: r['keyId'], entryId: r['entryId'], params } : undefined;
    }
    case 'setIcon':
      if (!isId(r['keyId']) || (r['icon'] !== null && !isIconName(r['icon']))) return undefined;
      return { kind: 'setIcon', keyId: r['keyId'], icon: r['icon'] as IconName | null };
    case 'moveKey':
      if (!isId(r['keyId']) || !isId(r['toPageId']) || (r['toSlot'] !== undefined && !isSlot(r['toSlot']))) return undefined;
      return { kind: 'moveKey', keyId: r['keyId'], toPageId: r['toPageId'], ...(r['toSlot'] === undefined ? {} : { toSlot: r['toSlot'] as number }) };
    case 'removeKey':
      return isId(r['keyId']) ? { kind: 'removeKey', keyId: r['keyId'] } : undefined;
    case 'renameKey':
      return isId(r['keyId']) && isText(r['label']) ? { kind: 'renameKey', keyId: r['keyId'], label: r['label'] } : undefined;
    case 'addPage':
      return isText(r['name']) ? { kind: 'addPage', name: r['name'] } : undefined;
    case 'renamePage':
      return isId(r['pageId']) && isText(r['name']) ? { kind: 'renamePage', pageId: r['pageId'], name: r['name'] } : undefined;
    case 'removePage':
      return isId(r['pageId']) ? { kind: 'removePage', pageId: r['pageId'] } : undefined;
    case 'setStrip':
      return parseSetStrip(r);
    case 'setSteps': {
      const steps = parseStepRequests(r['steps']);
      if (!steps || !isId(r['keyId']) || !isGestureSlot(r['gesture']) || !isDelayMs(r['delayMs'], MAX_MULTI_DELAY_MS)) return undefined;
      if (r['label'] !== undefined && !isText(r['label'])) return undefined;
      return { kind: 'setSteps', keyId: r['keyId'], gesture: r['gesture'], steps, delayMs: r['delayMs'], ...(r['label'] === undefined ? {} : { label: r['label'] as string }) };
    }
    case 'addSteps': {
      const steps = parseStepRequests(r['steps']);
      if (!steps || !isId(r['pageId']) || !isDelayMs(r['delayMs'], MAX_MULTI_DELAY_MS) || !isText(r['label'])) return undefined;
      if (r['slot'] !== undefined && !isSlot(r['slot'])) return undefined;
      if (steps.some((s) => 'keep' in s)) return undefined; // a new key has nothing to keep
      return { kind: 'addSteps', pageId: r['pageId'], steps, delayMs: r['delayMs'], label: r['label'], ...(r['slot'] === undefined ? {} : { slot: r['slot'] as number }) };
    }
    case 'clearGestureAction':
      return isId(r['keyId']) && isExtraGesture(r['gesture']) ? { kind: 'clearGestureAction', keyId: r['keyId'], gesture: r['gesture'] } : undefined;
    case 'setSnippet':
      if ((r['id'] !== undefined && !isId(r['id'])) || !isText(r['name']) || !isSnippetText(r['text'])) return undefined;
      return { kind: 'setSnippet', name: r['name'], text: r['text'], ...(r['id'] === undefined ? {} : { id: r['id'] as string }) };
    case 'removeSnippet':
      return isId(r['id']) ? { kind: 'removeSnippet', id: r['id'] } : undefined;
    case 'addClipboardPage': {
      const count = r['count'];
      if (count !== undefined && !(typeof count === 'number' && Number.isInteger(count) && count >= 1 && count <= MAX_CLIP_INDEX + 1)) return undefined;
      return count === undefined ? { kind: 'addClipboardPage' } : { kind: 'addClipboardPage', count };
    }
    default:
      return parseT3EditRequest(r);
  }
}

/** Snippet text: multi-line; control characters other than tab / newline are refused. */
function isSnippetText(value: unknown): value is string {
  // eslint-disable-next-line no-control-regex
  return typeof value === 'string' && value.length <= SNIPPET_LIMITS.maxText && !/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/.test(value);
}

function parseSetStrip(r: Raw): EditRequest | undefined {
  const out: Extract<ProfileEdit, { kind: 'setStrip' }> = { kind: 'setStrip' };
  for (const field of ['enabled', 'escape', 'functionKeys'] as const) {
    const value = r[field];
    if (value === undefined) continue;
    if (typeof value !== 'boolean') return undefined;
    out[field] = value;
  }
  const controls = r['controls'];
  if (controls !== undefined) {
    if (!Array.isArray(controls) || controls.length > STRIP_LIMITS.maxControls) return undefined;
    if (!controls.every((c): c is ControlId => typeof c === 'string' && (CONTROL_IDS as readonly string[]).includes(c))) return undefined;
    if (new Set(controls).size !== controls.length) return undefined;
    out.controls = controls;
  }
  return Object.keys(out).length > 1 ? out : undefined;
}

// ---------------------------------------------------------------------------------------------
// Reading and writing the file.

export interface ProfileSnapshot {
  text: string;
  /** sha256 of the file text: the editor's base version, checked again right before writing. */
  revision: string;
  profile: Raw;
  config: ProfileConfig;
}

export type SnapshotResult = { ok: true; snapshot: ProfileSnapshot } | { ok: false; message: string };

export function revisionOf(text: string): string {
  return createHash('sha256').update(text, 'utf8').digest('hex');
}

export function serializeProfile(profile: unknown): string {
  return `${JSON.stringify(profile, null, 2)}\n`;
}

export function snapshotFromText(text: string): SnapshotResult {
  let json: unknown;
  try {
    json = JSON.parse(text);
  } catch (error) {
    return { ok: false, message: `profile.json is not valid JSON: ${(error as Error).message}` };
  }
  const result = validateProfileConfig(json);
  if (!result.ok) return { ok: false, message: `profile.json has errors:\n${formatErrors(result.errors)}` };
  return { ok: true, snapshot: { text, revision: revisionOf(text), profile: json as Raw, config: result.config } };
}

export interface WriterFs {
  read(path: string): string;
  /** Atomic, private (0600) write: temp file in the same dir + rename. */
  writeAtomic(path: string, contents: string): void;
}

export const nodeWriterFs: WriterFs = {
  read: (path) => readFileSync(path, 'utf8'),
  writeAtomic: writePrivateFile,
};

export type WriteResult =
  | { ok: true; text: string; revision: string; backupPath?: string }
  | { ok: false; conflict: true; message: string; currentText: string }
  | { ok: false; conflict: false; message: string };

export const CONFLICT_MESSAGE = 'profile.json changed on disk — reloaded. Your last change was not applied; try it again.';

/**
 * Writes `profile` as 2-space JSON, but only if the file is still exactly the version the edit was
 * based on (`expectedRevision`); otherwise reports a conflict instead of clobbering an outside
 * edit. Hand-formatted files (anything that isn't our own canonical formatting) are copied to
 * `profile.json.bak` first, because rewriting loses their layout. (profile.json is strict JSON —
 * the loader rejects comments — so there are no comments to lose.)
 */
export function writeProfile(path: string, profile: unknown, expectedRevision: string, fs: WriterFs = nodeWriterFs): WriteResult {
  let current: string;
  try {
    current = fs.read(path);
  } catch (error) {
    return { ok: false, conflict: false, message: `Cannot read ${path}: ${(error as Error).message}` };
  }
  if (revisionOf(current) !== expectedRevision) return { ok: false, conflict: true, message: CONFLICT_MESSAGE, currentText: current };
  const text = serializeProfile(profile);
  let backupPath: string | undefined;
  try {
    if (!isCanonical(current)) {
      backupPath = `${path}.bak`;
      fs.writeAtomic(backupPath, current);
    }
    fs.writeAtomic(path, text);
  } catch (error) {
    return { ok: false, conflict: false, message: `Cannot write ${path}: ${(error as Error).message}` };
  }
  return { ok: true, text, revision: revisionOf(text), ...(backupPath ? { backupPath } : {}) };
}

function isCanonical(text: string): boolean {
  try {
    return serializeProfile(JSON.parse(text)) === text;
  } catch {
    return false;
  }
}
