// Config-time validation of actions. Rejecting bad input here (rather than at press time)
// means a typo shows up as soon as the file is saved, not when someone taps the key.

import { MEDIA_COMMANDS, MEETING_APPS, MEETING_COMMANDS } from './types.ts';
import type { Action, MediaCommand, MeetingApp, MeetingCommand } from './types.ts';
import { hotkeyUnavailableReason, splitHotkey } from './keys.ts';

export const MAX_MULTI_DEPTH = 3;
export const MAX_MULTI_ACTIONS = 20;
export const MAX_MULTI_DELAY_MS = 10_000;
export const DEFAULT_MULTI_DELAY_MS = 100;
export const MAX_TEXT_LENGTH = 2000;
export const MAX_APP_LENGTH = 256;
export const MAX_URL_LENGTH = 2048;
export const MAX_SHELL_LENGTH = 4096;
/** v1.4 `delay` steps: each ≤ this, and all pauses of one multi together ≤ MAX_MULTI_TOTAL_DELAY_MS. */
export const MAX_DELAY_STEP_MS = 10_000;
export const MAX_MULTI_TOTAL_DELAY_MS = 60_000;
/** v1.4 clipboard history size cap (see settings.ts). */
export const MAX_CLIP_INDEX = 19;
const SNIPPET_ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
/** v1.6 relay target: "other" or a serverId (UUID). */
const RELAY_TARGET_RE = /^(other|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$/;
export const MAX_RELAY_TARGET_NAME = 64;

/** Which platforms an action must be able to run on, given where it sits in the config. */
type Scope = 'any' | 'mac' | 'windows';

export interface ValidationError {
  path: string;
  message: string;
}

type Raw = Record<string, unknown>;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

/**
 * Validates and normalises one action. Pushes errors into `errors`; returns the normalised
 * action only when this subtree is valid.
 */
export function validateAction(value: unknown, path: string, errors: ValidationError[]): Action | undefined {
  return validate(value, path, errors, 'any', 0);
}

function validate(value: unknown, path: string, errors: ValidationError[], scope: Scope, multiDepth: number): Action | undefined {
  const fail = (message: string): undefined => {
    errors.push({ path, message });
    return undefined;
  };
  if (!isRecord(value)) return fail('action must be an object');

  if (value['type'] === undefined) return validateVariant(value, path, errors, scope, multiDepth);

  switch (value['type']) {
    case 'hotkey': {
      const keys = value['keys'];
      if (!Array.isArray(keys) || !keys.every((k): k is string => typeof k === 'string')) {
        return fail('hotkey.keys must be an array of strings');
      }
      const split = splitHotkey(keys);
      if (typeof split === 'string') return fail(`hotkey ${split}`);
      // Only reject platform gaps when the action can *only* run on that platform; a shared
      // action that can't run on one OS reports "not available" at press time instead.
      if (scope !== 'any') {
        const reason = hotkeyUnavailableReason(split, scope);
        if (reason) return fail(`hotkey ${reason}`);
      }
      return { type: 'hotkey', keys: keys.map((k) => k.toLowerCase()) };
    }
    case 'openUrl': {
      const url = value['url'];
      if (typeof url !== 'string' || url.length > MAX_URL_LENGTH) return fail(`openUrl.url must be a string of at most ${MAX_URL_LENGTH} chars`);
      const normalised = normaliseHttpUrl(url);
      if (!normalised) return fail('openUrl.url must be an absolute http:// or https:// URL');
      return { type: 'openUrl', url: normalised };
    }
    case 'openApp': {
      const app = checkName(value['app']);
      if (!app) return fail(`openApp.app must be a non-empty string of at most ${MAX_APP_LENGTH} chars without control characters`);
      return { type: 'openApp', app };
    }
    case 'media': {
      const command = value['command'];
      if (typeof command !== 'string' || !MEDIA_COMMANDS.includes(command as MediaCommand)) {
        return fail(`media.command must be one of ${MEDIA_COMMANDS.join(', ')}`);
      }
      if (value['app'] === undefined) return { type: 'media', command: command as MediaCommand };
      const app = checkName(value['app']);
      if (!app) return fail(`media.app must be a non-empty string of at most ${MAX_APP_LENGTH} chars without control characters`);
      return { type: 'media', command: command as MediaCommand, app };
    }
    case 'text': {
      const text = value['text'];
      if (typeof text !== 'string' || text.length === 0 || text.length > MAX_TEXT_LENGTH) {
        return fail(`text.text must be a non-empty string of at most ${MAX_TEXT_LENGTH} chars`);
      }
      return { type: 'text', text };
    }
    case 'shell': {
      const command = value['command'];
      if (typeof command !== 'string' || command.trim().length === 0 || command.length > MAX_SHELL_LENGTH) {
        return fail(`shell.command must be a non-empty string of at most ${MAX_SHELL_LENGTH} chars`);
      }
      return { type: 'shell', command };
    }
    case 'multi':
      return validateMulti(value, path, errors, scope, multiDepth);
    case 'delay': {
      // Only meaningful between steps; at the top level it would be a key that does nothing.
      if (multiDepth === 0) return fail('delay is only allowed as a step of a multi action');
      const ms = value['ms'];
      if (typeof ms !== 'number' || !Number.isInteger(ms) || ms < 0 || ms > MAX_DELAY_STEP_MS) {
        return fail(`delay.ms must be an integer 0..${MAX_DELAY_STEP_MS}`);
      }
      return { type: 'delay', ms };
    }
    case 'meeting': {
      const command = value['command'];
      if (typeof command !== 'string' || !MEETING_COMMANDS.includes(command as MeetingCommand)) {
        return fail(`meeting.command must be one of ${MEETING_COMMANDS.join(', ')}`);
      }
      const app = value['app'];
      if (app === undefined) return { type: 'meeting', command: command as MeetingCommand };
      if (typeof app !== 'string' || !MEETING_APPS.includes(app as MeetingApp)) return fail(`meeting.app must be one of ${MEETING_APPS.join(', ')}`);
      return { type: 'meeting', command: command as MeetingCommand, app: app as MeetingApp };
    }
    case 'snippet': {
      // That the id names a snippet of the profile is checked by config.ts (it sees the library).
      const snippet = value['snippet'];
      if (typeof snippet !== 'string' || !SNIPPET_ID_RE.test(snippet)) return fail('snippet.snippet must be a snippet id ([A-Za-z0-9_-]{1,64})');
      return { type: 'snippet', snippet };
    }
    case 'pasteClip': {
      const index = value['index'];
      if (typeof index !== 'number' || !Number.isInteger(index) || index < 0 || index > MAX_CLIP_INDEX) {
        return fail(`pasteClip.index must be an integer 0..${MAX_CLIP_INDEX}`);
      }
      return { type: 'pasteClip', index };
    }
    case 'sendClipboard':
    case 'sendFiles': {
      // A transfer starts in the background and answers right away: it can't be a step of a sequence.
      if (multiDepth > 0) return fail(`${value['type']} can't be a step of a multi action`);
      const to = value['to'];
      if (typeof to !== 'string' || !RELAY_TARGET_RE.test(to)) return fail(`${value['type']}.to must be "other" or a computer id`);
      const type = value['type'] as 'sendClipboard' | 'sendFiles';
      const target = to === 'other' ? 'other' : to.toLowerCase();
      if (value['toName'] === undefined) return { type, to: target };
      const toName = value['toName'];
      if (typeof toName !== 'string' || toName.trim().length === 0 || toName.length > MAX_RELAY_TARGET_NAME || CONTROL_CHARS.test(toName)) {
        return fail(`${value['type']}.toName must be a short name without control characters`);
      }
      return { type, to: target, toName };
    }
    default:
      return fail(`unknown action type ${JSON.stringify(value['type'])}`);
  }
}

function validateVariant(value: Raw, path: string, errors: ValidationError[], scope: Scope, multiDepth: number): Action | undefined {
  const hasMac = value['mac'] !== undefined;
  const hasWindows = value['windows'] !== undefined;
  if (!hasMac && !hasWindows) {
    errors.push({ path, message: 'action needs a "type", or a "mac" and/or "windows" variant' });
    return undefined;
  }
  const before = errors.length;
  const result: { mac?: Action; windows?: Action } = {};
  for (const side of ['mac', 'windows'] as const) {
    const inner = value[side];
    if (inner === undefined) continue;
    // A variant nested under the other platform's variant could never run.
    if (scope !== 'any' && scope !== side) continue;
    if (isRecord(inner) && inner['type'] === undefined) {
      errors.push({ path: `${path}.${side}`, message: 'platform variants cannot be nested' });
      continue;
    }
    const action = validate(inner, `${path}.${side}`, errors, side, multiDepth);
    if (action) result[side] = action;
  }
  return errors.length === before ? result : undefined;
}

function validateMulti(value: Raw, path: string, errors: ValidationError[], scope: Scope, multiDepth: number): Action | undefined {
  const depth = multiDepth + 1;
  if (depth > MAX_MULTI_DEPTH) {
    errors.push({ path, message: `multi actions can be nested at most ${MAX_MULTI_DEPTH} deep` });
    return undefined;
  }
  const actions = value['actions'];
  if (!Array.isArray(actions) || actions.length === 0 || actions.length > MAX_MULTI_ACTIONS) {
    errors.push({ path, message: `multi.actions must be an array of 1 to ${MAX_MULTI_ACTIONS} actions` });
    return undefined;
  }
  const delay = value['delayMs'] ?? DEFAULT_MULTI_DELAY_MS;
  if (typeof delay !== 'number' || !Number.isInteger(delay) || delay < 0 || delay > MAX_MULTI_DELAY_MS) {
    errors.push({ path, message: `multi.delayMs must be an integer 0..${MAX_MULTI_DELAY_MS}` });
    return undefined;
  }
  const before = errors.length;
  const children = actions.map((a, i) => validate(a, `${path}.actions[${i}]`, errors, scope, depth));
  if (errors.length !== before) return undefined;
  if (!children.some((c) => c?.type !== 'delay')) {
    errors.push({ path, message: 'multi.actions must contain at least one step that is not a delay' });
    return undefined;
  }
  const total = delay * (children.length - 1) + children.reduce((sum, c) => sum + (c?.type === 'delay' ? c.ms : 0), 0);
  if (total > MAX_MULTI_TOTAL_DELAY_MS) {
    errors.push({ path, message: `multi pauses add up to ${total} ms; at most ${MAX_MULTI_TOTAL_DELAY_MS} ms` });
    return undefined;
  }
  return { type: 'multi', actions: children as Action[], delayMs: delay };
}

function checkName(value: unknown): string | undefined {
  if (typeof value !== 'string') return undefined;
  if (value.trim().length === 0 || value.length > MAX_APP_LENGTH || CONTROL_CHARS.test(value)) return undefined;
  return value;
}

/** Returns the WHATWG-normalised href (spaces and quotes percent-encoded) or undefined. */
export function normaliseHttpUrl(raw: string): string | undefined {
  if (CONTROL_CHARS.test(raw)) return undefined;
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return undefined;
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') return undefined;
  if (!url.hostname) return undefined;
  return url.href;
}
