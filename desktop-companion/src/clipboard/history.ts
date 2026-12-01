// v1.4 clipboard history (track T4). PRIVACY-SENSITIVE: OFF by default
// (settings.json clipboardHistory.enabled); only the desktop window may enable it.
//
// Contract:
// - While `enabled` and held (a phone is connected), poll the clipboard through the injected
//   ClipboardReader (text only, ≤ 2000 chars per item, newest first, de-duplicated, at most
//   settings.maxItems). Items live in memory only — never written to disk or logs.
// - Publishes previews of the keys whose action is `{ type: "pasteClip", index }` to the key-state
//   hub (≤ 24-char label/caption — never the full text), and clears them when disabled.
// - `item(index)` gives the full text for a paste at press time; undefined when off or missing.
// - Tests inject a fake reader. Never read the real clipboard in tests.
//
// Polling: a reader with `poll(since)` (macOS) is asked for the pasteboard's change count and
// only hands over the text when it changed; a reader without it (Windows) is compared by text.
// Items a password manager marks as concealed / transient are never kept (the reader reports
// them as `concealed` without their text).

import type { ConfigKey, ProfileConfig } from '../config.ts';
import type { KeyStateHub, KeyStateUpdate } from '../keystate/hub.ts';
import type { ClipboardHistorySettings } from '../settings.ts';

/** Longest clipboard text kept (longer copies are skipped, not truncated: a paste must be exact). */
export const MAX_CLIP_TEXT = 2000;
/** Longest preview sent to phones (PROTOCOL.md keyState `label`). */
export const MAX_PREVIEW = 24;
export const DEFAULT_POLL_MS = 1000;

/** One look at the clipboard. `changeCount` is absent when the platform has none. */
export interface ClipboardSnapshot {
  changeCount?: number;
  /** Plain text, when the clipboard holds text that may be kept. */
  text?: string;
  /** A password manager marked it concealed / transient: never kept. */
  concealed?: boolean;
  /** Longer than MAX_CLIP_TEXT: skipped. */
  tooLong?: boolean;
}

export interface ClipboardReader {
  readText(): Promise<string | undefined>;
  /**
   * Optional cheap poll: when the platform's change count still equals `since`, the reader may
   * return just `{ changeCount }` without reading the text.
   */
  poll?(since: number | undefined): Promise<ClipboardSnapshot>;
  /** How often this reader should be polled (spawning a process costs more on some platforms). */
  readonly pollIntervalMs?: number;
}

export interface ClipboardHistory {
  readonly enabled: boolean;
  setSettings(settings: ClipboardHistorySettings): void;
  setProfile(config: ProfileConfig): void;
  hold(reason: string, active: boolean): void;
  item(index: number): string | undefined;
  /** The clipboard's current text for a `{clipboard}` placeholder (independent of the history). */
  readCurrent?(): Promise<string | undefined>;
  close(): void;
}

export interface ClipboardHistoryOptions {
  hub: KeyStateHub;
  settings: ClipboardHistorySettings;
  reader?: ClipboardReader;
  pollMs?: number;
  setTimer?: (fn: () => void, ms: number) => { cancel(): void };
}

const defaultTimer = (fn: () => void, ms: number): { cancel(): void } => {
  const t = setTimeout(fn, ms);
  t.unref?.();
  return { cancel: () => clearTimeout(t) };
};

/** One line, trimmed, at most MAX_PREVIEW chars (an ellipsis marks a cut; never splits a surrogate pair). */
export function clipPreview(text: string, max = MAX_PREVIEW): string {
  const clean = text.replace(/\s+/g, ' ').trim();
  if (clean.length <= max) return clean;
  let out = '';
  for (const ch of Array.from(clean)) {
    if (out.length + ch.length > max - 1) break;
    out += ch;
  }
  return `${out.trimEnd()}…`;
}

/** Keeps a text that is worth pasting: non-blank and not too long. */
export function isKeepableText(text: string | undefined): text is string {
  return typeof text === 'string' && text.trim().length > 0 && text.length <= MAX_CLIP_TEXT;
}

/** Newest first, de-duplicated (a re-copied item moves to the front), capped. */
export function addToHistory(items: readonly string[], text: string, maxItems: number): string[] {
  return [text, ...items.filter((i) => i !== text)].slice(0, Math.max(0, maxItems));
}

/** Key id → history index, for the keys whose tap action pastes a clipboard item. */
export function pasteClipKeys(config: ProfileConfig): Map<string, number> {
  const out = new Map<string, number>();
  const visit = (key: ConfigKey): void => {
    const action = key.action;
    if (action && action.type === 'pasteClip') out.set(key.id, action.index);
  };
  for (const page of config.pages) page.keys.forEach(visit);
  return out;
}

export function createClipboardHistory(options: ClipboardHistoryOptions): ClipboardHistory {
  const { hub, reader } = options;
  const setTimer = options.setTimer ?? defaultTimer;
  const pollMs = options.pollMs ?? reader?.pollIntervalMs ?? DEFAULT_POLL_MS;
  let settings = { ...options.settings };
  let items: string[] = [];
  let keys = new Map<string, number>();
  /** What each key currently shows (key id → preview); only changes go to the hub. */
  const shown = new Map<string, string>();
  const holds = new Set<string>();
  let lastChangeCount: number | undefined;
  let lastText: string | undefined;
  let timer: { cancel(): void } | undefined;
  let polling = false;
  let closed = false;
  /** Bumped whenever polling stops, so a read already in flight can't add an item afterwards. */
  let generation = 0;

  const running = (): boolean => !closed && settings.enabled && holds.size > 0 && reader !== undefined;

  const publish = (): void => {
    const updates: KeyStateUpdate[] = [];
    const active = settings.enabled && !closed;
    for (const [id, index] of keys) {
      const text = active ? items[index] : undefined;
      const preview = text === undefined ? undefined : clipPreview(text);
      if (preview === undefined || preview.length === 0) {
        if (shown.delete(id)) updates.push({ id });
      } else if (shown.get(id) !== preview) {
        shown.set(id, preview);
        updates.push({ id, label: preview });
      }
    }
    for (const id of [...shown.keys()]) {
      if (!keys.has(id)) {
        shown.delete(id);
        updates.push({ id });
      }
    }
    if (updates.length > 0) hub.set(updates);
  };

  const accept = (snapshot: ClipboardSnapshot): void => {
    if (snapshot.changeCount !== undefined) {
      if (snapshot.changeCount === lastChangeCount) return;
      lastChangeCount = snapshot.changeCount;
    } else if (snapshot.text === lastText && !snapshot.concealed) {
      return;
    }
    lastText = snapshot.concealed ? undefined : snapshot.text;
    if (snapshot.concealed || snapshot.tooLong || !isKeepableText(snapshot.text)) return;
    const next = addToHistory(items, snapshot.text, settings.maxItems);
    if (next.length === items.length && next.every((t, i) => t === items[i])) return;
    items = next;
    publish();
  };

  const pollOnce = async (): Promise<void> => {
    if (!reader || polling) return;
    polling = true;
    const started = generation;
    try {
      const snapshot = reader.poll ? await reader.poll(lastChangeCount) : { text: await reader.readText() };
      if (started === generation && running()) accept(snapshot);
    } catch {
      // A failed read (pasteboard busy, process killed) is retried on the next tick.
    } finally {
      polling = false;
    }
  };

  const tick = (): void => {
    timer = undefined;
    if (!running()) return;
    void pollOnce().finally(() => {
      if (running() && !timer) timer = setTimer(tick, pollMs);
    });
  };

  const sync = (): void => {
    if (running()) {
      if (!timer && !polling) tick();
      return;
    }
    timer?.cancel();
    timer = undefined;
    generation++;
  };

  const forget = (): void => {
    items = [];
    lastChangeCount = undefined;
    lastText = undefined;
  };

  return {
    get enabled() {
      return settings.enabled && !closed;
    },
    setSettings(next) {
      const wasEnabled = settings.enabled;
      settings = { ...next };
      if (!settings.enabled) forget();
      else if (!wasEnabled) forget();
      else items = items.slice(0, settings.maxItems);
      sync();
      publish();
    },
    setProfile(config) {
      keys = pasteClipKeys(config);
      publish();
    },
    hold(reason, active) {
      if (active) holds.add(reason);
      else holds.delete(reason);
      sync();
    },
    item(index) {
      if (!settings.enabled || closed || !Number.isInteger(index) || index < 0) return undefined;
      return items[index];
    },
    async readCurrent() {
      if (!reader) return undefined;
      const text = await reader.readText();
      return text !== undefined && text.length <= MAX_CLIP_TEXT ? text : undefined;
    },
    close() {
      forget();
      publish();
      closed = true;
      holds.clear();
      sync();
    },
  };
}
