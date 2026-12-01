// v1.4 press-time preparation (track T4): turns actions that need runtime data into plain
// actions before buildCommands.
//
// - `{ type: "snippet", snippet: id }` → `{ type: "text", text }` with the profile snippet's
//   placeholders expanded (snippets/expand.ts; date/time from ctx.now(), `{clipboard}` from
//   ctx.readClipboard() or else the clipboard history's reader). A missing snippet → { ok: false }.
// - `{ type: "pasteClip", index }` → the full text of ctx.clipboard.item(index), typed as a `text`
//   action (the emoji-safe typing path: the user's clipboard is left untouched and the text is
//   never spliced into script source). History off → { ok: false, CLIPBOARD_OFF }.
// - Recurses into `multi` steps and platform variants. Everything else passes through unchanged.

import { platformFromNode } from './types.ts';
import type { Action, Platform } from './types.ts';
import type { ProfileConfig } from '../config.ts';
import type { ClipboardHistory } from '../clipboard/history.ts';
import { expandSnippet, typableClipboardText } from '../snippets/expand.ts';

export type PrepareResult = { ok: true; action: Action } | { ok: false; message: string };

export interface PrepareContext {
  config: ProfileConfig;
  now: () => Date;
  clipboard?: ClipboardHistory;
  /** The clipboard's current text for `{clipboard}`; injected (never the real one in tests). */
  readClipboard?: () => Promise<string | undefined>;
  /** Which side of a platform variant runs; defaults to this computer's. */
  platform?: Platform;
}

export const CLIPBOARD_OFF = 'Clipboard history is off on the computer';

export function clipboardItemMissing(index: number): string {
  return `Nothing in clipboard slot ${index + 1} yet`;
}

export async function prepareAction(action: Action, ctx: PrepareContext): Promise<PrepareResult> {
  const clipboard = ctx.clipboard;
  const readClipboard = ctx.readClipboard ?? (clipboard?.readCurrent ? () => clipboard.readCurrent!() : undefined);
  // One `now` per press, so {date} and {time} in a multi agree with each other.
  const now = ctx.now();
  const platform = ctx.platform ?? platformFromNode(process.platform);
  const prepare = async (current: Action): Promise<PrepareResult> => {
    if (current.type === undefined) {
      // Only the side that runs on this computer is prepared (and can fail); buildCommands
      // answers "not available" for a missing side, exactly as before.
      if (platform === 'unsupported') return { ok: true, action: current };
      const inner = current[platform];
      if (!inner) return { ok: true, action: current };
      const prepared = await prepare(inner);
      return prepared.ok ? { ok: true, action: { [platform]: prepared.action } } : prepared;
    }
    if (current.type === 'multi') {
      const actions: Action[] = [];
      for (const step of current.actions) {
        const prepared = await prepare(step);
        if (!prepared.ok) return prepared;
        actions.push(prepared.action);
      }
      return { ok: true, action: { ...current, actions } };
    }
    if (current.type === 'snippet') {
      const expanded = await expandSnippet(ctx.config.snippets, current.snippet, { now, ...(readClipboard ? { readClipboard } : {}) });
      return expanded.ok ? { ok: true, action: { type: 'text', text: expanded.text } } : expanded;
    }
    if (current.type === 'pasteClip') {
      if (!clipboard?.enabled) return { ok: false, message: CLIPBOARD_OFF };
      const text = typableClipboardText(clipboard.item(current.index));
      if (text.length === 0) return { ok: false, message: clipboardItemMissing(current.index) };
      return { ok: true, action: { type: 'text', text } };
    }
    return { ok: true, action: current };
  };
  return prepare(action);
}
