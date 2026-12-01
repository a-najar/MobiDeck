// v1.4 (T4) snippet library edits for the window's editor. PURE transforms on the raw parsed
// profile.json (a copy, like profile-editor.ts); the result is re-validated by applyEdit.

import { SNIPPET_LIMITS, parseSnippetTemplate } from './config.ts';

type Raw = Record<string, unknown>;
export type SnippetDraft = { ok: true; profile: Raw } | { ok: false; message: string };

const ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
// Snippet text may hold newlines and tabs; other control characters are refused.
// eslint-disable-next-line no-control-regex
const CONTROL_EXCEPT_TAB_NL = /[\u0000-\u0008\u000b-\u001f\u007f]/;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function library(profile: Raw): Raw[] {
  const existing = profile['snippets'];
  if (Array.isArray(existing)) return existing as Raw[];
  const created: Raw[] = [];
  profile['snippets'] = created;
  return created;
}

function slug(name: string): string {
  const s = name
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 40);
  return s || 'snippet';
}

function uniqueSnippetId(base: string, taken: ReadonlySet<string>): string {
  if (!taken.has(base)) return base;
  for (let n = 2; ; n++) if (!taken.has(`${base}-${n}`)) return `${base}-${n}`;
}

/** Number of actions anywhere in the profile (keys, gestures, multi steps, strip) using snippet `id`. */
export function snippetUsage(profile: unknown, id: string): number {
  let count = 0;
  const walk = (value: unknown): void => {
    if (Array.isArray(value)) return value.forEach(walk);
    if (!isRecord(value)) return;
    if (value['type'] === 'snippet' && value['snippet'] === id) count++;
    for (const [field, child] of Object.entries(value)) if (field !== 'snippets') walk(child);
  };
  walk(profile);
  return count;
}

/** Adds a snippet (no `id`) or changes the one with `id`. */
export function setSnippet(profile: Raw, edit: { id?: string; name: string; text: string }): SnippetDraft & { snippetId?: string } {
  const name = edit.name.replace(/\s+/g, ' ').trim();
  if (name.length === 0 || name.length > SNIPPET_LIMITS.maxName) return { ok: false, message: `Snippet names must be 1–${SNIPPET_LIMITS.maxName} characters.` };
  const text = edit.text.replace(/\r\n?/g, '\n');
  if (text.trim().length === 0) return { ok: false, message: 'Enter the text of the snippet.' };
  if (text.length > SNIPPET_LIMITS.maxText) return { ok: false, message: `A snippet can be at most ${SNIPPET_LIMITS.maxText} characters.` };
  if (CONTROL_EXCEPT_TAB_NL.test(text)) return { ok: false, message: 'The text contains control characters.' };
  const parsed = parseSnippetTemplate(text);
  if (!parsed.ok) return { ok: false, message: `Check the placeholders: ${parsed.message}.` };
  const snippets = library(profile);
  if (edit.id !== undefined) {
    const existing = snippets.find((s) => isRecord(s) && s['id'] === edit.id);
    if (!existing) return { ok: false, message: 'That snippet no longer exists.' };
    existing['name'] = name;
    existing['text'] = text;
    return { ok: true, profile, snippetId: edit.id };
  }
  if (snippets.length >= SNIPPET_LIMITS.maxSnippets) return { ok: false, message: `A profile can have at most ${SNIPPET_LIMITS.maxSnippets} snippets.` };
  const id = uniqueSnippetId(slug(name), new Set(snippets.map((s) => String(isRecord(s) ? s['id'] : ''))));
  snippets.push({ id, name, text });
  return { ok: true, profile, snippetId: id };
}

/** Removes a snippet no key uses (a used one would leave keys pointing at nothing). */
export function removeSnippet(profile: Raw, id: string): SnippetDraft {
  if (!ID_RE.test(id)) return { ok: false, message: 'That snippet no longer exists.' };
  const snippets = library(profile);
  const index = snippets.findIndex((s) => isRecord(s) && s['id'] === id);
  if (index < 0) return { ok: false, message: 'That snippet no longer exists.' };
  const used = snippetUsage(profile, id);
  if (used > 0) return { ok: false, message: `This snippet is used by ${used === 1 ? 'a key' : `${used} keys`}. Change or remove ${used === 1 ? 'that key' : 'those keys'} first.` };
  snippets.splice(index, 1);
  if (snippets.length === 0) delete profile['snippets'];
  return { ok: true, profile };
}
