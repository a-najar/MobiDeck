// Window script. Runs sandboxed with no Node access; talks to the main process only through
// `window.mobideck` (see preload.cts). All text goes in via textContent — never innerHTML —
// because device names come from phones.

import type {
  ActionCatalogView,
  ActionEntryView,
  ActionParams,
  AppEntry,
  AppState,
  ApplyResponse,
  DeckKeyView,
  DeckView,
  DeviceView,
  EditRequest,
  FailureView,
  MobiDeckApi,
  PickedPathView,
  StripPreview,
  StripSettingsView,
  WireStripItem,
} from '../model.ts';
import { ICON_PATHS, iconPaths } from './icons.ts';
import { formatKeys, recordShortcut } from './shortcut.ts';
import { GESTURE_NAMES, createMultiStepEditor } from './multistep.ts';
import type { ExtraGesture } from './multistep.ts';
import { decorateTab, dropOnFolder, folderPopoverActions, initFolders, navigationKind, renderFolderAndFollow } from './folders.ts';
import { clipboardActionFields, initClipboardPanel, renderSnippetLibrary } from './clipboard.ts';
import { initRemoteInput } from './remote-input.ts';
import { initWebcam } from './webcam.ts';
import { initRelay, peerActionFields } from './relay.ts';
import { initProfiles } from './profiles.ts';
import { renderPairingQr } from './pairing-qr.ts';
import { initAppTabs } from './app-tabs.ts';
import { adjacentTab, landingTab } from './app-tabs-model.ts';
import type { TabName } from './app-tabs-model.ts';

declare global {
  interface Window {
    mobideck: MobiDeckApi;
  }
}

const api = window.mobideck;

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

const SVG_NS = 'http://www.w3.org/2000/svg';

/** A v1.3 named icon as an inline SVG (same names the phone draws), or undefined if unknown. */
function iconSvg(name: string | undefined): SVGSVGElement | undefined {
  const paths = iconPaths(name);
  if (!paths) return undefined;
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', 'icon-svg');
  svg.setAttribute('aria-hidden', 'true');
  for (const d of paths) {
    const path = document.createElementNS(SVG_NS, 'path');
    path.setAttribute('d', d);
    svg.append(path);
  }
  return svg;
}

function pairingCode(code: string | undefined): string {
  return code && code.length === 6 ? `${code.slice(0, 3)} ${code.slice(3)}` : '––– –––';
}

function statusPill(state: AppState): { text: string; tone: '' | 'ok' | 'bad' } {
  if (state.status === 'starting') return { text: 'Starting…', tone: '' };
  if (state.status !== 'running') return { text: 'Not running', tone: 'bad' };
  const n = state.devices.filter((d) => d.connected).length;
  return { text: n === 0 ? 'Running' : `${n} connected`, tone: 'ok' };
}

function timeAgo(iso: string): string {
  const seconds = Math.max(0, Math.round((Date.now() - Date.parse(iso)) / 1000));
  if (!Number.isFinite(seconds)) return '';
  if (seconds < 60) return 'just now';
  if (seconds < 3600) return `${Math.floor(seconds / 60)} min ago`;
  if (seconds < 86_400) return `${Math.floor(seconds / 3600)} h ago`;
  return new Date(iso).toLocaleDateString();
}

// Two-step remove: the first click arms the button, a second within 3 s revokes.
const armed = new Map<string, number>();

function deviceRow(device: DeviceView): HTMLLIElement {
  const li = el('li');
  const dot = el('span', device.connected ? 'dot on' : 'dot');
  dot.title = device.connected ? 'Connected' : 'Not connected';
  const text = el('div', 'grow');
  const name = el('div', 'name', device.deviceName || 'Unnamed phone');
  name.title = device.deviceName || 'Unnamed phone';
  text.append(name, el('div', 'muted small', device.connected ? 'Connected' : `Last seen ${timeAgo(device.lastSeenAt)}`));
  const isArmed = armed.has(device.deviceId);
  const remove = el('button', isArmed ? 'btn danger' : 'btn', isArmed ? 'Confirm' : 'Remove');
  remove.type = 'button';
  remove.addEventListener('click', () => {
    if (armed.has(device.deviceId)) {
      clearTimeout(armed.get(device.deviceId));
      armed.delete(device.deviceId);
      void api.revoke(device.deviceId);
      return;
    }
    armed.set(
      device.deviceId,
      window.setTimeout(() => {
        armed.delete(device.deviceId);
        void api.getState().then(render);
      }, 3000),
    );
    void api.getState().then(render);
  });
  li.append(dot, text, remove);
  return li;
}

function failureRow(failure: FailureView): HTMLLIElement {
  const li = el('li', 'failure');
  const text = el('div', 'grow');
  const head = el('div');
  head.append(el('span', 'key', failure.keyId), el('span', 'muted small', ` · ${timeAgo(failure.at)}`));
  text.append(head, el('div', 'message', failure.message));
  li.append(text);
  return li;
}

function render(state: AppState): void {
  const serverName = byId('server-name');
  serverName.textContent = state.serverName ? `“${state.serverName}”` : state.status === 'starting' ? 'Starting…' : 'Not running';
  serverName.title = state.serverName ?? '';
  const pill = statusPill(state);
  const status = byId('status');
  status.textContent = pill.text;
  status.className = pill.tone ? `pill ${pill.tone}` : 'pill';

  const problem = byId('problem');
  problem.hidden = state.status === 'running' || state.status === 'starting';
  byId('problem-text').textContent = state.problem ?? '';

  byId('config-warning').hidden = !state.configWarning;
  byId('config-warning-text').textContent = state.configWarning ?? '';

  byId('pairing').hidden = state.status !== 'running';
  byId('code').textContent = pairingCode(state.pairingCode);
  renderPairingQr(state);
  const addresses = byId('addresses');
  addresses.replaceChildren(
    ...(state.addresses.length > 0 ? state.addresses.map((a) => el('li', undefined, a)) : [el('li', undefined, 'No LAN address — is Wi-Fi connected?')]),
  );

  const a11y = byId('accessibility');
  a11y.hidden = state.accessibility === 'not-applicable';
  byId('a11y-ok').hidden = state.accessibility !== 'allowed';
  byId('a11y-grant').hidden = state.accessibility !== 'not-allowed';
  const help = byId('a11y-help');
  help.hidden = state.accessibility !== 'not-allowed';
  const app = state.responsibleApp ?? 'MobiDeck';
  help.textContent = `Turn on “${app}” in System Settings › Privacy & Security › Accessibility, then quit and reopen ${app}.`;

  const devices = byId('devices');
  devices.replaceChildren(...(state.devices.length > 0 ? state.devices.map(deviceRow) : [el('li', 'empty', 'No phones paired yet.')]));

  const failures = byId('failures');
  failures.replaceChildren(...(state.failures.length > 0 ? state.failures.map(failureRow) : [el('li', 'empty', 'None.')]));

  // The first time the device list is known: Phones while nothing is paired, else Deck.
  const landing = landed ? undefined : landingTab(state.status, state.devices.length);
  if (landing) {
    landed = true;
    if (!appTabs.chosen()) appTabs.show(landing); // state arrives over IPC, after appTabs exists
  }
}

let landed = false;

byId('retry').addEventListener('click', () => void api.retry());
byId('a11y-grant').addEventListener('click', () => void api.grantAccessibility());
api.onState(render);
void api.getState().then(render);
initRemoteInput(api);
initWebcam();
initRelay();
initProfiles(api, (message, tone) => toast(message, tone));

// =============================================================================================
// Deck editor
// =============================================================================================

let deck: DeckView | undefined;
let currentPageId: string | undefined;
let busy = false;
const keyImages = new Map<string, string>(); // hash → data URL
const appIconUrls = new Map<string, string | null>(); // app path → data URL (null: none)
let apps: AppEntry[] | undefined;
let appPaths = new Set<string>();

function currentPage(): DeckView['pages'][number] | undefined {
  return deck?.pages.find((p) => p.id === currentPageId) ?? deck?.pages[0];
}

let toastTimer: number | undefined;
function toast(message: string, tone: 'info' | 'error' = 'info'): void {
  const node = byId('toast');
  node.textContent = message;
  node.className = tone === 'error' ? 'toast error' : 'toast';
  node.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = window.setTimeout(() => (node.hidden = true), tone === 'error' ? 7000 : 3500);
}

async function loadDeck(): Promise<void> {
  const result = await api.getDeck();
  if (!result) return;
  if (!result.ok) {
    deck = undefined;
    byId('deck-error').hidden = false;
    byId('deck-error-text').textContent = result.message;
  } else {
    byId('deck-error').hidden = true;
    deck = result.deck;
  }
  renderDeck();
}

/** `quiet`: the caller shows a refusal itself (forms keep it next to the fields). */
async function edit(request: EditRequest, quiet = false): Promise<ApplyResponse | undefined> {
  if (!deck || busy) return undefined;
  busy = true;
  try {
    const result = await api.applyEdit(request, deck.revision);
    if (result.ok) {
      deck = result.deck;
      if (result.pageId) currentPageId = result.pageId;
      if (result.notice) toast(result.notice);
    } else {
      if (result.deck) deck = result.deck; // changed on disk: show the fresh version
      if (!quiet || result.conflict) toast(result.message, 'error');
    }
    renderDeck();
    return result;
  } finally {
    busy = false;
  }
}

// ---- images -------------------------------------------------------------------------------

const pendingKeyImages = new Set<string>();
function requestKeyImages(hashes: string[]): void {
  const missing = hashes.filter((h) => !keyImages.has(h) && !pendingKeyImages.has(h));
  if (missing.length === 0) return;
  for (const h of missing) pendingKeyImages.add(h);
  void api.getKeyImages(missing.slice(0, 64)).then((found) => {
    for (const h of missing) pendingKeyImages.delete(h);
    let changed = false;
    for (const [hash, url] of Object.entries(found)) {
      keyImages.set(hash, url);
      changed = true;
    }
    if (changed) {
      renderDeck();
      renderStripPreview();
    }
  });
}

// App icons are fetched in small batches; callers get a callback when theirs arrives.
const iconWaiters = new Map<string, Array<(url: string | null) => void>>();
let iconBatch: string[] = [];
let iconTimer: number | undefined;
function appIcon(path: string, done: (url: string | null) => void): void {
  if (appIconUrls.has(path)) return done(appIconUrls.get(path) ?? null);
  const waiting = iconWaiters.get(path);
  if (waiting) return void waiting.push(done);
  iconWaiters.set(path, [done]);
  iconBatch.push(path);
  if (iconTimer === undefined) iconTimer = window.setTimeout(flushIcons, 30);
}
function flushIcons(): void {
  iconTimer = undefined;
  while (iconBatch.length > 0) {
    const batch = iconBatch.splice(0, 24);
    void api.getAppIcons(batch).then((found) => {
      for (const path of batch) {
        const url = found[path] ?? null;
        appIconUrls.set(path, url);
        for (const cb of iconWaiters.get(path) ?? []) cb(url);
        iconWaiters.delete(path);
      }
    });
  }
}

async function ensureApps(refresh = false): Promise<AppEntry[]> {
  if (!apps || refresh) {
    apps = await api.listApps(refresh);
    appPaths = new Set(apps.map((a) => a.path));
    if (refresh) appIconUrls.clear();
  }
  return apps;
}

// ---- grid ---------------------------------------------------------------------------------

let dragKeyId: string | undefined;

function keyFace(key: DeckKeyView): HTMLElement {
  // One neutral surface for every key (v1.3 "calm colours"); precedence image → icon → glyph → label.
  const face = el('span', 'face');
  const imgUrl = key.imageHash ? keyImages.get(key.imageHash) : undefined;
  const fallback = (): void => {
    const icon = iconSvg(key.icon);
    face.replaceChildren(icon ?? el('span', 'glyph', key.glyph ?? (key.label.trim().charAt(0).toUpperCase() || '•')));
  };
  if (imgUrl) {
    const img = el('img');
    img.src = imgUrl;
    img.alt = '';
    face.append(img);
  } else {
    fallback();
    if (key.imageHash) requestKeyImages([key.imageHash]);
    else if (key.app && !key.iconIsCustom && appPaths.has(key.app)) {
      // Before the companion has the real key image, show the picker icon of the same app.
      appIcon(key.app, (url) => {
        if (!url) return;
        const img = el('img');
        img.src = url;
        img.alt = '';
        face.replaceChildren(img);
      });
    }
  }
  return face;
}

/** v1.4 (T2): small marks for multi-step keys and keys with hold / double-tap actions. */
function keyBadges(key: DeckKeyView): HTMLElement | undefined {
  const marks: [string, string][] = [];
  if (key.steps) marks.push([`${key.steps}×`, `${key.steps} steps`]);
  if (key.holdAction) marks.push(['H', `Hold: ${key.holdAction.title}`]);
  if (key.doubleAction) marks.push(['2×', `Double-tap: ${key.doubleAction.title}`]);
  if (marks.length === 0) return undefined;
  const box = el('span', 'key-badges');
  for (const [text, title] of marks) {
    const badge = el('span', 'key-badge', text);
    badge.title = title;
    box.append(badge);
  }
  return box;
}

function slotButton(pageId: string, slot: number, key: DeckKeyView | undefined): HTMLButtonElement {
  const button = el('button', key ? 'slot' : 'slot empty');
  button.type = 'button';
  button.dataset['slot'] = String(slot);
  if (key) {
    button.append(keyFace(key), el('span', 'label', key.label));
    const badges = keyBadges(key);
    if (badges) button.append(badges);
    if (key.background) {
      const accent = el('span', 'accent');
      accent.style.background = key.background;
      button.append(accent);
    }
    button.setAttribute('aria-label', `${key.label || key.id}${key.kind === 'app' ? ' (app)' : ''}`);
    button.title = key.label || key.id;
    button.draggable = true;
    button.addEventListener('dragstart', (event) => {
      dragKeyId = key.id;
      event.dataTransfer?.setData('text/plain', key.id);
      if (event.dataTransfer) event.dataTransfer.effectAllowed = 'move';
      button.classList.add('dragging');
    });
    button.addEventListener('dragend', () => {
      dragKeyId = undefined;
      button.classList.remove('dragging');
      document.querySelectorAll('.drop-target').forEach((n) => n.classList.remove('drop-target'));
    });
    button.addEventListener('click', () => openKeyPopover(button, key));
  } else {
    button.append(el('span', 'plus', '+'));
    button.setAttribute('aria-label', `Empty key ${slot + 1}: add an app or action`);
    button.addEventListener('click', () => openPicker({ kind: 'add', pageId, slot }));
  }
  button.addEventListener('dragover', (event) => {
    if (!dragKeyId) return;
    event.preventDefault();
    button.classList.add('drop-target');
  });
  button.addEventListener('dragleave', () => button.classList.remove('drop-target'));
  button.addEventListener('drop', (event) => {
    event.preventDefault();
    button.classList.remove('drop-target');
    const keyId = dragKeyId;
    dragKeyId = undefined;
    if (keyId && dropOnFolder(key, keyId)) return; // v1.4: into the folder
    if (keyId && keyId !== key?.id) void edit({ kind: 'moveKey', keyId, toPageId: pageId, toSlot: slot });
  });
  return button;
}

function renderDeck(): void {
  multiStep.onDeckChanged();
  const tabs = byId('tabs');
  const grid = byId('grid');
  const page = currentPage();
  const hasDeck = Boolean(deck && page);
  for (const id of ['add-page', 'add-app', 'rename-page', 'delete-page']) (byId(id) as HTMLButtonElement).disabled = !hasDeck;
  renderStripSettings();
  renderSnippetLibrary(deck); // v1.4 T4
  if (!deck || !page) {
    tabs.replaceChildren();
    grid.replaceChildren();
    byId('page-info').textContent = '';
    return;
  }
  currentPageId = page.id;
  (byId('add-app') as HTMLButtonElement).disabled = !deck.canAddApps;
  (byId('add-page') as HTMLButtonElement).disabled = deck.pages.length >= deck.limits.maxPages;

  tabs.replaceChildren(
    ...deck.pages.map((p) => {
      const tab = el('button', p.id === page.id ? 'tab active' : 'tab', p.name);
      tab.type = 'button';
      tab.title = p.name;
      tab.dataset['page'] = p.id;
      tab.setAttribute('role', 'tab');
      tab.setAttribute('aria-selected', String(p.id === page.id));
      tab.setAttribute('aria-controls', 'grid');
      tab.tabIndex = p.id === page.id ? 0 : -1;
      tab.addEventListener('click', () => {
        currentPageId = p.id;
        closePopover();
        renderDeck();
      });
      tab.addEventListener('focus', () => tab.scrollIntoView({ block: 'nearest', inline: 'nearest' }));
      tab.addEventListener('keydown', (event) => {
        if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key) || !deck) return;
        event.preventDefault();
        const ids = deck.pages.map((x) => x.id);
        const next = adjacentTab(p.id, ids, event.key as 'ArrowLeft' | 'ArrowRight' | 'Home' | 'End');
        currentPageId = next;
        closePopover();
        renderDeck();
        tabs.querySelector<HTMLElement>(`[data-page="${CSS.escape(next)}"]`)?.focus();
      });
      tab.addEventListener('dblclick', () => renamePage(p.id, p.name));
      decorateTab(tab, p);
      tab.addEventListener('dragover', (event) => {
        if (!dragKeyId || p.id === page.id) return;
        event.preventDefault();
        tab.classList.add('drop-target');
      });
      tab.addEventListener('dragleave', () => tab.classList.remove('drop-target'));
      tab.addEventListener('drop', (event) => {
        event.preventDefault();
        tab.classList.remove('drop-target');
        const keyId = dragKeyId;
        dragKeyId = undefined;
        if (!keyId) return;
        void edit({ kind: 'moveKey', keyId, toPageId: p.id }).then((r) => {
          if (r?.ok) toast(`Moved to “${p.name}”.`);
        });
      });
      return tab;
    }),
  );

  updateTabsFade();

  const slots = deck.columns * deck.rows;
  byId('page-info').textContent = `${page.keys.length} of ${slots} keys · ${deck.columns} × ${deck.rows}`;
  (byId('delete-page') as HTMLButtonElement).disabled = page.keys.length > 0 || deck.pages.length <= 1;
  (byId('delete-page') as HTMLButtonElement).title = page.keys.length > 0 ? 'Only empty pages can be deleted' : '';

  grid.style.setProperty('--cols', String(deck.columns));
  grid.style.setProperty('--rows', String(deck.rows));
  grid.parentElement?.style.setProperty('--rows', String(deck.rows)); // .grid-wrap's minimum height
  const bySlot = new Map(page.keys.map((k) => [k.slot, k]));
  const cells: HTMLElement[] = [];
  for (let slot = 0; slot < slots; slot++) cells.push(slotButton(page.id, slot, bySlot.get(slot)));
  grid.replaceChildren(...cells);
  renderFolderAndFollow();
  const needAppIcons = page.keys.some((k) => !k.imageHash && k.app);
  if (needAppIcons && !apps) void ensureApps().then(() => renderDeck());
}

/** The page tabs fade out at the right edge while more of them are scrolled out of view. */
function updateTabsFade(): void {
  const tabs = byId('tabs');
  const overflowing = tabs.scrollWidth > tabs.clientWidth + 1;
  tabs.classList.toggle('overflowing', overflowing);
  tabs.classList.toggle('at-end', !overflowing || tabs.scrollLeft + tabs.clientWidth >= tabs.scrollWidth - 1);
}
byId('tabs').addEventListener('scroll', updateTabsFade, { passive: true });

// ---- key popover --------------------------------------------------------------------------

let popoverKeyId: string | undefined;

function closePopover(): void {
  byId('popover').hidden = true;
  popoverKeyId = undefined;
}

function openKeyPopover(anchor: HTMLElement, key: DeckKeyView): void {
  if (popoverKeyId === key.id && !byId('popover').hidden) return closePopover();
  const pop = byId('popover');
  popoverKeyId = key.id;
  const title = el('div', 'pop-title', key.label || key.id);
  const sub = el('div', 'muted small', navigationKind(key) ?? (key.kind === 'app' ? 'Opens an app' : 'Action'));
  const actions = el('div', 'pop-actions');
  const action = (label: string, onClick: () => void, cls = 'btn'): HTMLButtonElement => {
    const b = el('button', cls, label);
    b.type = 'button';
    b.addEventListener('click', () => {
      closePopover();
      onClick();
    });
    return b;
  };
  actions.append(action('Rename', () => renameKey(key)));
  actions.append(...folderPopoverActions(key, action));
  if (deck?.canAddApps && !navigationKind(key)) {
    const change = action('Change…', () => void openPicker({ kind: 'change', keyId: key.id, label: key.label || key.id }, key.kind === 'app' ? 'apps' : 'actions'));
    change.title = 'Give this key another app or action';
    actions.append(change);
  }
  if (deck?.canAddApps && !key.tapLocked) {
    const steps = action('Steps…', () => void multiStep.openForKey(key, 'tap'));
    steps.title = 'Run several actions one after another';
    actions.append(steps);
  }
  if (deck?.canAddApps && !key.noGestures) {
    const gestures = action('Hold / 2×…', () => multiStep.openGestures(key));
    gestures.title = 'Actions for press-and-hold and double-tap';
    actions.append(gestures);
  }
  const icon = action('Icon…', () => openIconChooser(key));
  icon.id = 'pop-icon';
  actions.append(icon);
  actions.append(action('Remove', () => void edit(key.folder ? { kind: 'removeFolder', keyId: key.id } : { kind: 'removeKey', keyId: key.id }), 'btn danger'));
  pop.replaceChildren(title, sub, actions);
  pop.hidden = false;
  const r = anchor.getBoundingClientRect();
  const width = pop.offsetWidth;
  const left = Math.min(Math.max(8, r.left + r.width / 2 - width / 2), window.innerWidth - width - 8);
  const below = r.bottom + 6 + pop.offsetHeight < window.innerHeight;
  pop.style.left = `${left}px`;
  pop.style.top = `${below ? r.bottom + 6 : Math.max(8, r.top - pop.offsetHeight - 6)}px`;
  (pop.querySelector('button') as HTMLButtonElement | null)?.focus();
}

// The popover is placed once from its key: close it when the layout moves under it.
window.addEventListener('resize', () => {
  closePopover();
  updateTabsFade();
});
byId('deck-view').addEventListener('scroll', closePopover, { capture: true, passive: true });

document.addEventListener('mousedown', (event) => {
  const pop = byId('popover');
  if (!pop.hidden && !pop.contains(event.target as Node) && !(event.target as HTMLElement).closest('.slot')) closePopover();
});

// ---- text prompt --------------------------------------------------------------------------

let promptDone: ((value: string | undefined) => void) | undefined;

function ask(title: string, value: string, max: number, hint: string): Promise<string | undefined> {
  byId('prompt-title').textContent = title;
  byId('prompt-hint').textContent = hint;
  const input = byId<HTMLInputElement>('prompt-input');
  input.value = value;
  input.maxLength = max;
  byId('prompt').hidden = false;
  input.focus();
  input.select();
  return new Promise((resolve) => {
    promptDone = (v) => {
      byId('prompt').hidden = true;
      promptDone = undefined;
      resolve(v);
    };
  });
}

byId('prompt-form').addEventListener('submit', (event) => {
  event.preventDefault();
  promptDone?.(byId<HTMLInputElement>('prompt-input').value);
});
byId('prompt-cancel').addEventListener('click', () => promptDone?.(undefined));

async function renameKey(key: DeckKeyView): Promise<void> {
  const label = await ask('Rename key', key.label, deck?.limits.maxLabel ?? 24, `Up to ${deck?.limits.maxLabel ?? 24} characters; may be empty.`);
  if (label !== undefined && label !== key.label) await edit({ kind: 'renameKey', keyId: key.id, label });
}

async function renamePage(pageId: string, name: string): Promise<void> {
  const next = await ask('Rename page', name, deck?.limits.maxPageName ?? 32, `1–${deck?.limits.maxPageName ?? 32} characters.`);
  if (next !== undefined && next.trim() && next !== name) await edit({ kind: 'renamePage', pageId, name: next });
}

byId('add-page').addEventListener('click', async () => {
  if (!deck) return;
  const name = await ask('New page', `Page ${deck.pages.length + 1}`, deck.limits.maxPageName, `1–${deck.limits.maxPageName} characters.`);
  if (name !== undefined && name.trim()) await edit({ kind: 'addPage', name });
});
byId('rename-page').addEventListener('click', () => {
  const page = currentPage();
  if (page) void renamePage(page.id, page.name);
});
byId('delete-page').addEventListener('click', () => {
  const page = currentPage();
  if (page) void edit({ kind: 'removePage', pageId: page.id });
});
byId('open-profile').addEventListener('click', () => void api.openProfile());
byId('deck-error-open').addEventListener('click', () => void api.openProfile());

// ---- app picker ---------------------------------------------------------------------------

type PickerTarget =
  | { kind: 'add'; pageId: string; slot?: number }
  | { kind: 'change'; keyId: string; label: string }
  /** v1.4 (T2): a step for the open multi-step editor. */
  | { kind: 'step' }
  /** v1.4 (T2): a key's hold / double-tap action. */
  | { kind: 'gesture'; keyId: string; label: string; gesture: ExtraGesture };
type PickerTab = 'apps' | 'actions';
let pickerTab: PickerTab = 'apps';
let pickerTarget: PickerTarget | undefined;
let pickerItems: AppEntry[] = [];
let pickerActive = 0;
let returnFocus: HTMLElement | null = null;

const iconObserver = new IntersectionObserver(
  (entries) => {
    for (const entry of entries) {
      if (!entry.isIntersecting) continue;
      const row = entry.target as HTMLElement;
      iconObserver.unobserve(row);
      const path = row.dataset['path'];
      const img = row.querySelector('img');
      if (!path || !img) continue;
      appIcon(path, (url) => {
        if (url) img.src = url;
        else img.classList.add('none');
      });
    }
  },
  { root: null, rootMargin: '120px' },
);

function renderPickerList(): void {
  const list = byId('picker-list');
  const query = byId<HTMLInputElement>('picker-search').value.trim().toLowerCase();
  pickerItems = (apps ?? []).filter((a) => a.name.toLowerCase().includes(query));
  pickerActive = Math.min(pickerActive, Math.max(0, pickerItems.length - 1));
  iconObserver.disconnect();
  list.replaceChildren(
    ...pickerItems.map((item, index) => {
      const li = el('li', index === pickerActive ? 'app-row active' : 'app-row');
      li.id = `app-${index}`;
      li.setAttribute('role', 'option');
      li.setAttribute('aria-selected', String(index === pickerActive));
      li.dataset['path'] = item.path;
      li.title = item.path;
      const img = el('img', 'app-icon');
      img.alt = '';
      img.width = 28;
      img.height = 28;
      const cached = appIconUrls.get(item.path);
      if (cached) img.src = cached;
      li.append(img, el('span', 'app-name', item.name));
      li.addEventListener('mousedown', (event) => event.preventDefault()); // keep focus in search
      li.addEventListener('click', () => void choose(item));
      if (!appIconUrls.has(item.path)) iconObserver.observe(li);
      return li;
    }),
  );
  list.setAttribute('aria-activedescendant', pickerItems.length ? `app-${pickerActive}` : '');
  byId('picker-status').textContent = apps === undefined ? 'Looking for apps…' : pickerItems.length === 0 ? 'No apps match.' : `${pickerItems.length} app${pickerItems.length === 1 ? '' : 's'}`;
}

function moveActive(delta: number): void {
  if (pickerItems.length === 0) return;
  const list = byId('picker-list');
  list.children[pickerActive]?.classList.remove('active');
  list.children[pickerActive]?.setAttribute('aria-selected', 'false');
  pickerActive = Math.max(0, Math.min(pickerItems.length - 1, pickerActive + delta));
  const row = list.children[pickerActive] as HTMLElement | undefined;
  row?.classList.add('active');
  row?.setAttribute('aria-selected', 'true');
  row?.scrollIntoView({ block: 'nearest' });
  list.setAttribute('aria-activedescendant', `app-${pickerActive}`);
}

async function openPicker(target: PickerTarget, tab: PickerTab = pickerTab): Promise<void> {
  if (!deck?.canAddApps) return;
  closePopover();
  pickerTarget = target;
  returnFocus = document.activeElement as HTMLElement | null;
  byId('picker-title').textContent = pickerTitle(target);
  byId<HTMLInputElement>('picker-search').value = '';
  byId<HTMLInputElement>('actions-search').value = '';
  pickerActive = 0;
  actionActive = 0;
  byId('picker').hidden = false;
  await showPickerTab(tab);
}

function pickerTitle(target: PickerTarget): string {
  switch (target.kind) {
    case 'change':
      return `Change “${target.label}”`;
    case 'step':
      return 'Add a step';
    case 'gesture':
      return `${GESTURE_NAMES[target.gesture]} on “${target.label}”`;
    case 'add':
      return 'Add a key';
  }
}

async function showPickerTab(tab: PickerTab): Promise<void> {
  pickerTab = tab;
  for (const t of ['apps', 'actions'] as const) {
    const button = byId(`picker-tab-${t}`);
    button.classList.toggle('active', t === tab);
    button.setAttribute('aria-selected', String(t === tab));
    button.tabIndex = t === tab ? 0 : -1;
    byId(`picker-${t}`).hidden = t !== tab;
  }
  byId('action-form').hidden = true;
  byId('picker-refresh').hidden = tab !== 'apps';
  if (tab === 'apps') {
    const search = byId<HTMLInputElement>('picker-search');
    search.focus();
    renderPickerList();
    await ensureApps();
    if (!byId('picker').hidden && pickerTab === 'apps') renderPickerList();
  } else {
    byId<HTMLInputElement>('actions-search').focus();
    renderActionList();
    await ensureActionCatalog();
    if (!byId('picker').hidden && pickerTab === 'actions') renderActionList();
  }
}

function closePicker(): void {
  byId('picker').hidden = true;
  byId('action-form').hidden = true;
  iconObserver.disconnect();
  pickerTarget = undefined;
  actionForm = undefined;
  returnFocus?.focus();
}

async function choose(item: AppEntry): Promise<void> {
  const target = pickerTarget;
  if (target?.kind === 'step') {
    const problem = await multiStep.addStep({ appPath: item.path });
    if (problem) return toast(problem, 'error');
  }
  closePicker();
  if (!target || target.kind === 'step') return;
  if (target.kind === 'gesture') {
    await edit({ kind: 'setSteps', keyId: target.keyId, gesture: target.gesture, steps: [{ appPath: item.path }], delayMs: 0 });
    return;
  }
  if (target.kind === 'change') {
    await edit({ kind: 'setApp', keyId: target.keyId, appPath: item.path });
    return;
  }
  const result = await edit({ kind: 'addApp', pageId: target.pageId, appPath: item.path, ...(target.slot === undefined ? {} : { slot: target.slot }) });
  if (result?.ok && target.slot === undefined && result.pageId && result.pageId !== target.pageId) toast(`That page was full, so ${item.name} went on a new page.`);
}

byId('picker-search').addEventListener('input', () => {
  pickerActive = 0;
  renderPickerList();
});
byId('picker-search').addEventListener('keydown', (event) => {
  if (event.key === 'ArrowDown') moveActive(1);
  else if (event.key === 'ArrowUp') moveActive(-1);
  else if (event.key === 'PageDown') moveActive(8);
  else if (event.key === 'PageUp') moveActive(-8);
  else if (event.key === 'Enter') {
    const item = pickerItems[pickerActive];
    if (item) void choose(item);
  } else return;
  event.preventDefault();
});
byId('picker-close').addEventListener('click', closePicker);
byId('picker-refresh').addEventListener('click', async () => {
  apps = undefined;
  renderPickerList();
  await ensureApps(true);
  renderPickerList();
});
byId('picker').addEventListener('mousedown', (event) => {
  if (event.target === byId('picker')) closePicker();
});
byId('add-app').addEventListener('click', () => {
  const page = currentPage();
  if (page) void openPicker({ kind: 'add', pageId: page.id });
});

byId('picker-tab-apps').addEventListener('click', () => void showPickerTab('apps'));
byId('picker-tab-actions').addEventListener('click', () => void showPickerTab('actions'));
for (const t of ['apps', 'actions'] as const) {
  byId(`picker-tab-${t}`).addEventListener('keydown', (event) => {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
    event.preventDefault();
    const next = adjacentTab<PickerTab>(t, ['apps', 'actions'], event.key as 'ArrowLeft' | 'ArrowRight' | 'Home' | 'End');
    void showPickerTab(next).then(() => byId(`picker-tab-${next}`).focus());
    byId(`picker-tab-${next}`).focus();
  });
}

document.addEventListener('keydown', (event) => {
  if (event.key !== 'Escape') return;
  if (!byId('icon-chooser').hidden) closeIconChooser();
  else if (!byId('picker').hidden) closePicker();
  else if (!byId('prompt').hidden) promptDone?.(undefined);
  else if (!byId('popover').hidden) closePopover();
});

api.onDeckChanged(() => void loadDeck());
void loadDeck();

// ---- action picker (the picker's Actions tab) ----------------------------------------------

let actionCatalog: ActionCatalogView | undefined;
let actionItems: ActionEntryView[] = []; // selectable rows, in display order
let actionActive = 0;

async function ensureActionCatalog(): Promise<ActionCatalogView | undefined> {
  if (!actionCatalog) actionCatalog = await api.listActions();
  return actionCatalog;
}

const PLATFORM_NAME: Record<string, string> = { mac: 'macOS', windows: 'Windows', unsupported: 'this computer' };

function actionIcon(name: string): HTMLElement {
  const box = el('span', 'action-icon');
  const svg = iconSvg(name);
  if (svg) box.append(svg);
  return box;
}

function renderActionList(): void {
  const list = byId('actions-list');
  if (!actionCatalog) {
    list.replaceChildren(el('p', 'muted small pad', 'Loading…'));
    return;
  }
  const query = byId<HTMLInputElement>('actions-search').value.trim().toLowerCase();
  const matches = (e: ActionEntryView, category: string): boolean =>
    !query || e.name.toLowerCase().includes(query) || (e.hint ?? '').toLowerCase().includes(query) || category.toLowerCase().includes(query);
  actionItems = [];
  const groups: HTMLElement[] = [];
  for (const category of actionCatalog.categories) {
    const entries = category.entries.filter((e) => matches(e, category.name));
    if (entries.length === 0) continue;
    const group = el('div', 'action-group');
    group.append(el('h3', 'group-title', category.name));
    if (category.id === 'advanced') group.append(el('p', 'warn-line small', '⚠ Runs a command with your account’s full permissions. Only add commands you understand.'));
    const ul = el('ul', 'rows');
    for (const entry of entries) {
      const index = entry.available ? actionItems.push(entry) - 1 : -1;
      const li = el('li', entry.available ? 'app-row' : 'app-row unavailable');
      li.dataset['entry'] = entry.id;
      li.setAttribute('role', 'option');
      if (index >= 0) li.id = `action-${index}`;
      if (index === actionActive) li.classList.add('active');
      li.setAttribute('aria-selected', String(index === actionActive));
      if (!entry.available) li.setAttribute('aria-disabled', 'true');
      li.append(actionIcon(entry.icon), el('span', 'app-name', entry.name));
      const hint = entry.available ? entry.hint : `Not available on ${PLATFORM_NAME[actionCatalog.platform]}`;
      if (hint) li.append(el('span', 'hint', hint));
      li.title = hint ? `${entry.name} — ${hint}` : entry.name;
      li.addEventListener('mousedown', (event) => event.preventDefault()); // keep focus in search
      if (entry.available) li.addEventListener('click', () => openActionForm(entry));
      ul.append(li);
    }
    group.append(ul);
    groups.push(group);
  }
  const target = pickerTarget;
  if (target?.kind === 'add' && (!query || 'multiple steps sequence macro'.includes(query))) {
    // v1.4 (T2): a key that runs several actions; built in the steps editor.
    const group = el('div', 'action-group');
    group.append(el('h3', 'group-title', 'Sequences'));
    const ul = el('ul', 'rows');
    const li = el('li', 'app-row');
    li.id = 'action-multi-step';
    li.setAttribute('role', 'option');
    li.append(actionIcon('layers'), el('span', 'app-name', 'Multiple steps…'), el('span', 'hint', 'One key, several actions'));
    li.addEventListener('mousedown', (event) => event.preventDefault());
    li.addEventListener('click', () => {
      closePicker();
      void multiStep.openForNewKey(target.pageId, target.slot);
    });
    ul.append(li);
    group.append(ul);
    groups.push(group);
  }
  actionActive = Math.min(actionActive, Math.max(0, actionItems.length - 1));
  list.replaceChildren(...(groups.length > 0 ? groups : [el('p', 'muted small pad', 'No actions match.')]));
  list.setAttribute('aria-activedescendant', actionItems.length ? `action-${actionActive}` : '');
}

function moveActionActive(delta: number): void {
  if (actionItems.length === 0) return;
  document.getElementById(`action-${actionActive}`)?.classList.remove('active');
  document.getElementById(`action-${actionActive}`)?.setAttribute('aria-selected', 'false');
  actionActive = Math.max(0, Math.min(actionItems.length - 1, actionActive + delta));
  const row = document.getElementById(`action-${actionActive}`);
  row?.classList.add('active');
  row?.setAttribute('aria-selected', 'true');
  row?.scrollIntoView({ block: 'nearest' });
  byId('actions-list').setAttribute('aria-activedescendant', `action-${actionActive}`);
}

byId('actions-search').addEventListener('input', () => {
  actionActive = 0;
  renderActionList();
});
byId('actions-search').addEventListener('keydown', (event) => {
  if (event.key === 'ArrowDown') moveActionActive(1);
  else if (event.key === 'ArrowUp') moveActionActive(-1);
  else if (event.key === 'Enter') {
    const entry = actionItems[actionActive];
    if (entry) openActionForm(entry);
  } else return;
  event.preventDefault();
});

// ---- the form shown after choosing an action ----

interface ActionFormState {
  entry: ActionEntryView;
  labelEdited: boolean;
  keys?: string[];
  picked?: PickedPathView;
  /** Reads the entry-specific fields into params (label is added by submit). */
  read(): ActionParams;
  /** The label to suggest from the current fields. */
  suggest(): string;
  /** v1.4 (T4) forms: why the form can't be sent yet. */
  missing?(): string | undefined;
}
let actionForm: ActionFormState | undefined;

function field(labelText: string, control: HTMLElement, help?: string): HTMLElement {
  const wrap = el('div', 'field');
  const id = control.id || `f-${Math.random().toString(36).slice(2)}`;
  control.id = id;
  const label = el('label', 'field-label', labelText);
  label.htmlFor = id;
  wrap.append(label, control);
  if (help) wrap.append(el('p', 'muted small', help));
  return wrap;
}

function textInput(id: string, max: number, placeholder = '', type = 'text'): HTMLInputElement {
  const input = el('input', 'search');
  input.id = id;
  input.type = type;
  input.maxLength = max;
  input.placeholder = placeholder;
  input.autocomplete = 'off';
  input.spellcheck = false;
  return input;
}

function textArea(id: string, max: number, placeholder: string, mono = false): HTMLTextAreaElement {
  const area = el('textarea', mono ? 'search area mono' : 'search area');
  area.id = id;
  area.maxLength = max;
  area.placeholder = placeholder;
  area.rows = 4;
  area.spellcheck = false;
  return area;
}

function setFormError(message: string | undefined): void {
  const node = byId('action-error');
  node.textContent = message ?? '';
  node.hidden = !message;
}

function fitLabel(text: string): string {
  const max = actionCatalog?.limits.label ?? 24;
  const clean = text.replace(/\s+/g, ' ').trim();
  return clean.length <= max ? clean : `${clean.slice(0, max - 1).trimEnd()}…`;
}

function refreshSuggestedLabel(): void {
  if (!actionForm || actionForm.labelEdited) return;
  byId<HTMLInputElement>('action-label').value = fitLabel(actionForm.suggest());
}

function openActionForm(entry: ActionEntryView): void {
  if (!actionCatalog || !entry.available) return;
  const catalog = actionCatalog;
  const platform = catalog.platform;
  byId('picker-actions').hidden = true;
  byId('action-form').hidden = false;
  byId('action-form-title').textContent = entry.name.replace(/…$/, '');
  const iconBox = byId('action-form-icon');
  iconBox.replaceChildren(...(iconSvg(entry.icon) ? [iconSvg(entry.icon)!] : []));
  byId('action-submit').textContent = pickerTarget?.kind === 'change' || pickerTarget?.kind === 'gesture' ? 'Save' : 'Add';
  setFormError(undefined);

  const fields: HTMLElement[] = [];
  let focus: HTMLElement | undefined;
  const state: ActionFormState = { entry, labelEdited: false, read: () => ({}), suggest: () => entry.defaultLabel };

  switch (entry.form) {
    case 'none':
      if (entry.hint) fields.push(el('p', 'muted small', `Sends ${entry.hint}.`));
      break;
    case 'media': {
      if (platform === 'mac') {
        const select = el('select', 'search');
        select.id = 'action-player';
        select.append(Object.assign(el('option', undefined, 'Whatever is playing (default)'), { value: '' }));
        for (const player of catalog.players) {
          const option = el('option', undefined, player);
          option.value = player;
          select.append(option);
        }
        fields.push(field('Player', select, 'Like the media keys on your keyboard by default: controls whatever is playing (Spotify, a browser tab, Music…). Pick an app to always control that one.'));
        state.read = () => (select.value ? { player: select.value } : {});
      } else {
        fields.push(el('p', 'muted small', 'Controls whichever player is active.'));
      }
      break;
    }
    case 'shortcut': {
      const recorder = el('button', 'recorder');
      recorder.type = 'button';
      recorder.id = 'shortcut-recorder';
      const shown = el('span', 'recorder-keys', 'Click here, then press the shortcut');
      recorder.append(shown);
      const message = el('p', 'form-error small');
      message.hidden = true;
      const clear = el('button', 'btn ghost', 'Clear');
      clear.type = 'button';
      clear.hidden = true;
      const show = (): void => {
        shown.textContent = state.keys ? formatKeys(state.keys, platform) : document.activeElement === recorder ? 'Press the shortcut…' : 'Click here, then press the shortcut';
        recorder.classList.toggle('has-keys', Boolean(state.keys));
        clear.hidden = !state.keys;
      };
      recorder.addEventListener('focus', () => {
        recorder.classList.add('recording');
        show();
      });
      recorder.addEventListener('blur', () => {
        recorder.classList.remove('recording');
        show();
      });
      recorder.addEventListener('keydown', (event) => {
        const plainTab = event.key === 'Tab' && !event.metaKey && !event.ctrlKey && !event.altKey;
        if (plainTab) return; // keep keyboard navigation working
        event.preventDefault();
        event.stopPropagation();
        const result = recordShortcut(event, platform);
        if (result.kind === 'pending') {
          shown.textContent = result.keys.length > 0 ? `${formatKeys(result.keys, platform)}…` : 'Press the shortcut…';
          return;
        }
        if (result.kind === 'unsupported') {
          message.textContent = result.message;
          message.hidden = false;
          return;
        }
        message.hidden = true;
        state.keys = result.keys;
        show();
        refreshSuggestedLabel();
      });
      recorder.addEventListener('keyup', () => {
        if (!state.keys) show();
      });
      clear.addEventListener('click', () => {
        state.keys = undefined;
        recorder.focus();
        show();
        refreshSuggestedLabel();
      });
      const row = el('div', 'recorder-row');
      row.append(recorder, clear);
      fields.push(
        field('Shortcut', row, platform === 'mac'
          ? 'Some shortcuts (like ⌘Space or ⌘Tab) are taken by macOS before MobiDeck sees them; find those under System.'
          : 'The Windows key can’t be sent; use Ctrl, Alt and Shift.'),
        message,
      );
      state.read = () => (state.keys ? { keys: state.keys } : {});
      state.suggest = () => (state.keys ? formatKeys(state.keys, platform) : entry.defaultLabel);
      focus = recorder;
      break;
    }
    case 'text': {
      const area = textArea('action-text', catalog.limits.text, 'Text to type when the key is pressed');
      area.addEventListener('input', refreshSuggestedLabel);
      fields.push(field('Text', area, 'Typed into the app in front, as if from the keyboard. New lines press Enter.'));
      state.read = () => ({ text: area.value });
      state.suggest = () => area.value.trim().split('\n')[0]?.trim() || entry.defaultLabel;
      focus = area;
      break;
    }
    case 'url': {
      const input = textInput('action-url', catalog.limits.url, 'https://example.com', 'url');
      input.addEventListener('input', refreshSuggestedLabel);
      fields.push(field('Web address', input));
      state.read = () => ({ url: input.value });
      state.suggest = () => {
        const raw = input.value.trim();
        try {
          return new URL(/^[a-z][a-z0-9+.-]*:/i.test(raw) ? raw : `https://${raw}`).hostname.replace(/^www\./, '') || entry.defaultLabel;
        } catch {
          return entry.defaultLabel;
        }
      };
      focus = input;
      break;
    }
    case 'path': {
      const chosen = el('p', 'path-display muted small', 'Nothing chosen yet.');
      const buttons = el('div', 'toolbar');
      for (const kind of ['file', 'folder'] as const) {
        const b = el('button', 'btn', kind === 'file' ? 'Choose file…' : 'Choose folder…');
        b.type = 'button';
        b.id = `action-choose-${kind}`;
        b.addEventListener('click', async () => {
          const picked = await api.pickPath(kind);
          if (!picked) return;
          state.picked = picked;
          chosen.textContent = picked.path;
          chosen.title = picked.path;
          chosen.classList.remove('muted');
          setFormError(undefined);
          refreshSuggestedLabel();
        });
        buttons.append(b);
        if (!focus) focus = b;
      }
      const wrap = el('div', 'path-field');
      wrap.append(buttons, chosen);
      fields.push(field('File or folder', wrap, 'Opens with its usual app; folders open in the file manager.'));
      state.read = () => (state.picked ? { path: state.picked.path } : {});
      state.suggest = () => (state.picked ? state.picked.name.replace(/\.app$/i, '') : entry.defaultLabel);
      break;
    }
    case 'shell': {
      fields.push(el('p', 'warn-line small', `⚠ The command runs with your account’s full permissions every time the key is pressed (${platform === 'windows' ? 'PowerShell' : '/bin/sh'}). Only use commands you understand and trust.`));
      const area = textArea('action-command', catalog.limits.command, platform === 'windows' ? 'Start-Process notepad' : 'say hello', true);
      area.addEventListener('input', refreshSuggestedLabel);
      fields.push(field('Command', area));
      state.read = () => ({ command: area.value });
      state.suggest = () => {
        const word = area.value.trim().split(/\s+/)[0] ?? '';
        return word.split(/[\\/]/).pop() || entry.defaultLabel;
      };
      focus = area;
      break;
    }
    case 'peer': {
      const extra = peerActionFields(entry.defaultLabel, refreshSuggestedLabel); // v1.6
      fields.push(...extra.fields);
      Object.assign(state, { read: extra.read, suggest: extra.suggest });
      focus = extra.focus;
      break;
    }
    case 'snippet':
    case 'clip': {
      const extra = clipboardActionFields(entry.form, deck, refreshSuggestedLabel)!; // v1.4 T4
      fields.push(...extra.fields);
      Object.assign(state, { read: extra.read, suggest: extra.suggest, missing: extra.missing });
      focus = extra.focus;
      break;
    }
  }

  const label = textInput('action-label', catalog.limits.label);
  label.addEventListener('input', () => {
    state.labelEdited = label.value.trim().length > 0;
  });
  fields.push(field('Label', label, `Shown under the key on the phone (up to ${catalog.limits.label} characters).`));
  byId('action-fields').replaceChildren(...fields);
  actionForm = state;
  refreshSuggestedLabel();
  (focus ?? label).focus();
}

async function submitActionForm(): Promise<void> {
  const state = actionForm;
  const target = pickerTarget;
  if (!state || !target) return;
  const entry = state.entry;
  const params: ActionParams = { ...state.read() };
  const label = byId<HTMLInputElement>('action-label').value.trim();
  if (label) params.label = label;
  // Quick checks for a friendlier message; main checks everything again.
  if (entry.form === 'shortcut' && !params.keys) return setFormError('Click the box and press the shortcut first.');
  if (entry.form === 'text' && !params.text?.trim()) return setFormError('Enter the text to type.');
  if (entry.form === 'url' && !params.url?.trim()) return setFormError('Enter a web address.');
  if (entry.form === 'path' && !params.path) return setFormError('Choose a file or folder first.');
  if (entry.form === 'shell' && !params.command?.trim()) return setFormError('Enter a command.');
  const missing = state.missing?.(); // v1.4 T4 forms
  if (missing) return setFormError(missing);
  if (target.kind === 'step') {
    const problem = await multiStep.addStep({ entryId: entry.id, params });
    if (problem) return setFormError(problem);
    return closePicker();
  }
  const request: EditRequest = target.kind === 'change'
    ? { kind: 'setAction', keyId: target.keyId, entryId: entry.id, params }
    : target.kind === 'gesture'
      ? { kind: 'setSteps', keyId: target.keyId, gesture: target.gesture, steps: [{ entryId: entry.id, params }], delayMs: 0 }
      : { kind: 'addAction', pageId: target.pageId, entryId: entry.id, params, ...(target.slot === undefined ? {} : { slot: target.slot }) };
  const result = await edit(request, true);
  if (!result) return;
  if (!result.ok) {
    if (result.conflict) closePicker();
    else setFormError(result.message);
    return;
  }
  closePicker();
  if (target.kind === 'add' && target.slot === undefined && result.pageId && result.pageId !== target.pageId) toast('That page was full, so the key went on a new page.');
}

byId('action-form').addEventListener('submit', (event) => {
  event.preventDefault();
  void submitActionForm();
});
byId('action-form').addEventListener('keydown', (event) => {
  // Enter in a single-line field submits; in a text area it is a new line.
  if (event.key === 'Enter' && (event.target as HTMLElement).tagName === 'INPUT') {
    event.preventDefault();
    void submitActionForm();
  }
});
const backToActions = (): void => {
  actionForm = undefined;
  void showPickerTab('actions');
};
byId('action-back').addEventListener('click', backToActions);
byId('action-cancel').addEventListener('click', closePicker);

// ---- icon chooser ----

type SetIconRequest = Extract<EditRequest, { kind: 'setIcon' }>;
let iconKey: DeckKeyView | undefined;

function openIconChooser(key: DeckKeyView): void {
  iconKey = key;
  returnFocus = document.activeElement as HTMLElement | null;
  byId('icon-title').textContent = `Icon for “${key.label || key.id}”`;
  byId<HTMLInputElement>('icon-search').value = '';
  byId('icon-note').textContent = key.kind === 'app' || key.imageHash
    ? 'Choosing an icon replaces this key’s picture. Automatic brings the picture back.'
    : 'Automatic picks an icon from the key’s action.';
  const auto = byId('icon-auto');
  auto.classList.toggle('primary', !key.iconIsCustom);
  auto.setAttribute('aria-pressed', String(!key.iconIsCustom));
  byId('icon-chooser').hidden = false;
  renderIconGrid();
  byId<HTMLInputElement>('icon-search').focus();
}

function closeIconChooser(): void {
  byId('icon-chooser').hidden = true;
  iconKey = undefined;
  returnFocus?.focus();
}

function renderIconGrid(): void {
  const key = iconKey;
  if (!key) return;
  const query = byId<HTMLInputElement>('icon-search').value.trim().toLowerCase();
  const names = Object.keys(ICON_PATHS).filter((n) => n.includes(query));
  byId('icon-grid').replaceChildren(
    ...names.map((name) => {
      const selected = Boolean(key.iconIsCustom) && key.icon === name;
      const cell = el('button', selected ? 'icon-cell selected' : 'icon-cell');
      cell.type = 'button';
      cell.title = name;
      cell.setAttribute('role', 'option');
      cell.setAttribute('aria-selected', String(selected));
      cell.setAttribute('aria-label', name);
      const svg = iconSvg(name);
      if (svg) cell.append(svg);
      cell.append(el('span', 'icon-name', name));
      cell.addEventListener('click', () => void chooseIcon(name));
      return cell;
    }),
    ...(names.length === 0 ? [el('p', 'muted small', 'No icons match.')] : []),
  );
}

async function chooseIcon(name: string | null): Promise<void> {
  const key = iconKey;
  closeIconChooser();
  if (!key) return;
  if (name === null && !key.iconIsCustom) return;
  await edit({ kind: 'setIcon', keyId: key.id, icon: name as SetIconRequest['icon'] });
}

byId('icon-search').addEventListener('input', renderIconGrid);
byId('icon-close').addEventListener('click', closeIconChooser);
byId('icon-auto').addEventListener('click', () => void chooseIcon(null));
byId('icon-chooser').addEventListener('mousedown', (event) => {
  if (event.target === byId('icon-chooser')) closeIconChooser();
});

// =============================================================================================
// Touch strip tab
// =============================================================================================

let view: TabName = 'deck';
let strip: StripPreview | undefined;

const CONTROL_NAMES: Record<string, { name: string; icon: string }> = {
  brightness: { name: 'Brightness', icon: 'brightness' },
  volume: { name: 'Volume', icon: 'volume' },
  mute: { name: 'Mute', icon: 'mute' },
  playPause: { name: 'Play/Pause', icon: 'play-pause' },
  previous: { name: 'Previous', icon: 'previous' },
  next: { name: 'Next', icon: 'next' },
};

const SOURCE_TEXT: Record<StripPreview['source'], string> = {
  'profile-app': 'your buttons from profile.json',
  'built-in-app': 'built-in buttons for this app',
  'profile-items': 'your default buttons from profile.json',
  fallback: 'media buttons (no special buttons for this app)',
  disabled: 'the strip is off',
};

function syncPreviewHold(): void {
  void api.setStripPreview(view === 'strip' && document.visibilityState === 'visible');
}

/** Runs after app-tabs.ts switched panels (`#${view}-view`). */
function onViewChanged(next: TabName): void {
  view = next;
  closePopover();
  syncPreviewHold();
  if (next === 'strip') void loadStrip();
  if (next === 'deck') updateTabsFade();
}

async function loadStrip(): Promise<void> {
  strip = await api.getStrip();
  renderStripPreview();
}

/** Like the Touch Bar: a picture alone when there is one (the label is the tooltip), else the label. */
function stripChip(item: WireStripItem | NonNullable<StripPreview['message']['escape']>, withLabel = false): HTMLElement {
  const chip = el('span', `chip ${item.kind}`);
  chip.title = item.label;
  const img = 'image' in item && item.image ? keyImages.get(item.image) : undefined;
  if ('image' in item && item.image && !img) requestKeyImages([item.image]);
  const icon = iconSvg(item.icon);
  if (img) {
    const node = el('img');
    node.src = img;
    node.alt = '';
    chip.append(node);
  } else if (icon) chip.append(icon);
  else if (item.glyph) chip.append(el('span', 'glyph', item.glyph));
  if (!img && !icon && !item.glyph) chip.classList.add('text-only');
  if (item.kind === 'slider') {
    const level = el('span', 'level');
    const fill = el('span');
    fill.style.width = `${Math.round(item.value * 100)}%`;
    level.append(fill);
    chip.append(level);
  } else if (item.kind === 'scrubber') {
    chip.append(el('span', 'glyphs', item.items.slice(0, 5).map((e) => e.glyph ?? '').join('')));
  } else if (!(img || icon || item.glyph) || withLabel) {
    chip.append(el('span', undefined, item.label));
  }
  if (item.kind === 'button' && 'background' in item && item.background) {
    const accent = el('span', 'accent');
    accent.style.background = item.background;
    chip.append(accent);
  }
  return chip;
}

function renderStripPreview(): void {
  const bar = byId('strip-preview');
  const appLabel = byId('strip-app');
  const status = byId('strip-status');
  if (!strip) {
    bar.replaceChildren(el('span', 'empty-strip', 'MobiDeck is not running.'));
    appLabel.replaceChildren();
    appLabel.title = '';
    status.textContent = '';
    return;
  }
  const { message } = strip;
  const app = message.app;
  const appImg = app?.image ? keyImages.get(app.image) : undefined;
  if (app?.image && !appImg) requestKeyImages([app.image]);
  const appParts: Node[] = [];
  if (appImg) {
    const img = el('img');
    img.src = appImg;
    img.alt = '';
    appParts.push(img);
  }
  const appText = app ? `${app.name} — ${SOURCE_TEXT[strip.source]}` : `No app detected yet — ${SOURCE_TEXT[strip.source]}`;
  appParts.push(el('span', 'strip-app-text', appText));
  appLabel.replaceChildren(...appParts);
  appLabel.title = appText;

  if (strip.source === 'disabled') {
    bar.replaceChildren(el('span', 'empty-strip', 'The Touch strip is off: phones show no strip.'));
  } else {
    const parts: HTMLElement[] = [];
    if (message.escape) parts.push(stripChip(message.escape, true));
    if (message.functionKeys) {
      const fn = el('span', 'chip button');
      fn.title = 'Function keys';
      fn.append(iconSvg('fn')!);
      parts.push(fn);
    }
    const appRegion = el('span', 'region app');
    appRegion.append(...message.items.map((item) => stripChip(item)));
    const controls = el('span', 'region controls');
    controls.append(...message.controls.map((item) => stripChip(item)));
    parts.push(el('span', 'divider'), appRegion, el('span', 'divider'), controls);
    bar.replaceChildren(...parts);
  }
  status.textContent = strip.watching
    ? 'Follows the app in front on this computer. Switch to another app to see its strip (MobiDeck’s own window is ignored).'
    : 'Follows the app in front while a phone is connected or this tab is open.';
}

function renderStripSettings(): void {
  const settings: StripSettingsView | undefined = deck?.strip;
  for (const id of ['strip-enabled', 'strip-escape', 'strip-fn']) byId<HTMLInputElement>(id).disabled = !settings || busy;
  byId('strip-error').hidden = deck !== undefined;
  byId('strip-error-text').textContent = deck ? '' : byId('deck-error-text').textContent ?? '';
  const list = byId('strip-controls');
  if (!settings) {
    list.replaceChildren();
    return;
  }
  byId<HTMLInputElement>('strip-enabled').checked = settings.enabled;
  byId<HTMLInputElement>('strip-escape').checked = settings.escape;
  byId<HTMLInputElement>('strip-fn').checked = settings.functionKeys;
  for (const id of ['strip-escape', 'strip-fn']) byId<HTMLInputElement>(id).disabled = !settings.enabled;

  const enabled = settings.controls;
  const ordered = [...enabled, ...settings.allControls.filter((c) => !enabled.includes(c))];
  list.replaceChildren(
    ...ordered.map((control) => {
      const on = enabled.includes(control);
      const index = enabled.indexOf(control);
      const meta = CONTROL_NAMES[control] ?? { name: control, icon: '' };
      const li = el('li', on ? 'on' : 'off');
      const label = el('label', 'check');
      const box = el('input');
      box.type = 'checkbox';
      box.checked = on;
      box.disabled = !settings.enabled;
      box.addEventListener('change', () => {
        const next = on ? enabled.filter((c) => c !== control) : [...enabled, control];
        void edit({ kind: 'setStrip', controls: next }).then(renderStripSettings);
      });
      label.append(box);
      const icon = iconSvg(meta.icon);
      if (icon) label.append(icon);
      label.append(el('span', 'name', meta.name));
      const move = (delta: number, text: string, title: string): HTMLButtonElement => {
        const b = el('button', undefined, text);
        b.type = 'button';
        b.title = title;
        b.setAttribute('aria-label', `${title}: ${meta.name}`);
        const target = index + delta;
        b.disabled = !on || !settings.enabled || target < 0 || target >= enabled.length;
        b.addEventListener('click', () => {
          const next = [...enabled];
          [next[index], next[target]] = [next[target]!, next[index]!];
          void edit({ kind: 'setStrip', controls: next }).then(renderStripSettings);
        });
        return b;
      };
      li.append(label, move(-1, '↑', 'Move left'), move(1, '↓', 'Move right'));
      return li;
    }),
  );
}

for (const [id, field] of [
  ['strip-enabled', 'enabled'],
  ['strip-escape', 'escape'],
  ['strip-fn', 'functionKeys'],
] as const) {
  byId<HTMLInputElement>(id).addEventListener('change', (event) => {
    void edit({ kind: 'setStrip', [field]: (event.target as HTMLInputElement).checked }).then(renderStripSettings);
  });
}

byId('strip-open-profile').addEventListener('click', () => void api.openProfile());
document.addEventListener('visibilitychange', syncPreviewHold);
api.onStripChanged(() => {
  if (view === 'strip') void loadStrip();
});
renderStripSettings();
initFolders({
  deck: () => deck,
  page: currentPage,
  edit: (request) => edit(request),
  ask,
  toast,
  showPage: (pageId) => {
    currentPageId = pageId;
    closePopover();
    renderDeck();
  },
  listApps: () => ensureApps(),
  icon: (name) => iconSvg(name),
});

// ---- v1.4 (T2): multi-step editor and hold / double-tap ----

const multiStep = createMultiStepEditor({
  api,
  deck: () => deck,
  catalog: ensureActionCatalog,
  edit,
  toast,
  openStepPicker: () => void openPicker({ kind: 'step' }, 'actions'),
  openGesturePicker: (key, gesture) => void openPicker({ kind: 'gesture', keyId: key.id, label: key.label || key.id, gesture }, 'actions'),
});

// v1.4 (T4): clipboard history switch and snippet library (app/renderer/clipboard.ts).
initClipboardPanel({ api, getDeck: () => deck, edit, toast });

// The window's top-level tabs (app-tabs.ts). Last, so everything they call exists.
const appTabs = initAppTabs({
  isMac: navigator.userAgent.includes('Macintosh'),
  icon: (name) => iconSvg(name),
  onChange: onViewChanged,
  blocked: () => !byId('popover').hidden || [...document.querySelectorAll<HTMLElement>('.overlay')].some((o) => !o.hidden),
});
