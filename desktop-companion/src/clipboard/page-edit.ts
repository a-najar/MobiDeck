// v1.4 (T4) "Add clipboard page": a page of "paste recent clipboard item n" keys, so the phone
// shows the clipboard history as keys (their previews arrive as keyState while history is on).
// PURE transform on the raw parsed profile.json (a copy); applyEdit re-validates the result.

import { LIMITS } from '../config.ts';
import { MAX_CLIP_INDEX } from '../actions/validate.ts';

type Raw = Record<string, unknown>;
export type ClipboardPageDraft = { ok: true; profile: Raw; pageId: string } | { ok: false; message: string };

export const CLIPBOARD_PAGE_NAME = 'Clipboard';
export const DEFAULT_CLIPBOARD_KEYS = 8;

function pagesOf(profile: Raw): Raw[] {
  return profile['pages'] as Raw[];
}

function unique(base: string, taken: Set<string>): string {
  let id = base;
  for (let n = 2; taken.has(id); n++) id = `${base}-${n}`;
  taken.add(id);
  return id;
}

/** `count` keys (default: as many as fit, at most DEFAULT_CLIPBOARD_KEYS) for items 1..count. */
export function addClipboardPage(profile: Raw, count?: number): ClipboardPageDraft {
  const pages = pagesOf(profile);
  if (pages.length >= LIMITS.maxPages) return { ok: false, message: `A profile can have at most ${LIMITS.maxPages} pages.` };
  const slots = (profile['columns'] as number) * (profile['rows'] as number);
  const wanted = count ?? DEFAULT_CLIPBOARD_KEYS;
  if (!Number.isInteger(wanted) || wanted < 1 || wanted > MAX_CLIP_INDEX + 1) return { ok: false, message: `Choose 1–${MAX_CLIP_INDEX + 1} clipboard keys.` };
  const n = Math.min(wanted, slots);
  const names = new Set(pages.map((p) => String(p['name'])));
  let name = CLIPBOARD_PAGE_NAME;
  for (let i = 2; names.has(name); i++) name = `${CLIPBOARD_PAGE_NAME} ${i}`;
  const pageIds = new Set(pages.map((p) => String(p['id'])));
  const keyIds = new Set(pages.flatMap((p) => (p['keys'] as Raw[]).map((k) => String(k['id']))));
  const pageId = unique('clipboard', pageIds);
  const keys: Raw[] = [];
  for (let i = 0; i < n; i++) {
    keys.push({ id: unique(`clip-${i + 1}`, keyIds), slot: i, label: `Clip ${i + 1}`, icon: 'clipboard', action: { type: 'pasteClip', index: i } });
  }
  pages.push({ id: pageId, name, keys });
  return { ok: true, profile, pageId };
}
