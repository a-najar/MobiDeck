// v1.4 machine settings: <dataDir>/settings.json. Unlike profile.json (a deck that can be
// exported and shared), these are privacy switches of THIS computer and never leave it: they are
// not part of a deck file and a deck import can never turn them on.
//
// Missing file → defaults (everything privacy-sensitive OFF). An invalid file is reported and the
// defaults are used, so a typo can never silently enable clipboard history or remote input.

import { existsSync, readFileSync } from 'node:fs';
import { isAbsolute, join } from 'node:path';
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

/**
 * v1.6 relay: what this computer accepts from the others (through the phone). Absent → defaults:
 * both on, files into ~/Downloads/MobiDeck.
 */
export interface RelaySettings {
  receiveFiles: boolean;
  receiveClipboard: boolean;
  /** Absolute folder for received files; absent → <home>/Downloads/MobiDeck. */
  downloadDir?: string;
}

export const DEFAULT_RELAY_SETTINGS: Readonly<RelaySettings> = Object.freeze({ receiveFiles: true, receiveClipboard: true });
export const MAX_DOWNLOAD_DIR_LENGTH = 1024;

/** The default download folder for a home directory. */
export function defaultDownloadDir(home: string): string {
  return join(home, 'Downloads', 'MobiDeck');
}

/** Relay settings with defaults filled in (`downloadDir` resolved against `home`). */
export function resolveRelaySettings(settings: MachineSettings, home: string): Required<RelaySettings> {
  const relay = settings.relay ?? DEFAULT_RELAY_SETTINGS;
  return { receiveFiles: relay.receiveFiles, receiveClipboard: relay.receiveClipboard, downloadDir: relay.downloadDir ?? defaultDownloadDir(home) };
}

// eslint-disable-next-line no-control-regex
const PATH_CONTROL = /[\u0000-\u001f\u007f]/;

/** A download folder the settings may hold: an absolute path without control characters. */
export function isValidDownloadDir(value: unknown): value is string {
  return typeof value === 'string' && value.length > 0 && value.length <= MAX_DOWNLOAD_DIR_LENGTH && !PATH_CONTROL.test(value) && (isAbsolute(value) || /^[A-Za-z]:[\\/]/.test(value));
}

export interface MachineSettings {
  clipboardHistory: ClipboardHistorySettings;
  remoteInput: RemoteInputSettings;
  /** v1.6 relay (receive switches + download folder); absent → DEFAULT_RELAY_SETTINGS. */
  relay?: RelaySettings;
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

  let relay: RelaySettings | undefined;
  const relayRaw = input['relay'];
  if (relayRaw !== undefined) {
    if (!isRecord(relayRaw)) errors.push({ path: 'relay', message: 'must be an object' });
    else {
      relay = { ...DEFAULT_RELAY_SETTINGS };
      for (const field of ['receiveFiles', 'receiveClipboard'] as const) {
        const value = relayRaw[field];
        if (value === undefined) continue;
        if (typeof value !== 'boolean') errors.push({ path: `relay.${field}`, message: 'must be true or false' });
        else relay[field] = value;
      }
      const dir = relayRaw['downloadDir'];
      if (dir !== undefined) {
        if (!isValidDownloadDir(dir)) errors.push({ path: 'relay.downloadDir', message: `must be an absolute folder path of at most ${MAX_DOWNLOAD_DIR_LENGTH} chars` });
        else relay.downloadDir = dir;
      }
    }
  }

  const active = input['activeProfile'];
  if (active !== undefined && (typeof active !== 'string' || !PROFILE_ID_RE.test(active))) {
    errors.push({ path: 'activeProfile', message: 'must match [A-Za-z0-9_-]{1,64}' });
  }

  if (errors.length > 0) return { ok: false, errors };
  const settings: MachineSettings = { clipboardHistory: clipboard, remoteInput: remote };
  if (relay) settings.relay = relay;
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
