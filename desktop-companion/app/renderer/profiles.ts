// v1.4 decks (profiles): the header's deck switcher and Settings › Decks (switch, new, rename,
// duplicate, delete, export, import). All file access happens in main; this only shows state and asks. Text goes in via
// textContent (deck names and imported commands come from files other people may have made).

import type { ImportPreviewView, MobiDeckApi, ProfileOutcome, ProfileView, ProfilesView } from '../model.ts';

let api: MobiDeckApi;
/** Outcomes of the header switcher (Settings › Decks' message line is not visible from there). */
let notify: (message: string, tone?: 'info' | 'error') => void = () => {};
let view: ProfilesView | undefined;
let busy = false;
const armedDelete = new Map<string, number>();

function byId<T extends HTMLElement = HTMLElement>(id: string): T {
  const node = document.getElementById(id);
  if (!node) throw new Error(`#${id} missing`);
  return node as T;
}

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function button(text: string, className: string, onClick: () => void, title?: string): HTMLButtonElement {
  const b = el('button', className, text);
  b.type = 'button';
  if (title) b.title = title;
  b.addEventListener('click', onClick);
  return b;
}

function setMessage(text: string, tone: 'info' | 'error' = 'info'): void {
  const message = byId('deck-message');
  message.textContent = text;
  message.className = tone === 'error' ? 'small form-error' : 'muted small';
  message.hidden = text.length === 0;
}

async function run(task: () => Promise<ProfileOutcome | undefined>, success?: string, say: (text: string, tone?: 'info' | 'error') => void = setMessage): Promise<void> {
  if (busy) return;
  busy = true;
  try {
    const outcome = await task();
    if (outcome && !outcome.ok) say(outcome.message, 'error');
    else if (outcome && success) say(success);
  } finally {
    busy = false;
    await refresh();
  }
}

// ---- name prompt -----------------------------------------------------------------------------

let promptDone: ((value: string | undefined) => void) | undefined;

function askName(title: string, value: string): Promise<string | undefined> {
  byId('deck-prompt-title').textContent = title;
  const input = byId<HTMLInputElement>('deck-prompt-input');
  input.value = value;
  byId('deck-prompt').hidden = false;
  input.focus();
  input.select();
  return new Promise((resolve) => {
    promptDone = (v) => {
      byId('deck-prompt').hidden = true;
      promptDone = undefined;
      resolve(v?.trim() || undefined);
    };
  });
}

// ---- list ------------------------------------------------------------------------------------

function deckRow(profile: ProfileView): HTMLLIElement {
  const li = el('li', profile.active ? 'deck-row active' : 'deck-row');
  const head = el('div', 'deck-head');
  const name = el('div', 'grow');
  const title = el('div', 'name', profile.name);
  title.title = profile.name;
  name.append(title);
  if (!profile.valid) name.append(el('div', 'small form-error', 'Has errors — fix the file to use it'));
  else if (profile.isDefault) name.append(el('div', 'muted small', 'profile.json'));
  head.append(name);
  if (profile.active) head.append(el('span', 'pill ok', 'On phones'));
  else if (profile.valid) head.append(button('Use', 'btn', () => void run(() => api.selectProfile(profile.id), `“${profile.name}” is now on your phones.`)));
  li.append(head);

  const actions = el('div', 'deck-actions');
  actions.append(
    button('Rename', 'btn ghost', () => void rename(profile)),
    button('Duplicate', 'btn ghost', () => void duplicate(profile)),
  );
  if (profile.valid) actions.append(button('Export…', 'btn ghost', () => void exportDeck(profile)));
  if (!profile.isDefault) {
    const armed = armedDelete.has(profile.id);
    actions.append(
      button(armed ? 'Confirm delete' : 'Delete', armed ? 'btn ghost danger strong' : 'btn ghost danger', () => {
        if (armedDelete.has(profile.id)) {
          clearTimeout(armedDelete.get(profile.id));
          armedDelete.delete(profile.id);
          void run(() => api.deleteProfile(profile.id), `Deleted “${profile.name}”.`);
          return;
        }
        armedDelete.set(
          profile.id,
          window.setTimeout(() => {
            armedDelete.delete(profile.id);
            render();
          }, 3000),
        );
        render();
      }),
    );
  }
  li.append(actions);
  return li;
}

/** The header's "Deck [Main ▾]": one option per deck; decks with errors can't be picked. */
function renderSwitcher(): void {
  byId('deck-switcher-wrap').hidden = view === undefined;
  if (!view) return;
  const select = byId<HTMLSelectElement>('deck-switcher');
  select.replaceChildren(
    ...view.profiles.map((profile) => {
      const option = el('option', undefined, profile.valid ? profile.name : `${profile.name} (has errors)`);
      option.value = profile.id;
      option.disabled = !profile.valid;
      option.selected = profile.active;
      return option;
    }),
  );
  select.value = view.active;
  select.title = view.profiles.find((p) => p.active)?.name ?? '';
  select.disabled = busy;
}

function render(): void {
  const section = byId('decks');
  section.hidden = view === undefined;
  renderSwitcher();
  if (!view) return;
  byId('deck-list').replaceChildren(...view.profiles.map(deckRow));
  byId<HTMLButtonElement>('deck-new').disabled = view.profiles.length >= view.max;
}

async function refresh(): Promise<void> {
  view = await api.getProfiles();
  render();
}

async function create(): Promise<void> {
  const name = await askName('New deck', '');
  if (name) await run(() => api.createProfile(name), `Created “${name}”. Press Use to show it on your phones.`);
}

async function rename(profile: ProfileView): Promise<void> {
  const name = await askName('Rename deck', profile.name);
  if (name && name !== profile.name) await run(() => api.renameProfile(profile.id, name));
}

async function duplicate(profile: ProfileView): Promise<void> {
  const name = await askName('Duplicate deck', `${profile.name} copy`.slice(0, 64));
  if (name) await run(() => api.duplicateProfile(profile.id, name), `Created “${name}”.`);
}

async function exportDeck(profile: ProfileView): Promise<void> {
  const result = await api.exportProfile(profile.id);
  if (result.ok) {
    const note = result.warnings.length > 0 ? ` ${result.warnings.length} image(s) could not be included.` : '';
    setMessage(`Exported “${profile.name}”. The file contains your keys’ actions — share it only with people you trust.${note}`);
  } else if (!('cancelled' in result)) setMessage(result.message, 'error');
}

// ---- import ----------------------------------------------------------------------------------

let importing: ImportPreviewView | undefined;

async function pickImport(): Promise<void> {
  const result = await api.pickDeckImport();
  if (!result) return;
  if (!result.ok) {
    setMessage(result.message, 'error');
    return;
  }
  importing = result.preview;
  const preview = result.preview;
  byId('deck-import-name').textContent = preview.name;
  byId('deck-import-summary').textContent = `${preview.pages} page(s), ${preview.keys} key(s), ${preview.images} image(s).`;
  const risky = preview.risky.length > 0;
  byId('deck-import-risky').hidden = !risky;
  const list = byId('deck-import-risky-list');
  list.replaceChildren(
    ...preview.risky.map((action) => {
      const li = el('li');
      li.append(el('span', 'pill bad', action.kind === 'shell' ? 'Runs a command' : 'Opens an app'), el('code', 'risky-detail', action.detail), el('div', 'muted small', action.path));
      return li;
    }),
  );
  const confirm = byId<HTMLInputElement>('deck-import-confirm');
  confirm.checked = false;
  byId<HTMLButtonElement>('deck-import-save').disabled = risky;
  byId('deck-import-error').hidden = true;
  byId('deck-import-dialog').hidden = false;
}

function closeImport(): void {
  importing = undefined;
  byId('deck-import-dialog').hidden = true;
}

async function commitImport(): Promise<void> {
  if (!importing) return;
  const acceptRisky = importing.risky.length > 0 && byId<HTMLInputElement>('deck-import-confirm').checked;
  const outcome = await api.commitDeckImport(importing.token, acceptRisky);
  if (!outcome.ok) {
    const error = byId('deck-import-error');
    error.textContent = outcome.message;
    error.hidden = false;
    return;
  }
  const name = importing.name;
  closeImport();
  setMessage(`Imported “${name}”. Press Use to show it on your phones.`);
  await refresh();
}

export function initProfiles(mobideck: MobiDeckApi, toast: (message: string, tone?: 'info' | 'error') => void): void {
  api = mobideck;
  notify = toast;
  byId<HTMLSelectElement>('deck-switcher').addEventListener('change', (event) => {
    const id = (event.target as HTMLSelectElement).value;
    const profile = view?.profiles.find((p) => p.id === id);
    if (!profile || profile.active) return;
    void run(() => api.selectProfile(id), `“${profile.name}” is now on your phones.`, notify);
  });
  byId('deck-new').addEventListener('click', () => void create());
  byId('deck-import').addEventListener('click', () => void pickImport());
  byId('deck-prompt-form').addEventListener('submit', (event) => {
    event.preventDefault();
    promptDone?.(byId<HTMLInputElement>('deck-prompt-input').value);
  });
  byId('deck-prompt-cancel').addEventListener('click', () => promptDone?.(undefined));
  byId('deck-import-cancel').addEventListener('click', closeImport);
  byId('deck-import-save').addEventListener('click', () => void commitImport());
  byId<HTMLInputElement>('deck-import-confirm').addEventListener('change', (event) => {
    byId<HTMLButtonElement>('deck-import-save').disabled = !(event.target as HTMLInputElement).checked;
  });
  document.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape') return;
    if (!byId('deck-prompt').hidden) promptDone?.(undefined);
    else if (!byId('deck-import-dialog').hidden) closeImport();
  });
  api.onProfilesChanged(() => void refresh());
  api.onState(() => void refresh());
  void refresh();
}
