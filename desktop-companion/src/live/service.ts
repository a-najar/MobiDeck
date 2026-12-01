// v1.4 live keys + toggles + meeting state (track T1).
//
// Contract:
// - `setProfile` is called with every applied profile (also on start). The service starts/stops the
//   sources the profile's `live` / `toggle` keys need, and writes their overrides to the hub.
// - Sources run only while `hold('phones', true)` (a phone is connected) or the window previews.
// - `pressToggle` is called by the server for a tap on a `toggle` key; it flips the state (running
//   the toggle's actions through the injected executor) and pushes `{ id, on }` to the hub.
// - All OS access is injected (see LiveDeps) so tests never touch the computer.
//
// Behaviour:
// - Each live key refreshes on its own timer (`live.intervalMs`, else the source's default; a clock
//   flips exactly on the minute / second). A tick waits for its reader, so a slow reader never
//   piles up processes.
// - Readable toggles are polled every TOGGLE_POLL_MS (one read per builtin, shared by its keys) and
//   re-read right after a press. Unreadable ones are stateless: the key is never lit. Custom
//   on/off toggles are tracked here (start off; a failed action doesn't flip them).
// - An override is pushed only when it changed. Only keys present in the current profile get one
//   (the server further filters per layout), and every override this service wrote is cleared when
//   the sources stop or the key leaves the profile.
// - A key that is both `toggle` and `live` is treated as a toggle.

import type { CommandExecutor } from '../actions/executor.ts';
import type { Action, Platform } from '../actions/types.ts';
import { NOT_AVAILABLE, buildCommands } from '../actions/build-commands.ts';
import type { ConfigKey, ProfileConfig } from '../config.ts';
import type { KeyStateHub, KeyStateUpdate } from '../keystate/hub.ts';
import type { LiveKeyConfig, LiveSourceId, ToggleBuiltinId, ToggleConfig } from './config.ts';
import type { BatteryReader } from './sources/battery.ts';
import { batteryOverride } from './sources/battery.ts';
import { clockOverride, msUntilNextTick } from './sources/clock.ts';
import type { CpuTimesReader } from './sources/cpu.ts';
import { cpuOverride, createCpuSampler, readCpuTimes } from './sources/cpu.ts';
import type { MemoryReader } from './sources/memory.ts';
import { memoryOverride } from './sources/memory.ts';
import type { NowPlayingReader } from './sources/now-playing.ts';
import { createNowPlayingSource } from './sources/now-playing.ts';
import type { UnreadMailReader } from './sources/unread-mail.ts';
import { unreadMailOverride } from './sources/unread-mail.ts';
import type { ToggleBackends } from './toggles.ts';

export interface PressOutcome {
  ok: boolean;
  message?: string;
}

/** Readers behind the live sources. A missing one makes its keys say "Not available". */
export interface LiveSources {
  cpuTimes: CpuTimesReader;
  memory: MemoryReader;
  battery: BatteryReader;
  nowPlaying: NowPlayingReader;
  unreadMail: UnreadMailReader;
}

export type LiveTimer = (fn: () => void, ms: number) => { cancel(): void };

/** OS readers the sources need; every one is optional and injected (fakes in tests). */
export interface LiveDeps {
  executor?: CommandExecutor;
  now?: () => Date;
  /** Live key readers. `cpuTimes` defaults to os.cpus(); the rest default to "Not available". */
  sources?: Partial<LiveSources>;
  /** Toggle builtins this computer supports. A missing one answers "Not available". */
  toggles?: ToggleBackends;
  setTimer?: LiveTimer;
  logger?: { warn(message: string): void };
}

export interface LiveKeyService {
  setProfile(config: ProfileConfig): void;
  /** Sources run while at least one holder is active. */
  hold(reason: string, active: boolean): void;
  pressToggle(key: ConfigKey): Promise<PressOutcome>;
  close(): void;
}

export interface LiveKeyServiceOptions {
  hub: KeyStateHub;
  platform: Platform;
  deps?: LiveDeps;
}

export const DEFAULT_LIVE_INTERVAL_MS: Readonly<Record<LiveSourceId, number>> = {
  cpu: 2000,
  memory: 5000,
  battery: 30_000,
  clock: 1000,
  nowPlaying: 3000,
  unreadMail: 30_000,
};
export const TOGGLE_POLL_MS = 2000;
/** Second look after a press: apps (Zoom, macOS) take a moment to apply it. */
export const TOGGLE_RECHECK_MS = 700;

const defaultTimer: LiveTimer = (fn, ms) => {
  const t = setTimeout(fn, ms);
  t.unref?.();
  return { cancel: () => clearTimeout(t) };
};

interface LiveEntry {
  id: string;
  live: LiveKeyConfig;
}

interface ToggleEntry {
  id: string;
  toggle: ToggleConfig;
}

/** What a toggle key shows: lit (with the on look) / off / no state. */
export function toggleOverride(id: string, toggle: ToggleConfig, on: boolean | undefined): KeyStateUpdate {
  if (on === undefined) return { id };
  if (!on) return { id, on: false };
  return { id, on: true, ...(toggle.onLabel ? { label: toggle.onLabel } : {}), ...(toggle.onIcon ? { icon: toggle.onIcon } : {}) };
}

function profileEntries(config: ProfileConfig): { live: LiveEntry[]; toggles: ToggleEntry[] } {
  const live: LiveEntry[] = [];
  const toggles: ToggleEntry[] = [];
  for (const page of config.pages) {
    for (const key of page.keys) {
      if (key.toggle) toggles.push({ id: key.id, toggle: key.toggle });
      else if (key.live) live.push({ id: key.id, live: key.live });
    }
  }
  return { live, toggles };
}

export function createLiveKeyService(options: LiveKeyServiceOptions): LiveKeyService {
  const { hub, platform } = options;
  const deps = options.deps ?? {};
  const now = deps.now ?? (() => new Date());
  const setTimer = deps.setTimer ?? defaultTimer;
  const sources = deps.sources ?? {};
  const toggles = deps.toggles ?? {};

  let liveEntries: LiveEntry[] = [];
  let toggleEntries: ToggleEntry[] = [];
  const holders = new Set<string>();
  let running = false;
  let closed = false;
  /** Bumped on every start/stop/profile change: late results of an older run are dropped. */
  let generation = 0;
  const timers = new Set<{ cancel(): void }>();
  /** id → JSON of the override last pushed (also the set of keys this service owns in the hub). */
  const lastSent = new Map<string, string>();
  /** Custom toggles: state tracked here. */
  const tracked = new Map<string, boolean>();
  /** Builtin toggles: last state read, by builtin. */
  const builtinState = new Map<ToggleBuiltinId, boolean | undefined>();

  const push = (update: KeyStateUpdate): void => {
    const { imageBytes: _bytes, ...wire } = update;
    const json = JSON.stringify(wire);
    if (lastSent.get(update.id) === json) return;
    lastSent.set(update.id, json);
    hub.set([update]);
  };

  const clearOwned = (ids: readonly string[]): void => {
    if (ids.length === 0) return;
    for (const id of ids) lastSent.delete(id);
    hub.set(ids.map((id) => ({ id })));
  };

  const later = (ms: number, fn: () => void): void => {
    const timer = setTimer(() => {
      timers.delete(timer);
      fn();
    }, ms);
    timers.add(timer);
  };

  const warn = (message: string): void => deps.logger?.warn(message);

  // ---- live keys ----

  const makeTicker = (entry: LiveEntry): (() => Promise<KeyStateUpdate>) => {
    const { id, live } = entry;
    switch (live.source) {
      case 'cpu': {
        const sample = createCpuSampler(sources.cpuTimes ?? readCpuTimes);
        return async () => cpuOverride(id, sample());
      }
      case 'memory':
        return async () => (sources.memory ? memoryOverride(id, await sources.memory()) : { id, caption: 'Not available' });
      case 'battery':
        return async () => (sources.battery ? batteryOverride(id, await sources.battery()) : { id, caption: 'Not available' });
      case 'clock':
        return async () => clockOverride(id, now(), live.format, live.seconds);
      case 'nowPlaying': {
        const tick = createNowPlayingSource(sources.nowPlaying);
        return () => tick(id, live.artwork !== false);
      }
      case 'unreadMail': {
        const read = sources.unreadMail;
        return async () => unreadMailOverride(id, read ? await read(live.app) : undefined, read !== undefined);
      }
    }
  };

  const nextDelay = (live: LiveKeyConfig): number => {
    if (live.intervalMs !== undefined) return live.intervalMs;
    if (live.source === 'clock') return msUntilNextTick(now(), live.seconds === true);
    return DEFAULT_LIVE_INTERVAL_MS[live.source];
  };

  const runLive = (entry: LiveEntry, gen: number): void => {
    const tick = makeTicker(entry);
    const loop = async (): Promise<void> => {
      if (gen !== generation) return;
      let update: KeyStateUpdate;
      try {
        update = await tick();
      } catch (error) {
        warn(`Live key "${entry.id}" (${entry.live.source}) failed: ${(error as Error).message}`);
        update = { id: entry.id, caption: 'Not available' };
      }
      if (gen !== generation) return;
      push(update);
      later(nextDelay(entry.live), () => void loop());
    };
    void loop();
  };

  // ---- toggles ----

  const pushBuiltin = (builtin: ToggleBuiltinId, on: boolean | undefined): void => {
    builtinState.set(builtin, on);
    for (const entry of toggleEntries) {
      if ('builtin' in entry.toggle && entry.toggle.builtin === builtin) push(toggleOverride(entry.id, entry.toggle, on));
    }
  };

  const readBuiltin = async (builtin: ToggleBuiltinId): Promise<boolean | undefined> => {
    const read = toggles[builtin]?.read;
    if (!read) return undefined;
    try {
      return await read();
    } catch (error) {
      warn(`Reading toggle "${builtin}" failed: ${(error as Error).message}`);
      return undefined;
    }
  };

  const refreshBuiltin = async (builtin: ToggleBuiltinId, gen: number): Promise<void> => {
    const on = await readBuiltin(builtin);
    if (gen === generation && running) pushBuiltin(builtin, on);
  };

  const usedBuiltins = (): ToggleBuiltinId[] => [
    ...new Set(toggleEntries.flatMap((e) => ('builtin' in e.toggle ? [e.toggle.builtin] : []))),
  ];

  const runToggles = (gen: number): void => {
    for (const entry of toggleEntries) {
      if (!('builtin' in entry.toggle)) push(toggleOverride(entry.id, entry.toggle, tracked.get(entry.id) ?? false));
    }
    const readable = usedBuiltins().filter((b) => toggles[b]?.read !== undefined);
    if (readable.length === 0) return;
    const loop = async (): Promise<void> => {
      if (gen !== generation) return;
      await Promise.all(readable.map((b) => refreshBuiltin(b, gen)));
      if (gen === generation) later(TOGGLE_POLL_MS, () => void loop());
    };
    void loop();
  };

  // ---- lifecycle ----

  const cancelTimers = (): void => {
    for (const timer of timers) timer.cancel();
    timers.clear();
  };

  const start = (): void => {
    running = true;
    const gen = ++generation;
    for (const entry of liveEntries) runLive(entry, gen);
    runToggles(gen);
  };

  const stop = (): void => {
    running = false;
    generation++;
    cancelTimers();
    builtinState.clear();
    clearOwned([...lastSent.keys()]);
  };

  const shouldRun = (): boolean => !closed && holders.size > 0 && liveEntries.length + toggleEntries.length > 0;

  const reconcile = (): void => {
    if (running) stop();
    if (shouldRun()) start();
  };

  const runAction = async (action: Action): Promise<PressOutcome> => {
    if (!deps.executor) return { ok: false, message: NOT_AVAILABLE };
    const built = buildCommands(action, platform);
    if (!built.ok) return { ok: false, message: built.message };
    const result = await deps.executor.run(built.commands);
    return result.message === undefined ? { ok: result.ok } : { ok: result.ok, message: result.message };
  };

  return {
    setProfile(config) {
      const next = profileEntries(config);
      liveEntries = next.live;
      toggleEntries = next.toggles;
      const custom = new Set(toggleEntries.filter((e) => !('builtin' in e.toggle)).map((e) => e.id));
      for (const id of tracked.keys()) if (!custom.has(id)) tracked.delete(id);
      const ids = new Set([...liveEntries, ...toggleEntries].map((e) => e.id));
      clearOwned([...lastSent.keys()].filter((id) => !ids.has(id)));
      // Restart so each key runs with its new settings (and a changed key gets a fresh value).
      if (running) {
        running = false;
        generation++;
        cancelTimers();
      }
      if (shouldRun()) start();
    },
    hold(reason, active) {
      if (active) holders.add(reason);
      else holders.delete(reason);
      if (shouldRun() !== running) reconcile();
    },
    async pressToggle(key) {
      const toggle = key.toggle;
      if (!toggle) return { ok: false, message: 'This key is not a toggle' };
      if ('builtin' in toggle) {
        const backend = toggles[toggle.builtin];
        if (!backend) return { ok: false, message: NOT_AVAILABLE };
        const outcome = await backend.press(builtinState.get(toggle.builtin));
        if (outcome.ok && backend.read && running) {
          const gen = generation;
          await refreshBuiltin(toggle.builtin, gen);
          later(TOGGLE_RECHECK_MS, () => void refreshBuiltin(toggle.builtin, gen));
        }
        return outcome;
      }
      const current = tracked.get(key.id) ?? false;
      const outcome = await runAction(current ? toggle.off : toggle.on);
      if (outcome.ok) {
        tracked.set(key.id, !current);
        if (running) push(toggleOverride(key.id, toggle, !current));
      }
      return outcome;
    },
    close() {
      if (closed) return;
      if (running) stop();
      closed = true;
      cancelTimers();
    },
  };
}
