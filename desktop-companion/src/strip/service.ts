// The Touch strip as the server sees it: the current strip (for the frontmost app), the bindings
// `press`/`slide` resolve against, and the watchers that only run while a phone is connected.
// All OS access is injected (frontmost source, levels monitor, slider backends, icon loader).

import type { Action, Platform } from '../actions/types.ts';
import type { StripMessage } from '../protocol.ts';
import type { ProfileImages } from '../images/resolver.ts';
import { NO_IMAGES } from '../images/resolver.ts';
import { FN_PREFIX, functionKeyAction } from './builtins.ts';
import { composeStrip } from './compose.ts';
import type { ComposedStrip, RegionSource, SliderState } from './compose.ts';
import { DEFAULT_STRIP_CONFIG } from './config.ts';
import type { SliderId, StripConfig } from './config.ts';
import type { FrontmostApp, FrontmostSource } from './frontmost.ts';
import { sameApp } from './frontmost.ts';
import type { LevelsSource, SliderBackend } from './levels.ts';
import { createSliderController } from './sliders.ts';
import type { SliderController } from './sliders.ts';

export interface AppIcon {
  hash: string;
  bytes: Buffer;
}

export interface StripDeps {
  frontmost?: FrontmostSource;
  levels?: LevelsSource;
  sliders?: SliderBackend[];
  /** PNG (≤256 px) of the app at `path`, or undefined if it has none. */
  loadAppIcon?: (path: string) => Promise<AppIcon | undefined>;
}

export interface StripListener {
  strip(message: StripMessage): void;
  sliderValue(id: string, value: number): void;
}

export type StripTarget = { kind: 'action'; action: Action; label: string } | { kind: 'slider'; slider: SliderId };

/** For the desktop window's preview. */
export interface StripPreview {
  message: StripMessage;
  source: RegionSource;
  /** Whether the frontmost-app watcher is running (a phone is connected or the window asked). */
  watching: boolean;
}

export interface StripService {
  /** The strip to send now (slider values are current). */
  current(): StripMessage;
  preview(): StripPreview;
  /** `strip:*` / `fn:*` → what it does, against the CURRENT strip only. */
  resolve(id: string): StripTarget | undefined;
  /** Applies a slide; false when `id` is not a slider of the current strip. */
  slide(id: string, value: number): boolean;
  setProfile(config: StripConfig | undefined, images: ProfileImages): void;
  /** Watchers run while at least one holder is active (phones, the window's preview). */
  hold(reason: string, active: boolean): void;
  subscribe(listener: StripListener): () => void;
  /** Bytes of a frontmost-app icon this service served (for getImage). */
  imageBytes(hash: string): Buffer | undefined;
  /** Settles when no slider apply / icon load is running (tests). */
  idle(): Promise<void>;
  close(): void;
}

export interface StripServiceOptions {
  platform: Platform;
  deps: StripDeps;
  logger: { info(message: string): void; warn(message: string): void };
  config?: StripConfig;
  images?: ProfileImages;
}

const ICON_CACHE_SIZE = 32;

/** The strip message with slider values blanked: what decides whether a new `strip` is due. */
function structureKey(message: StripMessage): string {
  return JSON.stringify(message, (key, value: unknown) => (key === 'value' ? 0 : value));
}

export function createStripService(options: StripServiceOptions): StripService {
  const { platform, deps, logger } = options;
  let config = options.config ?? DEFAULT_STRIP_CONFIG;
  let images = options.images ?? NO_IMAGES;
  let app: FrontmostApp | null = null;
  const listeners = new Set<StripListener>();
  const holders = new Set<string>();
  let watching = false;
  let closed = false;
  const icons = new Map<string, AppIcon | null>(); // app path → icon (null: none), insertion-ordered LRU
  const iconLoads = new Set<Promise<unknown>>();

  const sliders = new Map<SliderId, SliderController>();
  for (const backend of deps.sliders ?? []) {
    const wireId = `strip:${backend.id}`;
    sliders.set(
      backend.id,
      createSliderController({
        backend,
        onValue: (value) => {
          if (composed.bindings.has(wireId)) for (const l of listeners) l.sliderValue(wireId, value);
        },
        onAvailable: () => recompose(),
        onError: (message) => logger.warn(`Slider ${message}`),
      }),
    );
  }

  const sliderStates = (): Map<SliderId, SliderState> => {
    const out = new Map<SliderId, SliderState>();
    for (const [id, c] of sliders) if (c.available()) out.set(id, { value: c.value(), step: c.step });
    return out;
  };

  const appImage = (): string | undefined => {
    const path = app?.path;
    return path ? (icons.get(path)?.hash ?? undefined) : undefined;
  };

  const compose = (): ComposedStrip =>
    composeStrip({ config, platform, app, images: images.byKey, sliders: sliderStates(), ...(appImage() ? { appImage: appImage()! } : {}) });

  let composed = compose();
  let lastKey = structureKey(composed.message);

  function recompose(): void {
    composed = compose();
    const key = structureKey(composed.message);
    if (key === lastKey) return;
    lastKey = key;
    for (const l of listeners) l.strip(composed.message);
  }

  const loadIcon = (path: string): void => {
    if (icons.has(path) || !deps.loadAppIcon) return;
    const job = deps
      .loadAppIcon(path)
      .catch(() => undefined)
      .then((icon) => {
        icons.set(path, icon ?? null);
        while (icons.size > ICON_CACHE_SIZE) icons.delete(icons.keys().next().value as string);
        if (!closed && app?.path === path) recompose();
      })
      .finally(() => iconLoads.delete(job));
    iconLoads.add(job);
  };

  const onFrontmost = (next: FrontmostApp): void => {
    if (sameApp(app, next)) return;
    app = next;
    if (next.path) {
      const cached = icons.get(next.path);
      if (cached !== undefined) {
        icons.delete(next.path); // refresh LRU position
        icons.set(next.path, cached);
      } else loadIcon(next.path);
    }
    recompose();
  };

  const updateWatching = (): void => {
    const want = holders.size > 0 && !closed && config.enabled;
    if (want === watching) return;
    watching = want;
    if (want) {
      deps.frontmost?.start(onFrontmost);
      deps.levels?.start((reading) => {
        for (const [id, value] of Object.entries(reading) as Array<[SliderId, number]>) sliders.get(id)?.reading(value);
      });
    } else {
      deps.frontmost?.stop();
      deps.levels?.stop();
    }
  };

  return {
    current: () => compose().message,
    preview: () => ({ message: compose().message, source: composed.source, watching }),
    resolve(id) {
      if (id.startsWith(FN_PREFIX)) {
        if (!composed.message.functionKeys) return undefined;
        const action = functionKeyAction(id);
        return action ? { kind: 'action', action, label: id.slice(FN_PREFIX.length).toUpperCase() } : undefined;
      }
      const binding = composed.bindings.get(id);
      if (!binding) return undefined;
      return binding.kind === 'slider' ? { kind: 'slider', slider: binding.slider } : { kind: 'action', action: binding.action, label: binding.label };
    },
    slide(id, value) {
      const binding = composed.bindings.get(id);
      if (!binding || binding.kind !== 'slider') return false;
      sliders.get(binding.slider)?.slide(value);
      return true;
    },
    setProfile(next, nextImages) {
      config = next ?? DEFAULT_STRIP_CONFIG;
      images = nextImages;
      updateWatching();
      recompose();
    },
    hold(reason, active) {
      if (active) holders.add(reason);
      else holders.delete(reason);
      updateWatching();
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    imageBytes(hash) {
      for (const icon of icons.values()) if (icon?.hash === hash) return icon.bytes;
      return undefined;
    },
    async idle() {
      await Promise.all([...iconLoads, ...[...sliders.values()].map((s) => s.idle())]);
    },
    close() {
      closed = true;
      holders.clear();
      updateWatching();
      listeners.clear();
    },
  };
}
