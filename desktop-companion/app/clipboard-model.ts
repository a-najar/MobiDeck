// v1.4 (T4) clipboard history switch for the window. PURE (no Electron imports): the IPC input
// check and the view, unit-tested with node --test and shared (types only) with the renderer.

import { SETTINGS_LIMITS } from '../src/settings.ts';
import type { ClipboardHistorySettings, MachineSettings } from '../src/settings.ts';

export interface ClipboardSettingsView {
  /** False while the companion isn't running (the switch is then disabled). */
  available: boolean;
  enabled: boolean;
  maxItems: number;
  minItems: number;
  maxItemsLimit: number;
}

export function clipboardSettingsView(settings: MachineSettings | undefined): ClipboardSettingsView {
  const clip = settings?.clipboardHistory;
  return {
    available: settings !== undefined,
    enabled: clip?.enabled ?? false,
    maxItems: clip?.maxItems ?? 8,
    minItems: SETTINGS_LIMITS.minClipboardItems,
    maxItemsLimit: SETTINGS_LIMITS.maxClipboardItems,
  };
}

/** IPC input check: the window is untrusted. Exactly { enabled: boolean, maxItems: int in range }. */
export function parseClipboardSettingsInput(value: unknown): ClipboardHistorySettings | undefined {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return undefined;
  const r = value as Record<string, unknown>;
  if (Object.keys(r).some((k) => k !== 'enabled' && k !== 'maxItems')) return undefined;
  const enabled = r['enabled'];
  const maxItems = r['maxItems'];
  if (typeof enabled !== 'boolean') return undefined;
  if (typeof maxItems !== 'number' || !Number.isInteger(maxItems) || maxItems < SETTINGS_LIMITS.minClipboardItems || maxItems > SETTINGS_LIMITS.maxClipboardItems) return undefined;
  return { enabled, maxItems };
}

/** The machine settings with only the clipboard part replaced (remote input etc. untouched). */
export function withClipboardSettings(settings: MachineSettings, clipboard: ClipboardHistorySettings): MachineSettings {
  return { ...structuredClone(settings), clipboardHistory: { ...clipboard } };
}
