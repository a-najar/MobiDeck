// v1.4 (track T2): the multi-step editor and the "Hold and double-tap" dialog.
//
// Like the rest of the window, this never builds an action. The step list holds what main
// described (`describeStep` / `loadSteps`) plus the small request that produced each row
// (`{ keep }`, `{ entryId, params }`, `{ appPath }` or `{ delay }`); main rebuilds and validates
// everything when the list is saved (`setSteps` / `addSteps`). All text goes in via textContent.

import type {
  ActionCatalogView,
  ActionSummary,
  ApplyResponse,
  DeckKeyView,
  DeckView,
  EditRequest,
  KeyGestureSlot,
  MobiDeckApi,
  StepRequest,
  StepView,
} from '../model.ts';
import { iconPaths } from './icons.ts';

export type ExtraGesture = 'hold' | 'double';

export interface MultiStepDeps {
  api: MobiDeckApi;
  deck(): DeckView | undefined;
  catalog(): Promise<ActionCatalogView | undefined>;
  edit(request: EditRequest, quiet?: boolean): Promise<ApplyResponse | undefined>;
  toast(message: string, tone?: 'info' | 'error'): void;
  /** Opens the action picker; what is chosen comes back through `addStep`. */
  openStepPicker(): void;
  /** Opens the action picker to set a key's hold / double-tap to a single action. */
  openGesturePicker(key: DeckKeyView, gesture: ExtraGesture): void;
}

export interface MultiStepEditor {
  openForKey(key: DeckKeyView, gesture: KeyGestureSlot): Promise<void>;
  openForNewKey(pageId: string, slot?: number): Promise<void>;
  /** A step chosen in the picker: undefined when added, else the reason it can't be a step. */
  addStep(step: StepRequest): Promise<string | undefined>;
  openGestures(key: DeckKeyView): void;
  /** Call after the deck re-rendered, so an open gestures dialog shows the new state. */
  onDeckChanged(): void;
}

export const GESTURE_NAMES: Readonly<Record<KeyGestureSlot, string>> = { tap: 'Tap', hold: 'Hold', double: 'Double-tap' };

/** Fallback limits until the catalogue is loaded (main checks the real ones anyway). */
const DEFAULT_LIMITS = { maxSteps: 20, maxDelayMs: 10_000, maxStepDelayMs: 10_000, maxTotalDelayMs: 60_000, defaultDelayMs: 100 };

interface DraftStep {
  request: StepRequest;
  view: StepView;
}

type Target = { kind: 'key'; keyId: string; gesture: KeyGestureSlot; label: string } | { kind: 'new'; pageId: string; slot?: number };

const SVG_NS = 'http://www.w3.org/2000/svg';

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

function iconBox(name: string | undefined): HTMLElement {
  const box = el('span', 'action-icon');
  const paths = iconPaths(name);
  if (!paths) return box;
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', 'icon-svg');
  svg.setAttribute('aria-hidden', 'true');
  for (const d of paths) {
    const path = document.createElementNS(SVG_NS, 'path');
    path.setAttribute('d', d);
    svg.append(path);
  }
  box.append(svg);
  return box;
}

function button(label: string, onClick: () => void, cls = 'btn', ariaLabel?: string): HTMLButtonElement {
  const b = el('button', cls, label);
  b.type = 'button';
  if (ariaLabel) b.setAttribute('aria-label', ariaLabel);
  b.addEventListener('click', onClick);
  return b;
}

/** "Shortcut · ⌘C". */
export function summaryText(summary: ActionSummary | undefined): string {
  if (!summary) return '';
  return summary.detail ? `${summary.title} · ${summary.detail}` : summary.title;
}

/** Sum of every pause the list would make (same rule as the companion's validator). */
export function totalPauseMs(steps: readonly StepView[], delayMs: number): number {
  if (steps.length <= 1) return 0;
  return delayMs * (steps.length - 1) + steps.reduce((sum, s) => sum + (s.kind === 'delay' ? s.ms : 0), 0);
}

/** Moves item `from` by `delta` places; returns a new array (unchanged when out of range). */
export function moved<T>(items: readonly T[], from: number, delta: number): T[] {
  const to = from + delta;
  if (from < 0 || from >= items.length || to < 0 || to >= items.length) return [...items];
  const copy = [...items];
  const [item] = copy.splice(from, 1);
  copy.splice(to, 0, item as T);
  return copy;
}

export function createMultiStepEditor(deps: MultiStepDeps): MultiStepEditor {
  let target: Target | undefined;
  let steps: DraftStep[] = [];
  let limits = DEFAULT_LIMITS;
  let gestureKeyId: string | undefined;
  let busy = false;

  const dialog = byId('steps-editor');
  const list = byId<HTMLOListElement>('steps-list');
  const delayInput = byId<HTMLInputElement>('steps-delay');
  const labelInput = byId<HTMLInputElement>('steps-label');

  function setError(message: string | undefined): void {
    const node = byId('steps-error');
    node.textContent = message ?? '';
    node.hidden = !message;
  }

  function delayMs(): number {
    const value = Number(delayInput.value);
    return Number.isFinite(value) ? Math.round(value) : NaN;
  }

  function renderTotal(): void {
    const node = byId('steps-total');
    const total = totalPauseMs(steps.map((s) => s.view), delayMs() || 0);
    node.textContent = steps.length > 1 ? `Pauses add up to ${(total / 1000).toFixed(1)} s (at most ${limits.maxTotalDelayMs / 1000} s).` : '';
    node.classList.toggle('form-error', total > limits.maxTotalDelayMs);
    node.classList.toggle('muted', total <= limits.maxTotalDelayMs);
  }

  function renderList(focusIndex?: number, focusSelector?: string): void {
    const rows = steps.map((step, index) => {
      const li = el('li', step.view.kind === 'delay' ? 'step-row pause' : 'step-row');
      li.append(el('span', 'step-number', String(index + 1)));
      if (step.view.kind === 'delay') {
        li.append(iconBox('timer'));
        const wrap = el('label', 'step-text');
        wrap.append(el('span', 'step-title', 'Pause'));
        const ms = el('input', 'search step-ms');
        ms.type = 'number';
        ms.min = '0';
        ms.max = String(limits.maxStepDelayMs);
        ms.step = '50';
        ms.value = String(step.view.ms);
        ms.setAttribute('aria-label', `Pause ${index + 1} in milliseconds`);
        ms.addEventListener('input', () => {
          const value = Math.round(Number(ms.value));
          const valid = Number.isFinite(value) && value >= 0 && value <= limits.maxStepDelayMs;
          ms.classList.toggle('invalid', !valid);
          if (!valid) return;
          steps[index] = { request: { delay: value }, view: { kind: 'delay', ms: value } };
          renderTotal();
        });
        wrap.append(ms, el('span', 'muted small', 'ms'));
        li.append(wrap);
      } else {
        li.append(iconBox(step.view.icon));
        const text = el('span', 'step-text');
        text.append(el('span', 'step-title', step.view.title));
        if (step.view.detail) text.append(el('span', 'step-detail muted small', step.view.detail));
        li.append(text);
      }
      const tools = el('span', 'step-tools');
      const up = button('↑', () => move(index, -1), 'btn icon', `Move step ${index + 1} up`);
      up.dataset['role'] = 'up';
      up.disabled = index === 0;
      const down = button('↓', () => move(index, 1), 'btn icon', `Move step ${index + 1} down`);
      down.dataset['role'] = 'down';
      down.disabled = index === steps.length - 1;
      const remove = button('✕', () => removeStep(index), 'btn icon', `Delete step ${index + 1}`);
      remove.dataset['role'] = 'remove';
      tools.append(up, down, remove);
      li.append(tools);
      return li;
    });
    list.replaceChildren(...rows);
    byId('steps-empty').hidden = steps.length > 0;
    const full = steps.length >= limits.maxSteps;
    byId<HTMLButtonElement>('steps-add').disabled = full;
    byId<HTMLButtonElement>('steps-add-pause').disabled = full;
    renderTotal();
    if (focusIndex !== undefined) {
      const row = list.children[Math.min(focusIndex, steps.length - 1)] as HTMLElement | undefined;
      const wanted = row?.querySelector<HTMLButtonElement>(focusSelector ?? 'button:not(:disabled)');
      (wanted && !wanted.disabled ? wanted : row?.querySelector<HTMLButtonElement>('button:not(:disabled)'))?.focus();
    }
  }

  function move(index: number, delta: number): void {
    steps = moved(steps, index, delta);
    setError(undefined);
    renderList(index + delta, `[data-role="${delta < 0 ? 'up' : 'down'}"]`);
  }

  function removeStep(index: number): void {
    steps.splice(index, 1);
    setError(undefined);
    renderList(steps.length > 0 ? index : undefined);
    if (steps.length === 0) byId('steps-add').focus();
  }

  async function open(next: Target, title: string, loaded: DraftStep[], delay: number, label: string | undefined): Promise<void> {
    const catalog = await deps.catalog();
    limits = catalog?.multiStep ?? DEFAULT_LIMITS;
    target = next;
    steps = loaded;
    byId('steps-title').textContent = title;
    byId('steps-hint').textContent = next.kind === 'key' && next.gesture !== 'tap'
      ? `Runs when the key is ${next.gesture === 'hold' ? 'held for half a second' : 'tapped twice quickly'} on the phone. One step is a plain action; more run one after another.`
      : 'Runs the steps one after another, top to bottom. Use the arrows to reorder.';
    delayInput.max = String(limits.maxDelayMs);
    delayInput.value = String(delay);
    const showLabel = label !== undefined;
    byId('steps-label-field').hidden = !showLabel;
    labelInput.value = label ?? '';
    labelInput.maxLength = deps.deck()?.limits.maxLabel ?? 24;
    setError(undefined);
    renderList();
    dialog.hidden = false;
    (steps.length === 0 ? byId('steps-add') : delayInput).focus();
  }

  async function openForKey(key: DeckKeyView, gesture: KeyGestureSlot): Promise<void> {
    const result = await deps.api.loadSteps(key.id, gesture);
    if (!result.ok) return deps.toast(result.message, 'error');
    const { view } = result;
    const loaded = view.steps.map((step, index): DraftStep => ({ request: { keep: index }, view: step }));
    const name = key.label || key.id;
    const title = gesture === 'tap' ? `Steps of “${name}”` : `${GESTURE_NAMES[gesture]} on “${name}”`;
    await open({ kind: 'key', keyId: key.id, gesture, label: name }, title, loaded, view.delayMs, gesture === 'tap' ? view.label : undefined);
  }

  async function openForNewKey(pageId: string, slot?: number): Promise<void> {
    const catalog = await deps.catalog();
    await open({ kind: 'new', pageId, ...(slot === undefined ? {} : { slot }) }, 'New multi-step key', [], catalog?.multiStep.defaultDelayMs ?? DEFAULT_LIMITS.defaultDelayMs, 'Steps');
  }

  function close(): void {
    dialog.hidden = true;
    target = undefined;
    steps = [];
    setError(undefined);
    if (!byId('gestures').hidden) renderGestures();
  }

  async function addStep(step: StepRequest): Promise<string | undefined> {
    if (!target) return 'The steps editor is closed.';
    if (steps.length >= limits.maxSteps) return `A key can have at most ${limits.maxSteps} steps.`;
    const described = await deps.api.describeStep(step);
    if (!described.ok) return described.message;
    steps.push({ request: step, view: described.step });
    setError(undefined);
    renderList();
    return undefined;
  }

  async function save(): Promise<void> {
    if (!target || busy) return;
    const delay = delayMs();
    if (!Number.isInteger(delay) || delay < 0 || delay > limits.maxDelayMs) return setError(`The pause between steps must be 0–${limits.maxDelayMs} ms.`);
    if (steps.length === 0) return setError('Add at least one step.');
    if (!steps.some((s) => s.view.kind === 'action')) return setError('Add at least one step that does something (not only pauses).');
    if (totalPauseMs(steps.map((s) => s.view), delay) > limits.maxTotalDelayMs) return setError(`All pauses together can be at most ${limits.maxTotalDelayMs / 1000} s.`);
    if (list.querySelector('.invalid')) return setError(`Each pause must be 0–${limits.maxStepDelayMs} ms.`);
    const requests = steps.map((s) => s.request);
    const label = labelInput.value.trim();
    const request: EditRequest = target.kind === 'key'
      ? { kind: 'setSteps', keyId: target.keyId, gesture: target.gesture, steps: requests, delayMs: delay, ...(target.gesture === 'tap' ? { label } : {}) }
      : { kind: 'addSteps', pageId: target.pageId, steps: requests, delayMs: delay, label: label || 'Steps', ...(target.slot === undefined ? {} : { slot: target.slot }) };
    busy = true;
    try {
      const result = await deps.edit(request, true);
      if (!result) return;
      if (!result.ok) {
        if (result.conflict) close();
        else setError(result.message);
        return;
      }
      const saved = target;
      close();
      if (saved.kind === 'key' && saved.gesture !== 'tap') deps.toast(`${GESTURE_NAMES[saved.gesture]} action saved.`);
    } finally {
      busy = false;
    }
  }

  // ---- gestures dialog ----

  function gestureKey(): DeckKeyView | undefined {
    return deps.deck()?.pages.flatMap((p) => p.keys).find((k) => k.id === gestureKeyId);
  }

  function renderGestures(): void {
    const key = gestureKey();
    if (!key) {
      byId('gestures').hidden = true;
      gestureKeyId = undefined;
      return;
    }
    byId('gestures-title').textContent = `Hold and double-tap · “${key.label || key.id}”`;
    const rows = (['hold', 'double'] as const).map((gesture) => {
      const summary = gesture === 'hold' ? key.holdAction : key.doubleAction;
      const row = el('section', 'gesture-row');
      row.dataset['gesture'] = gesture;
      const head = el('div', 'gesture-head');
      head.append(iconBox(summary?.icon ?? (gesture === 'hold' ? 'timer' : 'grid')));
      const text = el('div', 'step-text');
      text.append(el('span', 'step-title', GESTURE_NAMES[gesture]));
      text.append(el('span', summary ? 'step-detail' : 'step-detail muted', summary ? summaryText(summary) : gesture === 'hold' ? 'Nothing: holding the key is a normal tap.' : 'Nothing: the phone sends every tap right away.'));
      head.append(text);
      const tools = el('div', 'button-row');
      tools.append(
        button(summary ? 'Change…' : 'Choose action…', () => deps.openGesturePicker(key, gesture)),
        button('Steps…', () => void openForKey(key, gesture)),
      );
      if (summary) {
        tools.append(button('Remove', () => void deps.edit({ kind: 'clearGestureAction', keyId: key.id, gesture }).then(renderGestures), 'btn danger'));
      }
      row.append(head, tools);
      return row;
    });
    byId('gestures-rows').replaceChildren(...rows);
  }

  function openGestures(key: DeckKeyView): void {
    gestureKeyId = key.id;
    renderGestures();
    byId('gestures').hidden = false;
    byId('gestures-rows').querySelector<HTMLButtonElement>('button')?.focus();
  }

  function closeGestures(): void {
    byId('gestures').hidden = true;
    gestureKeyId = undefined;
  }

  // ---- wiring ----

  byId('steps-form').addEventListener('submit', (event) => {
    event.preventDefault();
    void save();
  });
  byId('steps-add').addEventListener('click', () => {
    setError(undefined);
    deps.openStepPicker();
  });
  byId('steps-add-pause').addEventListener('click', () => {
    const ms = Math.min(500, limits.maxStepDelayMs);
    steps.push({ request: { delay: ms }, view: { kind: 'delay', ms } });
    renderList();
    (list.lastElementChild?.querySelector('.step-ms') as HTMLInputElement | null)?.focus();
  });
  delayInput.addEventListener('input', renderTotal);
  byId('steps-cancel').addEventListener('click', close);
  byId('steps-close').addEventListener('click', close);
  byId('gestures-close').addEventListener('click', closeGestures);
  for (const id of ['steps-editor', 'gestures']) {
    byId(id).addEventListener('mousedown', (event) => {
      if (event.target !== byId(id)) return;
      if (id === 'steps-editor') close();
      else closeGestures();
    });
  }
  // Escape closes the top-most of our dialogs, unless a dialog opened over them (the picker, the
  // text prompt, the icon chooser) has it. Capture phase: runs before the window's own handler.
  document.addEventListener(
    'keydown',
    (event) => {
      if (event.key !== 'Escape') return;
      if (['picker', 'prompt', 'icon-chooser'].some((id) => !byId(id).hidden)) return;
      if (!dialog.hidden) close();
      else if (!byId('gestures').hidden) closeGestures();
      else return;
      event.stopPropagation();
    },
    { capture: true },
  );

  return {
    openForKey,
    openForNewKey,
    addStep,
    openGestures,
    onDeckChanged: () => {
      if (!byId('gestures').hidden) renderGestures();
    },
  };
}
