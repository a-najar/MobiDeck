// v1.4 live keys and toggle keys: the `live` / `toggle` fields of a key in profile.json — types
// and PURE validation. Behaviour (reading CPU, flipping mute…) lives in live/service.ts (track T1).

import type { Action } from '../actions/types.ts';
import { validateAction } from '../actions/validate.ts';
import type { ValidationError } from '../actions/validate.ts';
import { isIconName } from '../icons.ts';
import type { IconName } from '../icons.ts';

/** Where a live key's text/gauge comes from. */
export const LIVE_SOURCES = ['cpu', 'memory', 'battery', 'clock', 'nowPlaying', 'unreadMail'] as const;
export type LiveSourceId = (typeof LIVE_SOURCES)[number];

export const CLOCK_FORMATS = ['24h', '12h'] as const;
export type ClockFormat = (typeof CLOCK_FORMATS)[number];

export const LIVE_LIMITS = {
  minIntervalMs: 1000,
  maxIntervalMs: 300_000,
  maxAppName: 256,
  maxToggleLabel: 24,
} as const;

export interface LiveKeyConfig {
  source: LiveSourceId;
  /** Refresh period; each source has its own default (e.g. 2 s for cpu, 1 s for clock). */
  intervalMs?: number;
  /** clock only. Default '24h'. */
  format?: ClockFormat;
  /** clock only. Default false. */
  seconds?: boolean;
  /** nowPlaying only: send the artwork as the key's image. Default true. */
  artwork?: boolean;
  /** unreadMail only: the mail app to ask ("Mail", "Outlook"); default: the platform's usual one. */
  app?: string;
}

/** Toggles whose state the desktop can read (or track) itself. */
export const TOGGLE_BUILTINS = [
  'mute', // system output mute
  'micMute', // system input mute
  'keepAwake', // prevent display/system sleep while on
  'doNotDisturb', // macOS Focus / Windows notifications
  'meetingMute', // Zoom / Teams / Meet microphone
  'meetingCamera', // Zoom / Teams / Meet camera (on = camera on)
  'meetingHand', // raised hand
] as const;
export type ToggleBuiltinId = (typeof TOGGLE_BUILTINS)[number];

interface ToggleLook {
  /** Shown while on (keyState label/icon); absent → the key's own. */
  onLabel?: string;
  onIcon?: IconName;
}

export type ToggleConfig =
  | ({ builtin: ToggleBuiltinId } & ToggleLook)
  /** Custom toggle: runs `on` when off and `off` when on; state is tracked by the desktop (starts off). */
  | ({ on: Action; off: Action } & ToggleLook);

type Raw = Record<string, unknown>;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

export function validateLiveConfig(value: unknown, path: string, errors: ValidationError[]): LiveKeyConfig | undefined {
  const before = errors.length;
  const err = (field: string, message: string): void => {
    errors.push({ path: field ? `${path}.${field}` : path, message });
  };
  if (!isRecord(value)) {
    err('', 'must be an object like { "source": "cpu" }');
    return undefined;
  }
  const source = value['source'];
  if (typeof source !== 'string' || !(LIVE_SOURCES as readonly string[]).includes(source)) {
    err('source', `must be one of ${LIVE_SOURCES.join(', ')}`);
    return undefined;
  }
  const live: LiveKeyConfig = { source: source as LiveSourceId };

  const interval = value['intervalMs'];
  if (interval !== undefined) {
    if (typeof interval !== 'number' || !Number.isInteger(interval) || interval < LIVE_LIMITS.minIntervalMs || interval > LIVE_LIMITS.maxIntervalMs) {
      err('intervalMs', `must be an integer ${LIVE_LIMITS.minIntervalMs}..${LIVE_LIMITS.maxIntervalMs}`);
    } else live.intervalMs = interval;
  }

  const onlyFor = (field: string, sources: readonly LiveSourceId[]): boolean => {
    if (value[field] === undefined) return false;
    if (!sources.includes(live.source)) {
      err(field, `only applies to source ${sources.join(' / ')}`);
      return false;
    }
    return true;
  };
  if (onlyFor('format', ['clock'])) {
    const format = value['format'];
    if (typeof format !== 'string' || !(CLOCK_FORMATS as readonly string[]).includes(format)) err('format', `must be one of ${CLOCK_FORMATS.join(', ')}`);
    else live.format = format as ClockFormat;
  }
  if (onlyFor('seconds', ['clock'])) {
    if (typeof value['seconds'] !== 'boolean') err('seconds', 'must be true or false');
    else live.seconds = value['seconds'];
  }
  if (onlyFor('artwork', ['nowPlaying'])) {
    if (typeof value['artwork'] !== 'boolean') err('artwork', 'must be true or false');
    else live.artwork = value['artwork'];
  }
  if (onlyFor('app', ['unreadMail'])) {
    const app = value['app'];
    if (typeof app !== 'string' || app.trim().length === 0 || app.length > LIVE_LIMITS.maxAppName || CONTROL_CHARS.test(app)) {
      err('app', `must be a non-empty string of at most ${LIVE_LIMITS.maxAppName} chars`);
    } else live.app = app;
  }
  return errors.length === before ? live : undefined;
}

export function validateToggleConfig(value: unknown, path: string, errors: ValidationError[]): ToggleConfig | undefined {
  const before = errors.length;
  if (!isRecord(value)) {
    errors.push({ path, message: 'must be an object: { "builtin": "mute" } or { "on": action, "off": action }' });
    return undefined;
  }
  const look: ToggleLook = {};
  const onLabel = value['onLabel'];
  if (onLabel !== undefined) {
    if (typeof onLabel !== 'string' || onLabel.length > LIVE_LIMITS.maxToggleLabel) errors.push({ path: `${path}.onLabel`, message: `must be a string of at most ${LIVE_LIMITS.maxToggleLabel} chars` });
    else look.onLabel = onLabel;
  }
  const onIcon = value['onIcon'];
  if (onIcon !== undefined) {
    if (!isIconName(onIcon)) errors.push({ path: `${path}.onIcon`, message: 'must be one of the icon names (PROTOCOL.md v1.3 table)' });
    else look.onIcon = onIcon;
  }

  const builtin = value['builtin'];
  const hasCustom = value['on'] !== undefined || value['off'] !== undefined;
  if (builtin !== undefined) {
    if (hasCustom) errors.push({ path, message: 'use either "builtin" or "on"/"off", not both' });
    if (typeof builtin !== 'string' || !(TOGGLE_BUILTINS as readonly string[]).includes(builtin)) {
      errors.push({ path: `${path}.builtin`, message: `must be one of ${TOGGLE_BUILTINS.join(', ')}` });
    }
    return errors.length === before ? { builtin: builtin as ToggleBuiltinId, ...look } : undefined;
  }
  if (value['on'] === undefined || value['off'] === undefined) {
    errors.push({ path, message: 'needs "builtin", or both "on" and "off" actions' });
    return undefined;
  }
  const on = validateAction(value['on'], `${path}.on`, errors);
  const off = validateAction(value['off'], `${path}.off`, errors);
  return errors.length === before && on && off ? { on, off, ...look } : undefined;
}
