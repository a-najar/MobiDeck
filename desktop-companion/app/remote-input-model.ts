// v1.4 remote input (T5): the window's "Remote input" switch and pointer speed. Shared by the main
// process (validation) and the renderer (types). No Electron or DOM imports, so it is unit-tested.

import { SETTINGS_LIMITS, validateSettings } from '../src/settings.ts';
import type { MachineSettings, RemoteInputSettings } from '../src/settings.ts';

export interface RemoteInputView {
  enabled: boolean;
  pointerSpeed: number;
  minPointerSpeed: number;
  maxPointerSpeed: number;
}

export type RemoteInputSetResult = { ok: true; view: RemoteInputView } | { ok: false; message: string };

/** What the renderer gets as `window.mobideckRemoteInput` (preload.cts). */
export interface RemoteInputApi {
  get(): Promise<RemoteInputView | undefined>;
  set(next: { enabled: boolean; pointerSpeed: number }): Promise<RemoteInputSetResult>;
}

export function remoteInputView(settings: RemoteInputSettings): RemoteInputView {
  return {
    enabled: settings.enabled,
    pointerSpeed: settings.pointerSpeed,
    minPointerSpeed: SETTINGS_LIMITS.minPointerSpeed,
    maxPointerSpeed: SETTINGS_LIMITS.maxPointerSpeed,
  };
}

/**
 * Validates a request from the window (untrusted shape) against the settings.json rules and
 * returns the full settings to save. Only `remoteInput` changes; clipboard history etc. are kept.
 */
export function mergeRemoteInput(current: MachineSettings, request: unknown): { ok: true; settings: MachineSettings } | { ok: false; message: string } {
  if (typeof request !== 'object' || request === null || Array.isArray(request)) return { ok: false, message: 'Invalid remote input settings.' };
  const raw = request as Record<string, unknown>;
  if (typeof raw['enabled'] !== 'boolean' || typeof raw['pointerSpeed'] !== 'number') return { ok: false, message: 'Invalid remote input settings.' };
  const candidate = { ...current, remoteInput: { enabled: raw['enabled'], pointerSpeed: raw['pointerSpeed'] } };
  const result = validateSettings(candidate);
  if (!result.ok) return { ok: false, message: result.errors.map((e) => `${e.path} ${e.message}`).join('; ') };
  return { ok: true, settings: result.settings };
}
