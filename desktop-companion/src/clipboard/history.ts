// v1.4 clipboard history (track T4). STUB: keeps nothing. PRIVACY-SENSITIVE: OFF by default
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

import type { ProfileConfig } from '../config.ts';
import type { KeyStateHub } from '../keystate/hub.ts';
import type { ClipboardHistorySettings } from '../settings.ts';

export interface ClipboardReader {
  readText(): Promise<string | undefined>;
}

export interface ClipboardHistory {
  readonly enabled: boolean;
  setSettings(settings: ClipboardHistorySettings): void;
  setProfile(config: ProfileConfig): void;
  hold(reason: string, active: boolean): void;
  item(index: number): string | undefined;
  close(): void;
}

export interface ClipboardHistoryOptions {
  hub: KeyStateHub;
  settings: ClipboardHistorySettings;
  reader?: ClipboardReader;
}

export function createClipboardHistory(options: ClipboardHistoryOptions): ClipboardHistory {
  let settings = options.settings;
  return {
    get enabled() {
      return settings.enabled;
    },
    setSettings(next) {
      settings = next;
    },
    setProfile() {},
    hold() {},
    item() {
      return undefined;
    },
    close() {},
  };
}
