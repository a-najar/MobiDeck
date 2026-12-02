// v1.6: the Transfer tab's "Send to another computer" card (target picker, drop zone, clipboard button,
// transfers list) and "Receive from other computers" card (two switches and the download folder),
// plus the target field of the "Send clipboard to… / Send files to…" key forms.
// Data comes from `window.mobideckRelay` (preload.cts). Every name shown (computers, files) is
// user data: it goes into textContent only, never HTML.

import type { ActionParams } from '../model.ts';
import type { RelayApi, RelayView, TransferRow } from '../relay-model.ts';

declare global {
  interface Window {
    mobideckRelay: RelayApi;
  }
}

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

const isMac = navigator.userAgent.includes('Macintosh');
const REVEAL = isMac ? 'Show in Finder' : 'Show in Explorer';

let view: RelayView | undefined;
let messageTimer: ReturnType<typeof setTimeout> | undefined;

function say(text: string, error = false): void {
  const message = byId('relay-message');
  message.textContent = text;
  message.classList.toggle('form-error', error);
  message.hidden = false;
  if (messageTimer !== undefined) clearTimeout(messageTimer);
  messageTimer = setTimeout(() => (message.hidden = true), 6000);
}

/** The selected target: a peer id ("other" is never shown here: the list names every computer). */
function target(): string | undefined {
  const select = byId<HTMLSelectElement>('relay-peer');
  return select.disabled || !select.value ? undefined : select.value;
}

function renderPeers(current: RelayView): void {
  const select = byId<HTMLSelectElement>('relay-peer');
  const previous = select.value;
  select.replaceChildren(...current.peers.map((p) => Object.assign(el('option', undefined, p.name), { value: p.id })));
  const none = current.peers.length === 0;
  if (none) select.append(Object.assign(el('option', undefined, 'No other computer connected'), { value: '' }));
  select.disabled = none;
  if (current.peers.some((p) => p.id === previous)) select.value = previous;
  const blocked = byId('relay-blocked');
  blocked.textContent = current.sendBlocked ?? '';
  blocked.hidden = !current.sendBlocked;
  const drop = byId('relay-drop');
  drop.classList.toggle('disabled', none);
  drop.setAttribute('aria-disabled', String(none));
  byId<HTMLButtonElement>('relay-clip').disabled = none;
}

function transferItem(row: TransferRow): HTMLElement {
  const li = el('li', `relay-transfer ${row.tone}`);
  const head = el('div', 'relay-transfer-head');
  head.append(el('span', 'relay-dir', row.direction === 'send' ? '↑' : '↓'), el('span', 'relay-name', row.name));
  head.title = row.name;
  const meta = el('div', 'muted small relay-meta', `${row.peer} · ${row.size}`);
  meta.title = meta.textContent ?? '';
  const bar = el('div', 'relay-bar');
  const fill = el('div', 'relay-bar-fill');
  fill.style.width = `${row.percent}%`;
  bar.append(fill);
  bar.setAttribute('role', 'progressbar');
  bar.setAttribute('aria-valuenow', String(row.percent));
  bar.setAttribute('aria-valuemin', '0');
  bar.setAttribute('aria-valuemax', '100');
  const foot = el('div', 'relay-transfer-foot');
  foot.append(el('span', 'small relay-status', row.status));
  if (row.canCancel) {
    const cancel = el('button', 'btn ghost', 'Cancel');
    cancel.type = 'button';
    cancel.addEventListener('click', () => void window.mobideckRelay.cancel(row.id));
    foot.append(cancel);
  }
  if (row.canReveal) {
    const reveal = el('button', 'btn ghost', REVEAL);
    reveal.type = 'button';
    reveal.addEventListener('click', () => void window.mobideckRelay.reveal(row.id));
    foot.append(reveal);
  }
  li.append(head, meta);
  if (row.active || row.tone !== 'ok') li.append(bar);
  li.append(foot);
  return li;
}

function renderReceive(current: RelayView): void {
  byId<HTMLInputElement>('relay-recv-files').checked = current.receive.receiveFiles;
  byId<HTMLInputElement>('relay-recv-clip').checked = current.receive.receiveClipboard;
  const dir = byId('relay-dir');
  dir.textContent = current.receive.downloadDir;
  dir.title = current.receive.downloadDir;
}

function render(next: RelayView | undefined): void {
  view = next;
  byId('relay-card').hidden = next === undefined;
  byId('relay-receive-card').hidden = next === undefined;
  if (!next) return;
  renderPeers(next);
  const list = byId('relay-transfers');
  list.replaceChildren(...next.transfers.slice(0, 20).map(transferItem));
  list.hidden = next.transfers.length === 0;
  renderReceive(next);
}

async function sendDropped(files: FileList): Promise<void> {
  const to = target();
  if (!to) return say(view?.sendBlocked ?? 'Choose a computer first.', true);
  const paths = [...files].map((f) => window.mobideckRelay.pathForFile(f)).filter((p) => p.length > 0);
  if (paths.length === 0) return say('Those items can’t be sent (drop files or folders from Finder or Explorer).', true);
  const result = await window.mobideckRelay.sendPaths(paths, to);
  say(result.ok ? (result.message ?? 'Sending…') : result.message, !result.ok);
}

async function pickAndSend(): Promise<void> {
  const to = target();
  if (!to) return say(view?.sendBlocked ?? 'Choose a computer first.', true);
  const result = await window.mobideckRelay.pickAndSend(to);
  if (!result.ok) say(result.message, true);
  else if (result.message) say(result.message);
}

export function initRelay(): void {
  const api = window.mobideckRelay;
  api.onChange(render);
  void api.get().then(render);

  // Anything dropped outside the zone is ignored (never opened or navigated to).
  for (const type of ['dragover', 'drop'] as const) document.addEventListener(type, (event) => event.preventDefault());

  const drop = byId('relay-drop');
  drop.addEventListener('dragenter', (event) => {
    event.preventDefault();
    drop.classList.add('over');
  });
  drop.addEventListener('dragover', (event) => {
    event.preventDefault();
    if (event.dataTransfer) event.dataTransfer.dropEffect = target() ? 'copy' : 'none';
  });
  drop.addEventListener('dragleave', () => drop.classList.remove('over'));
  drop.addEventListener('drop', (event) => {
    event.preventDefault();
    drop.classList.remove('over');
    if (event.dataTransfer?.files.length) void sendDropped(event.dataTransfer.files);
  });
  drop.addEventListener('click', () => void pickAndSend());
  drop.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      void pickAndSend();
    }
  });
  byId('relay-clip').addEventListener('click', () => {
    const to = target();
    if (!to) return say(view?.sendBlocked ?? 'Choose a computer first.', true);
    void api.sendClipboard(to).then((result) => say(result.ok ? (result.message ?? 'Sending…') : result.message, !result.ok));
  });

  const saveReceive = (): void => {
    void api
      .setReceive({ receiveFiles: byId<HTMLInputElement>('relay-recv-files').checked, receiveClipboard: byId<HTMLInputElement>('relay-recv-clip').checked })
      .then(render);
  };
  byId('relay-recv-files').addEventListener('change', saveReceive);
  byId('relay-recv-clip').addEventListener('change', saveReceive);
  byId('relay-dir-change').addEventListener('click', () => void api.changeDownloadDir().then(render));
}

// ---- the key form's target field ("Send clipboard to…", "Send files to…") ----

export interface PeerActionFields {
  fields: HTMLElement[];
  read(): ActionParams;
  suggest(): string;
  focus: HTMLElement;
}

function formField(labelText: string, control: HTMLElement, help?: string): HTMLElement {
  const wrap = el('div', 'field');
  const label = el('label', 'field-label', labelText);
  label.htmlFor = control.id;
  wrap.append(label, control);
  if (help) wrap.append(el('p', 'muted small', help));
  return wrap;
}

export function peerActionFields(defaultLabel: string, onChange: () => void): PeerActionFields {
  const select = el('select', 'search');
  select.id = 'action-peer';
  select.append(Object.assign(el('option', undefined, 'Other computer (whichever one the phone is connected to)'), { value: 'other' }));
  const fill = (current: RelayView | undefined): void => {
    for (const peer of current?.peers ?? []) select.append(Object.assign(el('option', undefined, peer.name), { value: peer.id }));
  };
  fill(view);
  if (!view) void window.mobideckRelay.get().then(fill);
  select.addEventListener('change', onChange);
  const help = 'Goes through your phone, so both computers must be connected to it. “Other computer” works when the phone is connected to exactly one other.';
  return {
    fields: [formField('Send to', select, help)],
    read: () => ({ peer: select.value }),
    suggest: () => {
      if (select.value === 'other') return defaultLabel;
      const name = select.selectedOptions[0]?.textContent ?? '';
      return `${defaultLabel.split(' ')[0]} → ${name}`;
    },
    focus: select,
  };
}
