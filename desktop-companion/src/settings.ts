// v1.4 machine settings: <dataDir>/settings.json. Unlike profile.json (a deck that can be
// exported and shared), these are privacy switches of THIS computer and never leave it: they are
// not part of a deck file and a deck import can never turn them on.
//
// Missing file → defaults (everything privacy-sensitive OFF). An invalid file is reported and the
// defaults are used, so a typo can never silently enable clipboard history or remote input.

import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { ValidationError } from './actions/validate.ts';
import { writePrivateFile } from './storage.ts';

export const SETTINGS_FILE = 'settings.json';

export const SETTINGS_LIMITS = {
  minClipboardItems: 1,
  maxClipboardItems: 20,
  minPointerSpeed: 0.25,
  maxPointerSpeed: 4,
} as const;

export interface ClipboardHistorySettings {
  /** OFF by default. Only the desktop window can turn it on. */
  enabled: boolean;
  /** How many recent text items to keep (in memory only, never written to disk). */
  maxItems: number;
}

export interface RemoteInputSettings {
  /** OFF by default. While off, the server doesn't advertise `pointer` / `keyboard`. */
  enabled: boolean;
  /** Multiplies pointer/scroll deltas. */
  pointerSpeed: number;
}

export interface MachineSettings {
  clipboardHistory: ClipboardHistorySettings;
  remoteInput: RemoteInputSettings;
  /** v1.4 profiles (track T6): id of the active deck; absent → the default profile.json. */
  activeProfile?: string;
}

export const DEFAULT_SETTINGS: MachineSettings = Object.freeze({
  clipboardHistory: Object.freeze({ enabled: false, maxItems: 8 }),
  remoteInput: Object.freeze({ enabled: false, pointerSpeed: 1 }),
}) as MachineSettings;

export type SettingsResult = { ok: true; settings: MachineSettings } | { ok: false; errors: ValidationError[] };

type Raw = Record<string, unknown>;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

const PROFILE_ID_RE = /^[A-Za-z0-9_-]{1,64}$/;

export function validateSettings(input: unknown): SettingsResult {
  const errors: ValidationError[] = [];
  if (!isRecord(input)) return { ok: false, errors: [{ path: '$', message: 'settings must be a JSON object' }] };

  const clipboard = { ...DEFAULT_SETTINGS.clipboardHistory };
  const clipRaw = input['clipboardHistory'];
  if (clipRaw !== undefined) {
    if (!isRecord(clipRaw)) errors.push({ path: 'clipboardHistory', message: 'must be an object' });
    else {
      if (clipRaw['enabled'] !== undefined) {
        if (typeof clipRaw['enabled'] !== 'boolean') errors.push({ path: 'clipboardHistory.enabled', message: 'must be true or false' });
        else clipboard.enabled = clipRaw['enabled'];
      }
      const max = clipRaw['maxItems'];
      if (max !== undefined) {
        if (typeof max !== 'number' || !Number.isInteger(max) || max < SETTINGS_LIMITS.minClipboardItems || max > SETTINGS_LIMITS.maxClipboardItems) {
          errors.push({ path: 'clipboardHistory.maxItems', message: `must be an integer ${SETTINGS_LIMITS.minClipboardItems}..${SETTINGS_LIMITS.maxClipboardItems}` });
        } else clipboard.maxItems = max;
      }
    }
  }

  const remote = { ...DEFAULT_SETTINGS.remoteInput };
  const remoteRaw = input['remoteInput'];
  if (remoteRaw !== undefined) {
    if (!isRecord(remoteRaw)) errors.push({ path: 'remoteInput', message: 'must be an object' });
    else {
      if (remoteRaw['enabled'] !== undefined) {
        if (typeof remoteRaw['enabled'] !== 'boolean') errors.push({ path: 'remoteInput.enabled', message: 'must be true or false' });
        else remote.enabled = remoteRaw['enabled'];
      }
      const speed = remoteRaw['pointerSpeed'];
      if (speed !== undefined) {
        if (typeof speed !== 'number' || !Number.isFinite(speed) || speed < SETTINGS_LIMITS.minPointerSpeed || speed > SETTINGS_LIMITS.maxPointerSpeed) {
          errors.push({ path: 'remoteInput.pointerSpeed', message: `must be a number ${SETTINGS_LIMITS.minPointerSpeed}..${SETTINGS_LIMITS.maxPointerSpeed}` });
        } else remote.pointerSpeed = speed;
      }
    }
  }

  const active = input['activeProfile'];
  if (active !== undefined && (typeof active !== 'string' || !PROFILE_ID_RE.test(active))) {
    errors.push({ path: 'activeProfile', message: 'must match [A-Za-z0-9_-]{1,64}' });
  }

  if (errors.length > 0) return { ok: false, errors };
  const settings: MachineSettings = { clipboardHistory: clipboard, remoteInput: remote };
  if (active !== undefined) settings.activeProfile = active as string;
  return { ok: true, settings };
}

/** Reads <dataDir>/settings.json. Missing → defaults; unreadable/invalid → defaults + errors. */
export function loadSettings(dataDir: string): { settings: MachineSettings; errors: ValidationError[] } {
  const path = join(dataDir, SETTINGS_FILE);
  if (!existsSync(path)) return { settings: cloneDefaults(), errors: [] };
  let json: unknown;
  try {
    json = JSON.parse(readFileSync(path, 'utf8'));
  } catch (error) {
    return { settings: cloneDefaults(), errors: [{ path: '$', message: `cannot read ${path}: ${(error as Error).message}` }] };
  }
  const result = validateSettings(json);
  return result.ok ? { settings: result.settings, errors: [] } : { settings: cloneDefaults(), errors: result.errors };
}

export function saveSettings(dataDir: string, settings: MachineSettings): void {
  writePrivateFile(join(dataDir, SETTINGS_FILE), `${JSON.stringify(settings, null, 2)}\n`);
}

function cloneDefaults(): MachineSettings {
  return { clipboardHistory: { ...DEFAULT_SETTINGS.clipboardHistory }, remoteInput: { ...DEFAULT_SETTINGS.remoteInput } };
}
