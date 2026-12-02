// v1.4 (track T2): multi-step keys and per-key gestures in the editor window. PURE: no I/O.
//
// The window edits a list of steps, but it never sends an action. Each step it sends is one of:
//   { keep: n }               step n of the action the key has now (as listed by `loadKeySteps`),
//   { entryId, params }       a new step built by the action catalogue (same rules as the picker),
//   { appPath }               a new "open app" step; main checks the path against its own app scan,
//   { delay: ms }             a pause (a `{ "type": "delay" }` step, 0..MAX_DELAY_STEP_MS).
// Everything is assembled here and then validated by the normal action validator, so a step list
// that would make profile.json invalid is refused with a message instead of written.

import type { Action, Platform } from './actions/types.ts';
import { DEFAULT_MULTI_DELAY_MS, MAX_DELAY_STEP_MS, MAX_MULTI_ACTIONS, MAX_MULTI_DELAY_MS, MAX_MULTI_TOTAL_DELAY_MS, validateAction } from './actions/validate.ts';
import type { ValidationError } from './actions/validate.ts';
import { buildCatalogKey, formatShortcut, parseActionParams } from './action-catalog.ts';
import type { ActionParams, BuildContext } from './action-catalog.ts';
import type { ConfigKey, ProfileConfig } from './config.ts';
import { deriveIcon } from './icons.ts';
import type { IconName } from './icons.ts';
import type { InstalledApp } from './apps/installed-apps.ts';

/** Which action of a key: the tap (`action`), press-and-hold (`holdAction`) or double-tap (`doubleAction`). */
export type KeyGestureSlot = 'tap' | 'hold' | 'double';
export const KEY_GESTURE_SLOTS: readonly KeyGestureSlot[] = ['tap', 'hold', 'double'];
export type ExtraGestureSlot = Exclude<KeyGestureSlot, 'tap'>;

export const GESTURE_FIELD: Readonly<Record<KeyGestureSlot, 'action' | 'holdAction' | 'doubleAction'>> = {
  tap: 'action',
  hold: 'holdAction',
  double: 'doubleAction',
};

export type StepRequest =
  | { keep: number }
  | { entryId: string; params: ActionParams }
  | { appPath: string }
  | { delay: number };

/** What the window shows for one action (never the action itself). */
export interface ActionSummary {
  title: string;
  detail?: string;
  icon?: IconName;
}

export type StepView = ({ kind: 'action' } & ActionSummary) | { kind: 'delay'; ms: number };

export interface KeyStepsView {
  keyId: string;
  gesture: KeyGestureSlot;
  label: string;
  /** Pause between steps (the multi's `delayMs`); the default for a key that isn't a multi yet. */
  delayMs: number;
  /** The current steps; `{ keep: index }` refers to them. Empty when the gesture has no action. */
  steps: StepView[];
}

export type KeyStepsResult = { ok: true; view: KeyStepsView } | { ok: false; message: string };

const ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;
const MAX_APP_PATH = 1024;
const DETAIL_MAX = 48;

// ---------------------------------------------------------------------------------------------
// Describing actions for the window

const MEDIA_NAMES: Readonly<Record<string, string>> = {
  playPause: 'Play/Pause',
  next: 'Next track',
  previous: 'Previous track',
  volumeUp: 'Volume up',
  volumeDown: 'Volume down',
  mute: 'Mute',
};

const MEETING_NAMES: Readonly<Record<string, string>> = {
  toggleMute: 'Meeting: mute',
  toggleVideo: 'Meeting: camera',
  raiseHand: 'Meeting: raise hand',
  leave: 'Meeting: leave',
};

function shorten(text: string, max = DETAIL_MAX): string {
  const clean = text.replace(/\s+/g, ' ').trim();
  return clean.length <= max ? clean : `${clean.slice(0, max - 1).trimEnd()}…`;
}

function baseName(path: string): string {
  const parts = path.split(/[\\/]+/).filter(Boolean);
  return (parts[parts.length - 1] ?? path).replace(/\.(app|lnk)$/i, '');
}

function summary(title: string, detail: string | undefined, icon: IconName | undefined): ActionSummary {
  return { title, ...(detail ? { detail } : {}), ...(icon ? { icon } : {}) };
}

/** A one-line description of `action` for the editor ("Shortcut · ⌘C", "Open website · example.com"). */
export function describeAction(action: Action, platform: Platform): ActionSummary {
  const shortcutPlatform = platform === 'windows' ? 'windows' : 'mac';
  const icon = deriveIcon(action, platform);
  switch (action.type) {
    case undefined: {
      const chosen = platform === 'mac' ? action.mac : platform === 'windows' ? action.windows : (action.mac ?? action.windows);
      if (!chosen) return summary('Not available on this computer', action.mac ? 'macOS only' : 'Windows only', undefined);
      return describeAction(chosen, platform);
    }
    case 'hotkey':
      return summary('Shortcut', formatShortcut(action.keys, shortcutPlatform), icon);
    case 'openUrl': {
      let host = action.url;
      try {
        host = new URL(action.url).hostname.replace(/^www\./, '');
      } catch {
        // validated URLs always parse; keep the raw text otherwise
      }
      return summary('Open website', shorten(host), icon);
    }
    case 'openApp':
      return summary('Open', shorten(baseName(action.app)), icon ?? 'window');
    case 'media':
      return summary(MEDIA_NAMES[action.command] ?? 'Media', action.app, icon);
    case 'text':
      return summary('Type text', shorten(action.text.split('\n')[0] ?? ''), icon);
    case 'shell':
      return summary('Run command', shorten(action.command.split('\n')[0] ?? ''), icon);
    case 'multi': {
      const count = action.actions.filter((a) => a.type !== 'delay').length;
      return summary('Multiple steps', `${count} step${count === 1 ? '' : 's'}`, icon ?? 'layers');
    }
    case 'delay':
      return summary('Pause', `${action.ms} ms`, 'timer');
    case 'meeting':
      return summary(MEETING_NAMES[action.command] ?? 'Meeting', action.app, icon);
    case 'snippet':
      return summary('Snippet', action.snippet, icon);
    case 'pasteClip':
      return summary('Paste clipboard item', `#${action.index + 1}`, icon);
    case 'sendClipboard':
      return summary('Send clipboard', action.toName ?? (action.to === 'other' ? 'Other computer' : undefined), icon);
    case 'sendFiles':
      return summary('Send files', action.toName ?? (action.to === 'other' ? 'Other computer' : undefined), icon);
  }
}

// ---------------------------------------------------------------------------------------------
// The steps of a key's action

/**
 * Where a key's multi lives: at the top level, or as this computer's side of a platform variant
 * (`{ "mac": { "type": "multi", … }, "windows": … }`), whose other side is kept on save.
 */
export interface KeySteps {
  steps: Action[];
  delayMs: number;
}

/** The current steps of `action` on `platform`: a multi's steps, or the action itself as one step. */
export function stepsOf(action: Action | undefined, platform: Platform): KeySteps {
  if (action === undefined) return { steps: [], delayMs: DEFAULT_MULTI_DELAY_MS };
  if (action.type === undefined) {
    const side = platform === 'mac' ? action.mac : platform === 'windows' ? action.windows : undefined;
    // Only this computer's side can be edited here; the other side is left as it is.
    return side ? stepsOf(side, platform) : { steps: [], delayMs: DEFAULT_MULTI_DELAY_MS };
  }
  if (action.type === 'multi') return { steps: [...action.actions], delayMs: action.delayMs };
  return { steps: [action], delayMs: DEFAULT_MULTI_DELAY_MS };
}

export function gestureAction(key: ConfigKey, gesture: KeyGestureSlot): Action | undefined {
  return key[GESTURE_FIELD[gesture]];
}

export function stepViews(steps: readonly Action[], platform: Platform): StepView[] {
  return steps.map((step) => (step.type === 'delay' ? { kind: 'delay', ms: step.ms } : { kind: 'action', ...describeAction(step, platform) }));
}

/** Why a key can't have `gesture` edited, or undefined. */
export function gestureBlocker(key: ConfigKey, gesture: KeyGestureSlot): string | undefined {
  if (key.folder !== undefined || key.back) return 'Folder and back keys work on the phone and cannot run actions.';
  if (gesture === 'tap' && key.toggle) return 'A tap on this key switches it on and off; give it a hold or double-tap action instead.';
  return undefined;
}

export function loadKeySteps(config: ProfileConfig, keyId: string, gesture: KeyGestureSlot, platform: Platform): KeyStepsResult {
  const key = config.pages.flatMap((p) => p.keys).find((k) => k.id === keyId);
  if (!key) return { ok: false, message: 'That key no longer exists.' };
  const blocked = gestureBlocker(key, gesture);
  if (blocked) return { ok: false, message: blocked };
  const { steps, delayMs } = stepsOf(gestureAction(key, gesture), platform);
  return { ok: true, view: { keyId, gesture, label: key.label, delayMs, steps: stepViews(steps, platform) } };
}

// ---------------------------------------------------------------------------------------------
// Building

export interface StepBuildContext extends BuildContext {
  /** Allow-list: only apps from the main process's own scan. */
  findApp(path: string): InstalledApp | undefined;
}

export type StepResult = { ok: true; action: Action } | { ok: false; message: string };

function stepNumber(index: number): string {
  return `Step ${index + 1}`;
}

/** Builds one new step (catalogue entry or app), without the `keep` / `delay` kinds. */
export function buildStep(request: StepRequest, ctx: StepBuildContext): StepResult {
  if ('entryId' in request) {
    const built = buildCatalogKey(request.entryId, request.params, ctx);
    if (!built.ok) return built;
    if (!built.key.action) return { ok: false, message: 'That action can’t be a step (it is a whole key of its own).' };
    return { ok: true, action: built.key.action };
  }
  if ('appPath' in request) {
    if (ctx.platform !== 'mac' && ctx.platform !== 'windows') return { ok: false, message: 'Apps can only be added on macOS and Windows.' };
    const app = ctx.findApp(request.appPath);
    if (!app) return { ok: false, message: 'That app is not in the list of installed apps. Refresh the list and try again.' };
    return { ok: true, action: { [ctx.platform]: { type: 'openApp', app: app.path } } };
  }
  if ('delay' in request) return { ok: true, action: { type: 'delay', ms: request.delay } };
  return { ok: false, message: 'Only new steps can be described.' };
}

/** Summary of one new step, for the window to list before saving (and to catch errors early). */
export function describeStep(request: StepRequest, ctx: StepBuildContext): { ok: true; step: StepView } | { ok: false; message: string } {
  const built = buildStep(request, ctx);
  if (!built.ok) return built;
  return { ok: true, step: stepViews([built.action], ctx.platform)[0] as StepView };
}

/**
 * Assembles the key's new action from the window's step list. A single step without pauses stays
 * a plain action (so "choose an action for hold" never wraps it in a multi); anything else is a
 * `multi`. The result has passed the config validator.
 */
export function assembleSteps(requests: readonly StepRequest[], delayMs: number, current: readonly Action[], ctx: StepBuildContext): StepResult {
  if (requests.length === 0) return { ok: false, message: 'Add at least one step.' };
  if (requests.length > MAX_MULTI_ACTIONS) return { ok: false, message: `A key can have at most ${MAX_MULTI_ACTIONS} steps (pauses count as steps).` };
  if (!Number.isInteger(delayMs) || delayMs < 0 || delayMs > MAX_MULTI_DELAY_MS) {
    return { ok: false, message: `The pause between steps must be 0–${MAX_MULTI_DELAY_MS} ms.` };
  }
  const steps: Action[] = [];
  for (const [index, request] of requests.entries()) {
    if ('keep' in request) {
      const kept = current[request.keep];
      if (!kept) return { ok: false, message: `${stepNumber(index)} no longer exists. Reopen the steps and try again.` };
      steps.push(structuredClone(kept));
      continue;
    }
    if ('delay' in request && (!Number.isInteger(request.delay) || request.delay < 0 || request.delay > MAX_DELAY_STEP_MS)) {
      return { ok: false, message: `${stepNumber(index)}: a pause must be 0–${MAX_DELAY_STEP_MS} ms.` };
    }
    const built = buildStep(request, ctx);
    if (!built.ok) return { ok: false, message: `${stepNumber(index)}: ${built.message}` };
    steps.push(built.action);
  }
  if (!steps.some((s) => s.type !== 'delay')) return { ok: false, message: 'Add at least one step that does something (not only pauses).' };

  const candidate: Action = steps.length === 1 ? (steps[0] as Action) : { type: 'multi', actions: steps, delayMs };
  const total = candidate.type === 'multi' ? delayMs * (steps.length - 1) + steps.reduce((sum, s) => sum + (s.type === 'delay' ? s.ms : 0), 0) : 0;
  if (total > MAX_MULTI_TOTAL_DELAY_MS) {
    return { ok: false, message: `All pauses together come to ${(total / 1000).toFixed(1)} s; at most ${MAX_MULTI_TOTAL_DELAY_MS / 1000} s.` };
  }
  const errors: ValidationError[] = [];
  const action = validateAction(candidate, 'action', errors);
  if (!action) return { ok: false, message: errors.map((e) => e.message).join('; ') || 'Those steps are not valid.' };
  return { ok: true, action };
}

/**
 * Where to write `next` so the other platform's variant survives: when the key had a platform
 * variant and `next` is not one itself, only this computer's side is replaced.
 */
export function mergeForPlatform(previous: Action | undefined, next: Action, platform: Platform): Action {
  if (previous === undefined || previous.type !== undefined || next.type === undefined) return next;
  if (platform !== 'mac' && platform !== 'windows') return next;
  return { ...previous, [platform]: next };
}

// ---------------------------------------------------------------------------------------------
// IPC input check (the window is untrusted). Returns undefined for anything malformed.

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function isGestureSlot(value: unknown): value is KeyGestureSlot {
  return typeof value === 'string' && (KEY_GESTURE_SLOTS as readonly string[]).includes(value);
}

export function isExtraGesture(value: unknown): value is ExtraGestureSlot {
  return value === 'hold' || value === 'double';
}

export function isDelayMs(value: unknown, max: number): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= max;
}

export function parseStepRequest(input: unknown): StepRequest | undefined {
  if (!isRecord(input) || 'action' in input) return undefined;
  const keys = Object.keys(input);
  if (keys.length === 1 && keys[0] === 'keep') {
    const keep = input['keep'];
    return typeof keep === 'number' && Number.isInteger(keep) && keep >= 0 && keep < MAX_MULTI_ACTIONS ? { keep } : undefined;
  }
  if (keys.length === 1 && keys[0] === 'delay') {
    return isDelayMs(input['delay'], MAX_DELAY_STEP_MS) ? { delay: input['delay'] } : undefined;
  }
  if (keys.length === 1 && keys[0] === 'appPath') {
    const path = input['appPath'];
    return typeof path === 'string' && path.length > 0 && path.length <= MAX_APP_PATH && !CONTROL_CHARS.test(path) ? { appPath: path } : undefined;
  }
  if (keys.every((k) => k === 'entryId' || k === 'params') && typeof input['entryId'] === 'string' && ID_RE.test(input['entryId'])) {
    const params = parseActionParams(input['params']);
    return params ? { entryId: input['entryId'], params } : undefined;
  }
  return undefined;
}

export function parseStepRequests(input: unknown): StepRequest[] | undefined {
  if (!Array.isArray(input) || input.length === 0 || input.length > MAX_MULTI_ACTIONS) return undefined;
  const out: StepRequest[] = [];
  for (const item of input) {
    const step = parseStepRequest(item);
    if (!step) return undefined;
    out.push(step);
  }
  return out;
}
