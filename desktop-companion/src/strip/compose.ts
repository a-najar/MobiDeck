// Builds the wire `strip` message for the current frontmost app, plus the id → binding table the
// server resolves `press` / `slide` against. PURE: everything it needs is passed in.

import type { Action, Platform } from '../actions/types.ts';
import { deriveIcon } from '../icons.ts';
import type { StripMessage, WireScrubberEntry, WireStripButton, WireStripItem } from '../protocol.ts';
import { singleOpenApp } from '../images/source.ts';
import { FALLBACK_ITEMS, appKeyMatches, builtInDefaultFor } from './app-defaults.ts';
import { ESCAPE_ACTION, ESCAPE_ID, SLIDER_FACES, STRIP_PREFIX, builtinItem, isSliderId } from './builtins.ts';
import type { SliderId, StripConfig, StripItemConfig } from './config.ts';
import { STRIP_LIMITS } from './config.ts';
import type { FrontmostApp } from './frontmost.ts';

export type StripBinding = { kind: 'action'; action: Action; label: string } | { kind: 'slider'; slider: SliderId };

export interface SliderState {
  value: number;
  step: number;
}

export interface ComposeInput {
  config: StripConfig;
  platform: Platform;
  app: FrontmostApp | null;
  /** Hash of the frontmost app's icon, once it has been extracted. */
  appImage?: string;
  /** Strip image key (see stripImageKey) → hash, from the profile's image resolution. */
  images: ReadonlyMap<string, string>;
  /** Sliders this computer can drive, with their current values. */
  sliders: ReadonlyMap<SliderId, SliderState>;
}

/** Where the app region came from (for the window's preview and for tests). */
export type RegionSource = 'profile-app' | 'built-in-app' | 'profile-items' | 'fallback' | 'disabled';

export interface ComposedStrip {
  message: StripMessage;
  bindings: ReadonlyMap<string, StripBinding>;
  source: RegionSource;
}

export const EMPTY_STRIP: StripMessage = { type: 'strip', app: null, escape: null, items: [], controls: [], functionKeys: false };

/** Images of strip items are resolved with the profile under these keys (never valid key ids). */
export function stripImageKey(scope: string, itemId: string): string {
  return `${STRIP_PREFIX}${scope}/${itemId}`;
}

export interface StripImageWant {
  key: string;
  image: string | null | undefined;
  action: Action;
}

/** Every user-defined strip button that may have an image (explicit, or automatic for openApp). */
export function stripImageWants(config: StripConfig | undefined): StripImageWant[] {
  if (!config) return [];
  const out: StripImageWant[] = [];
  const add = (scope: string, items: readonly StripItemConfig[]): void => {
    for (const item of items) if (item.kind === 'button') out.push({ key: stripImageKey(scope, item.id), image: item.image, action: item.action });
  };
  if (config.items) add('items', config.items);
  config.apps.forEach((entry, i) => add(`apps/${i}`, entry.items));
  return out;
}

function chooseRegion(config: StripConfig, app: FrontmostApp | null): { items: readonly StripItemConfig[]; scope?: string; source: RegionSource } {
  if (app) {
    const index = config.apps.findIndex((entry) => appKeyMatches(app, entry.match));
    if (index >= 0) return { items: config.apps[index]!.items, scope: `apps/${index}`, source: 'profile-app' };
    if (config.builtInApps) {
      const builtIn = builtInDefaultFor(app);
      if (builtIn) return { items: builtIn.items, source: 'built-in-app' };
    }
  }
  if (config.items) return { items: config.items, scope: 'items', source: 'profile-items' };
  return { items: FALLBACK_ITEMS, source: 'fallback' };
}

export function composeStrip(input: ComposeInput): ComposedStrip {
  const { config, platform } = input;
  const bindings = new Map<string, StripBinding>();
  if (!config.enabled) return { message: EMPTY_STRIP, bindings, source: 'disabled' };

  let escape: WireStripButton | null = null;
  if (config.escape) {
    escape = { kind: 'button', id: ESCAPE_ID, label: 'esc', icon: 'escape' };
    bindings.set(ESCAPE_ID, { kind: 'action', action: ESCAPE_ACTION, label: 'esc' });
  }

  // Controls first, so a built-in that also appears in the app region keeps its control-strip place.
  const controls: WireStripItem[] = [];
  const taken = new Set<string>(bindings.keys());
  for (const id of config.controls.slice(0, STRIP_LIMITS.maxControls)) {
    const wireId = `${STRIP_PREFIX}${id}`;
    if (isSliderId(id)) {
      const state = input.sliders.get(id);
      if (!state) continue; // no backend for it on this computer
      const face = SLIDER_FACES[id];
      controls.push({ kind: 'slider', id: wireId, label: face.label, icon: face.icon, value: state.value, step: state.step });
      bindings.set(wireId, { kind: 'slider', slider: id });
      taken.add(wireId);
    } else {
      const item = toWire(builtinItem(id), undefined, input, bindings, taken);
      if (item) controls.push(item);
    }
  }

  const region = chooseRegion(config, input.app);
  const items: WireStripItem[] = [];
  for (const item of region.items) {
    if (items.length >= STRIP_LIMITS.maxItems) break;
    const wire = toWire(item.kind === 'builtin' ? builtinItem(item.id) : item, item.kind === 'builtin' ? undefined : region.scope, input, bindings, taken);
    if (wire) items.push(wire);
  }

  const app = input.app ? { name: input.app.name, ...(input.appImage ? { image: input.appImage } : {}) } : null;
  return { message: { type: 'strip', app, escape, items, controls, functionKeys: config.functionKeys }, bindings, source: region.source };
}

/** One item → wire, registering its bindings. Returns undefined when its id is already taken. */
function toWire(
  item: Exclude<StripItemConfig, { kind: 'builtin' }>,
  scope: string | undefined,
  input: ComposeInput,
  bindings: Map<string, StripBinding>,
  taken: Set<string>,
): WireStripItem | undefined {
  const id = `${STRIP_PREFIX}${item.id}`;
  if (taken.has(id)) return undefined;
  taken.add(id);
  if (item.kind === 'scrubber') {
    const entries: WireScrubberEntry[] = item.items.slice(0, STRIP_LIMITS.maxScrubberItems).map((entry, i) => {
      const entryId = `${id}/${i + 1}`;
      bindings.set(entryId, { kind: 'action', action: entry.action, label: entry.label || entry.glyph || item.label });
      const wire: WireScrubberEntry = { id: entryId, label: entry.label };
      const icon = entry.icon ?? (entry.glyph === undefined ? deriveIcon(entry.action, input.platform) : undefined);
      if (icon) wire.icon = icon;
      if (entry.glyph !== undefined) wire.glyph = entry.glyph;
      return wire;
    });
    const wire: WireStripItem = { kind: 'scrubber', id, label: item.label, items: entries };
    if (item.icon) wire.icon = item.icon;
    if (item.glyph !== undefined) wire.glyph = item.glyph;
    return wire;
  }
  bindings.set(id, { kind: 'action', action: item.action, label: item.label });
  const wire: WireStripButton = { kind: 'button', id, label: item.label };
  const image = scope === undefined ? undefined : input.images.get(stripImageKey(scope, item.id));
  const automaticImage = item.image === undefined && singleOpenApp(item.action, input.platform) !== undefined;
  const icon = item.icon ?? (item.image === undefined && !automaticImage ? deriveIcon(item.action, input.platform) : undefined);
  if (icon) wire.icon = icon;
  if (item.glyph !== undefined) wire.glyph = item.glyph;
  if (image) wire.image = image;
  if (item.background !== undefined) wire.background = item.background;
  return wire;
}
