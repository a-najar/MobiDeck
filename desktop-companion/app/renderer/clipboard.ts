// v1.4 (T4) window UI: the clipboard history switch, the snippet library editor and the fields of
// the "Snippet…" / "Paste recent clipboard item…" actions. Sandboxed like renderer.ts: everything
// goes in through textContent, and the main process re-checks every request.

import type { ActionForm, ActionParams, ApplyResponse, ClipboardSettingsView, DeckView, EditRequest, MobiDeckApi } from '../model.ts';

export interface ClipboardPanelDeps {
  api: MobiDeckApi;
  getDeck(): DeckView | undefined;
  edit(request: EditRequest, quiet?: boolean): Promise<ApplyResponse | undefined>;
  toast(message: string, tone?: 'info' | 'error'): void;
}

const PLACEHOLDER_HELP: ReadonlyArray<{ token: string; help: string }> = [
  { token: '{date}', help: 'Today, like 2026-03-07' },
  { token: '{time}', help: 'Now, like 09:05' },
  { token: '{datetime}', help: 'Both' },
  { token: '{clipboard}', help: 'What is on the clipboard' },
];

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function byId<T extends HTMLElement = HTMLElement>(id: string): T {
  const node = document.getElementById(id);
  if (!node) throw new Error(`#${id} missing`);
  return node as T;
}

function field(labelText: string, control: HTMLElement, help?: string): HTMLElement {
  const wrap = el('div', 'field');
  const label = el('label', 'field-label', labelText);
  label.htmlFor = control.id;
  wrap.append(label, control);
  if (help) wrap.append(el('p', 'muted small', help));
  return wrap;
}

let deps: ClipboardPanelDeps | undefined;
let settings: ClipboardSettingsView | undefined;
let editingId: string | undefined;
let deleteArmed: number | undefined;

// ---- clipboard history switch ----------------------------------------------------------------

function renderClipboardSettings(): void {
  const enabled = byId<HTMLInputElement>('clip-enabled');
  const max = byId<HTMLSelectElement>('clip-max');
  const view = settings;
  enabled.disabled = !view?.available;
  max.disabled = !view?.available || !view.enabled;
  enabled.checked = view?.enabled ?? false;
  if (view && max.options.length === 0) {
    for (let n = view.minItems; n <= view.maxItemsLimit; n++) max.append(Object.assign(el('option', undefined, String(n)), { value: String(n) }));
  }
  if (view) max.value = String(view.maxItems);
  const state = byId('clip-state');
  state.textContent = !view?.available ? 'MobiDeck is not running.' : view.enabled ? `On · last ${view.maxItems} copies, in memory only` : 'Off';
  state.title = state.textContent;
  state.className = view?.enabled ? 'pill ok' : 'pill';
}

async function saveClipboardSettings(next: { enabled: boolean; maxItems: number }): Promise<void> {
  if (!deps) return;
  settings = await deps.api.setClipboardSettings(next);
  renderClipboardSettings();
  if (settings.enabled !== next.enabled) deps.toast('Could not change clipboard history (is MobiDeck running?).', 'error');
}

/** Refreshes the switch (call when the companion (re)starts). */
export async function refreshClipboardSettings(): Promise<void> {
  if (!deps) return;
  settings = await deps.api.getClipboardSettings();
  renderClipboardSettings();
}

// ---- snippet library ---------------------------------------------------------------------------

/** Draws the snippet list from the current deck (call after every deck load / edit). */
export function renderSnippetLibrary(deck: DeckView | undefined): void {
  const list = byId('snippet-list');
  byId<HTMLButtonElement>('snippet-add').disabled = !deck || deck.snippets.items.length >= deck.snippets.maxSnippets;
  if (!deck) {
    list.replaceChildren(el('li', 'empty', 'profile.json could not be read.'));
    return;
  }
  const items = deck.snippets.items;
  if (items.length === 0) {
    list.replaceChildren(el('li', 'empty', 'No snippets yet.'));
    return;
  }
  list.replaceChildren(
    ...items.map((snippet) => {
      const li = el('li', 'snippet-row');
      const text = el('div', 'grow');
      const preview = snippet.text.replace(/\s+/g, ' ').trim();
      const name = el('div', 'name', snippet.name);
      name.title = snippet.name;
      const shown = el('div', 'muted small snippet-text', preview.length > 60 ? `${preview.slice(0, 59)}…` : preview);
      shown.title = preview;
      text.append(name, shown);
      const change = el('button', 'btn', 'Edit');
      change.type = 'button';
      change.addEventListener('click', () => openSnippetDialog(snippet));
      li.append(text, change);
      return li;
    }),
  );
}

function setSnippetError(message: string | undefined): void {
  const node = byId('snippet-error');
  node.textContent = message ?? '';
  node.hidden = !message;
}

function disarmDelete(): void {
  clearTimeout(deleteArmed);
  deleteArmed = undefined;
  const button = byId('snippet-delete');
  button.textContent = 'Delete';
  button.className = 'btn';
}

function openSnippetDialog(snippet?: { id: string; name: string; text: string }): void {
  const deck = deps?.getDeck();
  if (!deck) return;
  editingId = snippet?.id;
  byId('snippet-title').textContent = snippet ? 'Edit snippet' : 'New snippet';
  const name = byId<HTMLInputElement>('snippet-name');
  const text = byId<HTMLTextAreaElement>('snippet-text');
  name.maxLength = deck.snippets.maxName;
  text.maxLength = deck.snippets.maxText;
  name.value = snippet?.name ?? '';
  text.value = snippet?.text ?? '';
  byId('snippet-delete').hidden = !snippet;
  disarmDelete();
  setSnippetError(undefined);
  byId('snippet-dialog').hidden = false;
  name.focus();
}

function closeSnippetDialog(): void {
  byId('snippet-dialog').hidden = true;
  editingId = undefined;
  disarmDelete();
}

function insertAtCursor(area: HTMLTextAreaElement, token: string): void {
  const start = area.selectionStart ?? area.value.length;
  const end = area.selectionEnd ?? start;
  if (area.value.length - (end - start) + token.length > area.maxLength) return;
  area.setRangeText(token, start, end, 'end');
  area.focus();
}

async function submitSnippet(): Promise<void> {
  if (!deps) return;
  const name = byId<HTMLInputElement>('snippet-name').value;
  const text = byId<HTMLTextAreaElement>('snippet-text').value;
  if (!name.trim()) return setSnippetError('Give the snippet a name.');
  if (!text.trim()) return setSnippetError('Enter the text of the snippet.');
  const request: EditRequest = editingId === undefined ? { kind: 'setSnippet', name, text } : { kind: 'setSnippet', id: editingId, name, text };
  const result = await deps.edit(request, true);
  if (!result) return;
  if (!result.ok) {
    if (result.conflict) closeSnippetDialog();
    else setSnippetError(result.message);
    return;
  }
  closeSnippetDialog();
}

async function deleteSnippet(): Promise<void> {
  if (!deps || editingId === undefined) return;
  const button = byId('snippet-delete');
  if (deleteArmed === undefined) {
    button.textContent = 'Confirm delete';
    button.className = 'btn danger';
    deleteArmed = window.setTimeout(disarmDelete, 3000);
    return;
  }
  disarmDelete();
  const result = await deps.edit({ kind: 'removeSnippet', id: editingId }, true);
  if (!result) return;
  if (!result.ok) {
    if (result.conflict) closeSnippetDialog();
    else setSnippetError(result.message);
    return;
  }
  closeSnippetDialog();
}

// ---- action picker fields ------------------------------------------------------------------------

export interface ExtraActionFields {
  fields: HTMLElement[];
  read(): ActionParams;
  suggest(): string;
  focus?: HTMLElement;
  /** A friendlier message than main's when the form is incomplete. */
  missing(): string | undefined;
}

/** Fields of the "Snippet…" (`snippet`) and "Paste recent clipboard item…" (`clip`) forms. */
export function clipboardActionFields(form: ActionForm, deck: DeckView | undefined, onChange: () => void): ExtraActionFields | undefined {
  if (form === 'snippet') {
    const items = deck?.snippets.items ?? [];
    const select = el('select', 'search');
    select.id = 'action-snippet';
    for (const snippet of items) select.append(Object.assign(el('option', undefined, snippet.name), { value: snippet.id }));
    select.addEventListener('change', onChange);
    const fields: HTMLElement[] = [];
    if (items.length === 0) {
      fields.push(el('p', 'warn-line small', 'You have no snippets yet. Add one in Settings › Snippets first.'));
    } else {
      fields.push(field('Snippet', select, 'Typed into the app in front when the key is pressed, with {date}, {time} and {clipboard} filled in.'));
    }
    return {
      fields,
      read: () => (select.value ? { snippet: select.value } : {}),
      suggest: () => items.find((s) => s.id === select.value)?.name ?? 'Snippet',
      ...(items.length > 0 ? { focus: select } : {}),
      missing: () => (select.value ? undefined : 'Add a snippet first (Settings › Snippets).'),
    };
  }
  if (form === 'clip') {
    const select = el('select', 'search');
    select.id = 'action-clip';
    for (let n = 1; n <= 20; n++) select.append(Object.assign(el('option', undefined, n === 1 ? '1 (newest)' : String(n)), { value: String(n) }));
    select.addEventListener('change', onChange);
    const fields: HTMLElement[] = [field('Clipboard item', select, 'The key shows a short preview of that copy and types it when pressed.')];
    if (!settings?.enabled) fields.push(el('p', 'warn-line small', 'Clipboard history is off. Turn it on in Settings › Clipboard history, or the key does nothing.'));
    return {
      fields,
      read: () => ({ clip: select.value }),
      suggest: () => `Clip ${select.value}`,
      focus: select,
      missing: () => undefined,
    };
  }
  return undefined;
}

// ---- wiring ------------------------------------------------------------------------------------

export function initClipboardPanel(d: ClipboardPanelDeps): void {
  deps = d;
  byId<HTMLInputElement>('clip-enabled').addEventListener('change', (event) => {
    const enabled = (event.target as HTMLInputElement).checked;
    void saveClipboardSettings({ enabled, maxItems: settings?.maxItems ?? 8 });
  });
  byId<HTMLSelectElement>('clip-max').addEventListener('change', (event) => {
    void saveClipboardSettings({ enabled: settings?.enabled ?? false, maxItems: Number((event.target as HTMLSelectElement).value) });
  });
  byId('clip-add-page').addEventListener('click', () => {
    void d.edit({ kind: 'addClipboardPage' }).then((result) => {
      if (result?.ok) d.toast('Added a Clipboard page. Its keys show your recent copies while clipboard history is on.');
    });
  });

  const chips = byId('snippet-chips');
  for (const { token, help } of PLACEHOLDER_HELP) {
    const chip = el('button', 'btn snippet-chip', token);
    chip.type = 'button';
    chip.title = help;
    chip.addEventListener('click', () => insertAtCursor(byId<HTMLTextAreaElement>('snippet-text'), token));
    chips.append(chip);
  }
  byId('snippet-add').addEventListener('click', () => openSnippetDialog());
  byId('snippet-cancel').addEventListener('click', closeSnippetDialog);
  byId('snippet-delete').addEventListener('click', () => void deleteSnippet());
  byId('snippet-form').addEventListener('submit', (event) => {
    event.preventDefault();
    void submitSnippet();
  });
  byId('snippet-dialog').addEventListener('keydown', (event) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      closeSnippetDialog();
    }
  });
  d.api.onState(() => void refreshClipboardSettings());
  void refreshClipboardSettings();
}
