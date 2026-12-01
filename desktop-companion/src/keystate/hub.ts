// v1.4 key state: the one place every provider (live keys, toggles, meeting controls — track T1;
// clipboard previews — track T4) writes key overrides to, and the server reads them from.
// Shared infrastructure, implemented here so the tracks only add providers.
//
// - `set` replaces each listed key's override as a whole (PROTOCOL.md "Replacement rule"); an
//   entry with only `id` clears it.
// - Broadcasts are coalesced to at most one message per `minIntervalMs` (10/s by default): latest
//   wins per key, so a fast provider can't flood the phones.
// - Override images (now-playing artwork) are held here so `getImage` can serve them for as long
//   as the override that references them is current.

import { MAX_KEY_STATES_PER_MESSAGE, MAX_KEY_STATE_MESSAGES_PER_SECOND, normaliseKeyState } from '../protocol.ts';
import type { KeyStateMessage, WireKeyState } from '../protocol.ts';

export interface KeyStateUpdate extends WireKeyState {
  /** PNG bytes for `image` (whose hash is `image`), when the provider has a picture to serve. */
  imageBytes?: Buffer;
}

export type KeyStateListener = (message: KeyStateMessage) => void;

export interface KeyStateHub {
  /** Replaces the override of each listed key (an entry with only `id` clears it). */
  set(updates: readonly KeyStateUpdate[]): void;
  /** Clears every override (e.g. a provider stopped); phones get the change like any other. */
  clearAll(): void;
  /** Current overrides, optionally only for `keyIds` (the keys of the current layout). */
  snapshot(keyIds?: ReadonlySet<string>): WireKeyState[];
  /** The `replace: true` messages to send after a layout (empty when there are no overrides). */
  snapshotMessages(keyIds?: ReadonlySet<string>): KeyStateMessage[];
  /** Bytes of an image referenced by a current override. */
  imageBytes(hash: string): Buffer | undefined;
  subscribe(listener: KeyStateListener): () => void;
  close(): void;
}

export interface KeyStateHubOptions {
  minIntervalMs?: number;
  now?: () => number;
  setTimer?: (fn: () => void, ms: number) => { cancel(): void };
}

const defaultTimer = (fn: () => void, ms: number): { cancel(): void } => {
  const t = setTimeout(fn, ms);
  t.unref?.();
  return { cancel: () => clearTimeout(t) };
};

function isEmptyOverride(state: WireKeyState): boolean {
  return Object.keys(state).length === 1;
}

function chunk<T>(items: readonly T[], size: number): T[][] {
  const out: T[][] = [];
  for (let i = 0; i < items.length; i += size) out.push(items.slice(i, i + size));
  return out;
}

export function createKeyStateHub(options: KeyStateHubOptions = {}): KeyStateHub {
  const minIntervalMs = options.minIntervalMs ?? 1000 / MAX_KEY_STATE_MESSAGES_PER_SECOND;
  const now = options.now ?? Date.now;
  const setTimer = options.setTimer ?? defaultTimer;

  const states = new Map<string, WireKeyState>();
  const images = new Map<string, Buffer>();
  const pending = new Map<string, WireKeyState>();
  const listeners = new Set<KeyStateListener>();
  let lastFlushAt = Number.NEGATIVE_INFINITY;
  let timer: { cancel(): void } | undefined;

  const pruneImages = (): void => {
    const used = new Set([...states.values()].map((s) => s.image).filter((h): h is string => h !== undefined));
    for (const hash of images.keys()) if (!used.has(hash)) images.delete(hash);
  };

  const flush = (): void => {
    timer = undefined;
    if (pending.size === 0) return;
    lastFlushAt = now();
    const entries = [...pending.values()];
    pending.clear();
    for (const keys of chunk(entries, MAX_KEY_STATES_PER_MESSAGE)) {
      const message: KeyStateMessage = { type: 'keyState', keys };
      for (const listener of listeners) listener(message);
    }
  };

  const schedule = (): void => {
    if (timer) return;
    const wait = lastFlushAt + minIntervalMs - now();
    if (wait <= 0) flush();
    else timer = setTimer(flush, wait);
  };

  return {
    set(updates) {
      for (const update of updates) {
        const { imageBytes, ...wire } = update;
        const state = normaliseKeyState(wire);
        if (isEmptyOverride(state)) states.delete(state.id);
        else states.set(state.id, state);
        if (imageBytes && state.image) images.set(state.image, imageBytes);
        pending.set(state.id, state);
      }
      pruneImages();
      schedule();
    },
    clearAll() {
      for (const id of states.keys()) pending.set(id, { id });
      states.clear();
      images.clear();
      schedule();
    },
    snapshot(keyIds) {
      return [...states.values()].filter((s) => keyIds === undefined || keyIds.has(s.id));
    },
    snapshotMessages(keyIds) {
      const all = this.snapshot(keyIds);
      if (all.length === 0) return [];
      // Only the first message may say replace: later chunks add to it.
      return chunk(all, MAX_KEY_STATES_PER_MESSAGE).map((keys, i) => (i === 0 ? { type: 'keyState', replace: true, keys } : { type: 'keyState', keys }));
    },
    imageBytes: (hash) => images.get(hash),
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    close() {
      timer?.cancel();
      timer = undefined;
      listeners.clear();
    },
  };
}
