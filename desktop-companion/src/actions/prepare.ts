// v1.4 press-time preparation (track T4 seam): turns actions that need runtime data into plain
// actions before buildCommands. STUB: returns the action unchanged (snippet / pasteClip then answer
// "not implemented" from buildCommands).
//
// Contract for T4:
// - `{ type: "snippet", snippet: id }` → `{ type: "text", text }` with the profile snippet's
//   placeholders expanded (snippets/config.ts grammar; date/time from ctx.now(), `{clipboard}` from
//   ctx.readClipboard()). A missing snippet → { ok: false, message }.
// - `{ type: "pasteClip", index }` → the text of ctx.clipboard.item(index) typed (or pasted) as a
//   `text` action; history off → { ok: false, message: "Clipboard history is off on the computer" }.
// - Recurse into `multi` steps and platform variants. Everything else passes through unchanged.

import type { Action } from './types.ts';
import type { ProfileConfig } from '../config.ts';
import type { ClipboardHistory } from '../clipboard/history.ts';

export type PrepareResult = { ok: true; action: Action } | { ok: false; message: string };

export interface PrepareContext {
  config: ProfileConfig;
  now: () => Date;
  clipboard?: ClipboardHistory;
  /** The clipboard's current text for `{clipboard}`; injected (never the real one in tests). */
  readClipboard?: () => Promise<string | undefined>;
}

export async function prepareAction(action: Action, _ctx: PrepareContext): Promise<PrepareResult> {
  return { ok: true, action };
}
