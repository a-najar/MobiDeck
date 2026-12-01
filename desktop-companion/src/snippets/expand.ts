// v1.4 snippet expansion at press time (track T4). PURE apart from the injected clipboard read.
//
// - `{date}` → 2026-03-07, `{time}` → 09:05 (24 h), `{datetime}` → 2026-03-07 09:05, all in the
//   computer's local time of the injected `now` (never Date.now() here).
// - `{clipboard}` → the clipboard's current text, read at most once per expansion through the
//   injected reader; no text (or no reader) → empty. Control characters other than newline and
//   tab are dropped so a pasted terminal escape can't become a keystroke.
// - The result is plain text for the `text` action, so it is typed through the emoji-safe typing
//   path (MAC_TYPE_TEXT_JXA via MD_TEXT) and is never part of any script source.

import { parseSnippetTemplate } from './config.ts';
import type { SnippetConfig } from './config.ts';
import { MAX_TEXT_LENGTH } from '../actions/validate.ts';

export interface ExpandContext {
  now: Date;
  /** The clipboard's current text for `{clipboard}`. Tests inject a fake; never the real one. */
  readClipboard?: () => Promise<string | undefined>;
}

export type ExpandResult = { ok: true; text: string } | { ok: false; message: string };

// eslint-disable-next-line no-control-regex
const UNTYPABLE = /[\u0000-\u0008\u000b-\u001f\u007f]/g;

const pad = (n: number): string => String(n).padStart(2, '0');

export function formatDate(now: Date): string {
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

export function formatTime(now: Date): string {
  return `${pad(now.getHours())}:${pad(now.getMinutes())}`;
}

/** Clipboard text as it may be typed: CRLF → LF, other control characters dropped, capped. */
export function typableClipboardText(text: string | undefined): string {
  if (!text) return '';
  return text.replace(/\r\n?/g, '\n').replace(UNTYPABLE, '').slice(0, MAX_TEXT_LENGTH);
}

export async function expandSnippetText(template: string, ctx: ExpandContext): Promise<ExpandResult> {
  const parsed = parseSnippetTemplate(template);
  if (!parsed.ok) return { ok: false, message: `This snippet can't be typed: ${parsed.message}` };
  let clipboard: string | undefined;
  const readClipboard = async (): Promise<string> => {
    if (clipboard === undefined) {
      try {
        clipboard = typableClipboardText(ctx.readClipboard ? await ctx.readClipboard() : undefined);
      } catch {
        clipboard = '';
      }
    }
    return clipboard;
  };
  let out = '';
  for (const part of parsed.parts) {
    if (part.kind === 'text') {
      out += part.text;
      continue;
    }
    switch (part.name) {
      case 'date':
        out += formatDate(ctx.now);
        break;
      case 'time':
        out += formatTime(ctx.now);
        break;
      case 'datetime':
        out += `${formatDate(ctx.now)} ${formatTime(ctx.now)}`;
        break;
      case 'clipboard':
        out += await readClipboard();
        break;
    }
  }
  if (out.length === 0) return { ok: false, message: 'This snippet is empty right now (is the clipboard empty?)' };
  if (out.length > MAX_TEXT_LENGTH) return { ok: false, message: `This snippet is longer than ${MAX_TEXT_LENGTH} characters once expanded` };
  return { ok: true, text: out };
}

export async function expandSnippet(snippets: readonly SnippetConfig[] | undefined, id: string, ctx: ExpandContext): Promise<ExpandResult> {
  const snippet = snippets?.find((s) => s.id === id);
  if (!snippet) return { ok: false, message: 'This snippet no longer exists on the computer' };
  return expandSnippetText(snippet.text, ctx);
}
