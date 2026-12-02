// v1.4 deck editor (track T3): folders and "show this page when <app> is in front".
//
// Self-contained: renderer.ts hands over a small context (the current deck, the edit function, the
// prompt) and calls the hooks below from a few lines. All text goes in via textContent.

import type { AppEntry, ApplyResponse, DeckKeyView, DeckPageView, DeckView, EditRequest } from '../model.ts';

export interface FoldersContext {
  deck(): DeckView | undefined;
  page(): DeckPageView | undefined;
  edit(request: EditRequest): Promise<ApplyResponse | undefined>;
  ask(title: string, value: string, max: number, hint: string): Promise<string | undefined>;
  toast(message: string, tone?: 'info' | 'error'): void;
  /** Switches the editor to page `pageId` and re-renders. */
  showPage(pageId: string): void;
  listApps(): Promise<AppEntry[]>;
  icon(name: string): SVGSVGElement | undefined;
}

let ctx: FoldersContext | undefined;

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

/** The folder key that opens `pageId` (the first one, if several do). */
export function folderKeyFor(deck: DeckView, pageId: string): { page: DeckPageView; key: DeckKeyView } | undefined {
  for (const page of deck.pages) {
    const key = page.keys.find((k) => k.folder === pageId);
    if (key) return { page, key };
  }
  return undefined;
}

/** "Main › Tools › Git": where a folder page lives (stops at 8 levels or a cycle). */
export function folderPath(deck: DeckView, pageId: string): string[] {
  const names: string[] = [];
  const seen = new Set<string>();
  let id: string | undefined = pageId;
  while (id !== undefined && !seen.has(id) && names.length < 9) {
    seen.add(id);
    const page = deck.pages.find((p) => p.id === id);
    if (!page) break;
    names.unshift(page.name);
    id = page.hidden ? folderKeyFor(deck, page.id)?.page.id : undefined;
  }
  return names;
}

/** Marks folder pages in the page tabs. */
export function decorateTab(tab: HTMLElement, page: DeckPageView): void {
  if (!page.hidden) return;
  tab.classList.add('folder');
  const icon = ctx?.icon('folder');
  if (icon) tab.prepend(icon);
  const deck = ctx?.deck();
  tab.title = deck ? `Folder: ${folderPath(deck, page.id).join(' › ')}` : 'Folder';
}

/** Extra popover buttons for folder keys ("Open folder"). */
export function folderPopoverActions(key: DeckKeyView, action: (label: string, onClick: () => void) => HTMLButtonElement): HTMLButtonElement[] {
  if (!key.folder || !ctx) return [];
  const folder = key.folder;
  return [action('Open folder', () => ctx?.showPage(folder))];
}

/** What a key's popover subtitle says for navigation keys, or undefined for normal keys. */
export function navigationKind(key: DeckKeyView): string | undefined {
  if (key.folder) return 'Opens a folder on the phone';
  if (key.back) return 'Leaves the folder on the phone';
  return undefined;
}

/** A key dropped on a folder key goes into that folder. True when handled. */
export function dropOnFolder(target: DeckKeyView | undefined, keyId: string): boolean {
  if (!ctx || !target?.folder || target.id === keyId) return false;
  const deck = ctx.deck();
  const folder = deck?.pages.find((p) => p.id === target.folder);
  void ctx.edit({ kind: 'moveKey', keyId, toPageId: target.folder }).then((r) => {
    if (r?.ok) ctx?.toast(`Moved into “${folder?.name ?? target.label}”.`);
  });
  return true;
}

// ---- toolbar + follow row --------------------------------------------------------------------

let apps: AppEntry[] | undefined;

async function addFolder(): Promise<void> {
  if (!ctx) return;
  const deck = ctx.deck();
  const page = ctx.page();
  if (!deck || !page) return;
  const name = await ctx.ask('New folder', 'Folder', deck.limits.maxPageName, `1–${deck.limits.maxPageName} characters. The folder key goes on “${page.name}”; drag keys onto it to move them in.`);
  if (name === undefined || !name.trim()) return;
  const result = await ctx.edit({ kind: 'addFolder', pageId: page.id, name });
  if (result?.ok) ctx.toast(`Folder created. Add keys here; the phone shows a Back key in the first slot.`);
}

async function deleteFolder(): Promise<void> {
  if (!ctx) return;
  const deck = ctx.deck();
  const page = ctx.page();
  if (!deck || !page?.hidden) return;
  const owner = folderKeyFor(deck, page.id);
  if (!owner) return ctx.toast('No folder key opens this page; remove it in profile.json.', 'error');
  await ctx.edit({ kind: 'removeFolder', keyId: owner.key.id });
}

async function addFollowApp(): Promise<void> {
  if (!ctx) return;
  const input = byId<HTMLInputElement>('follow-app-input');
  const page = ctx.page();
  const text = input.value.trim();
  if (!page || !text) return;
  // An installed app's name, or a bundle id / exe name typed by hand.
  const known = apps?.find((a) => a.name.toLowerCase() === text.toLowerCase());
  const result = await ctx.edit({ kind: 'setFollowApp', pageId: page.id, match: known?.name ?? text });
  if (result?.ok) {
    input.value = '';
    ctx.toast(`“${known?.name ?? text}” now brings up “${page.name}” on your phone.`);
  }
}

async function fillAppList(): Promise<void> {
  if (!ctx || apps) return;
  apps = await ctx.listApps();
  const list = byId('follow-app-list');
  list.replaceChildren(
    ...apps.map((a) => {
      const option = el('option');
      option.value = a.name;
      return option;
    }),
  );
}

function followChip(match: string): HTMLElement {
  const chip = el('span', 'follow-chip');
  const name = el('span', '', match);
  name.title = match;
  chip.append(name);
  const remove = el('button', 'follow-chip-remove', '✕');
  remove.type = 'button';
  remove.setAttribute('aria-label', `Stop showing this page for ${match}`);
  remove.addEventListener('click', () => void ctx?.edit({ kind: 'removeFollowApp', match }));
  chip.append(remove);
  return chip;
}

/** Re-renders the folder buttons and the follow-app row for the current page. */
export function renderFolderAndFollow(): void {
  if (!ctx) return;
  const deck = ctx.deck();
  const page = ctx.page();
  const section = byId('follow-row');
  const addFolderButton = byId<HTMLButtonElement>('add-folder');
  addFolderButton.disabled = !deck || !page || deck.pages.length >= deck.limits.maxPages;
  const deletePage = byId<HTMLButtonElement>('delete-page');
  const deleteFolderButton = byId<HTMLButtonElement>('delete-folder');
  const breadcrumb = byId('folder-path');
  if (!deck || !page) {
    section.hidden = true;
    deleteFolderButton.hidden = true;
    breadcrumb.hidden = true;
    return;
  }
  deletePage.hidden = Boolean(page.hidden);
  deleteFolderButton.hidden = !page.hidden;
  breadcrumb.hidden = !page.hidden;
  if (page.hidden) {
    breadcrumb.textContent = `Folder · ${folderPath(deck, page.id).join(' › ')} · the phone adds a way back`;
    breadcrumb.title = breadcrumb.textContent;
    const owner = folderKeyFor(deck, page.id);
    deleteFolderButton.disabled = !owner || page.keys.some((k) => !k.back);
    deleteFolderButton.title = deleteFolderButton.disabled ? 'Move or remove the keys in this folder first' : '';
  }

  section.hidden = false;
  byId<HTMLInputElement>('follow-enabled').checked = deck.follow.enabled;
  const chips = byId('follow-chips');
  const mine = page.followApps ?? [];
  chips.replaceChildren(...(mine.length > 0 ? mine.map(followChip) : [el('span', 'muted small', 'no app yet')]));
  byId('follow-page-name').textContent = page.name;
  const select = byId<HTMLSelectElement>('follow-default');
  const stay = el('option', '', 'stay on the current page');
  stay.value = '';
  select.replaceChildren(
    stay,
    ...deck.pages.map((p) => {
      const option = el('option', '', p.hidden ? `${p.name} (folder)` : p.name);
      option.value = p.id;
      return option;
    }),
  );
  select.value = deck.follow.defaultPage ?? '';
  for (const id of ['follow-app-input', 'follow-app-add', 'follow-default']) (byId(id) as HTMLInputElement).disabled = !deck.follow.enabled;
}

export function initFolders(context: FoldersContext): void {
  ctx = context;
  byId('add-folder').addEventListener('click', () => void addFolder());
  byId('delete-folder').addEventListener('click', () => void deleteFolder());
  byId('follow-app-add').addEventListener('click', () => void addFollowApp());
  const input = byId<HTMLInputElement>('follow-app-input');
  input.addEventListener('focus', () => void fillAppList());
  input.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      void addFollowApp();
    }
  });
  byId<HTMLInputElement>('follow-enabled').addEventListener('change', (event) => {
    void ctx?.edit({ kind: 'setFollowApps', enabled: (event.target as HTMLInputElement).checked });
  });
  byId<HTMLSelectElement>('follow-default').addEventListener('change', (event) => {
    const value = (event.target as HTMLSelectElement).value;
    void ctx?.edit({ kind: 'setFollowApps', defaultPage: value === '' ? null : value });
  });
}
