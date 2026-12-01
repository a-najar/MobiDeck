import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import type { Command } from '../actions/types.ts';
import type { CommandExecutor } from '../actions/executor.ts';
import { NOT_AVAILABLE } from '../actions/build-commands.ts';
import { findKey, validateProfileConfig } from '../config.ts';
import type { ConfigKey, ProfileConfig } from '../config.ts';
import { createKeyStateHub } from '../keystate/hub.ts';
import type { KeyStateMessage } from '../protocol.ts';
import { TOGGLE_POLL_MS, createLiveKeyService, toggleOverride } from './service.ts';
import type { LiveDeps } from './service.ts';
import type { ToggleBackend } from './toggles.ts';

const flush = (): Promise<void> => new Promise((resolve) => setImmediate(resolve));

function fakeTimers() {
  const pending: Array<{ fn: () => void; ms: number; cancelled: boolean }> = [];
  return {
    pending,
    setTimer(fn: () => void, ms: number) {
      const timer = { fn, ms, cancelled: false };
      pending.push(timer);
      return {
        cancel() {
          timer.cancelled = true;
        },
      };
    },
    active: () => pending.filter((t) => !t.cancelled),
    async fire(): Promise<void> {
      const due = pending.splice(0);
      for (const t of due) if (!t.cancelled) t.fn();
      await flush();
      await flush();
    },
  };
}

function profile(keys: Array<Record<string, unknown>>): ProfileConfig {
  const result = validateProfileConfig({ name: 'T', columns: 4, rows: 2, pages: [{ id: 'p', name: 'P', keys: keys.map((k, slot) => ({ slot, label: k['id'], ...k })) }] });
  assert.ok(result.ok, JSON.stringify(result));
  return result.config;
}

function setup(deps: Partial<LiveDeps> = {}) {
  const hub = createKeyStateHub({ minIntervalMs: 0 });
  const messages: KeyStateMessage[] = [];
  hub.subscribe((m) => messages.push(m));
  const timers = fakeTimers();
  const ran: Command[][] = [];
  const executor: CommandExecutor = {
    run: async (commands) => {
      ran.push(commands);
      return { ok: true };
    },
  };
  const service = createLiveKeyService({
    hub,
    platform: 'mac',
    deps: { executor, now: () => new Date(2026, 11, 1, 9, 30, 15), setTimer: timers.setTimer, ...deps },
  });
  return { hub, messages, timers, ran, service };
}

const key = (config: ProfileConfig, id: string): ConfigKey => findKey(config, id)!;

describe('live key service', () => {
  it('runs nothing until a phone (or the window) holds it, and clears its overrides on release', async () => {
    const t = setup({ sources: { cpuTimes: () => ({ idle: 50, total: 100 }) } });
    t.service.setProfile(profile([{ id: 'cpu', live: { source: 'cpu' } }, { id: 'clock', live: { source: 'clock' } }]));
    await flush();
    assert.equal(t.messages.length, 0);
    t.service.hold('phones', true);
    await flush();
    assert.deepEqual(t.hub.snapshot(), [
      { id: 'cpu', caption: '50%', value: 0.5 },
      { id: 'clock', label: '09:30', caption: 'Tue 1 Dec' },
    ]);
    t.service.hold('window', true);
    t.service.hold('phones', false);
    assert.equal(t.hub.snapshot().length, 2, 'still held by the window');
    t.service.hold('window', false);
    assert.deepEqual(t.hub.snapshot(), []);
    assert.equal(t.timers.active().length, 0, 'no timer left');
    t.service.close();
  });

  it('refreshes on each key\'s interval and pushes only changes', async () => {
    let busy = 0;
    let total = 0;
    const t = setup({
      sources: {
        cpuTimes: () => {
          total += 100;
          return { idle: total - busy, total };
        },
      },
    });
    t.service.setProfile(profile([{ id: 'cpu', live: { source: 'cpu', intervalMs: 5000 } }]));
    t.service.hold('phones', true);
    await flush();
    assert.equal(t.timers.active()[0]?.ms, 5000);
    const before = t.messages.length;
    await t.timers.fire(); // same load (0%) → nothing new
    assert.equal(t.messages.length, before);
    busy = 50;
    await t.timers.fire();
    assert.deepEqual(t.hub.snapshot(), [{ id: 'cpu', caption: '50%', value: 0.5 }]);
    t.service.close();
  });

  it('a clock wakes on the next minute', async () => {
    const t = setup();
    t.service.setProfile(profile([{ id: 'clock', live: { source: 'clock' } }]));
    t.service.hold('phones', true);
    await flush();
    assert.equal(t.timers.active()[0]?.ms, 45_000);
    t.service.close();
  });

  it('sources without a reader say "Not available"; a throwing reader does too', async () => {
    const t = setup({ sources: { battery: async () => Promise.reject(new Error('boom')) } });
    t.service.setProfile(profile([{ id: 'mem', live: { source: 'memory' } }, { id: 'bat', live: { source: 'battery' } }, { id: 'np', live: { source: 'nowPlaying' } }]));
    t.service.hold('phones', true);
    await flush();
    await flush();
    assert.deepEqual(t.hub.snapshot().map((s) => s.caption), ['Not available', 'Not available', 'Not available']);
    t.service.close();
  });

  it('serves now-playing artwork through the hub', async () => {
    const art = Buffer.from('artwork');
    const t = setup({
      sources: {
        nowPlaying: { read: async () => ({ app: 'Spotify', playing: true, title: 'Song', artist: 'Band' }), artwork: async () => art },
      },
    });
    t.service.setProfile(profile([{ id: 'np', live: { source: 'nowPlaying' } }]));
    t.service.hold('phones', true);
    await flush();
    await flush();
    const [state] = t.hub.snapshot();
    assert.equal(state?.label, 'Song');
    assert.ok(state?.image);
    assert.equal(t.hub.imageBytes(state.image), art);
    t.service.close();
  });

  it('a profile change clears keys that are gone and restarts the rest', async () => {
    const t = setup();
    const first = profile([{ id: 'a', live: { source: 'clock' } }, { id: 'b', live: { source: 'clock', format: '12h' } }]);
    t.service.setProfile(first);
    t.service.hold('phones', true);
    await flush();
    assert.equal(t.hub.snapshot().length, 2);
    t.service.setProfile(profile([{ id: 'b', live: { source: 'clock' } }]));
    await flush();
    assert.deepEqual(t.hub.snapshot(), [{ id: 'b', label: '09:30', caption: 'Tue 1 Dec' }]);
    t.service.setProfile(profile([{ id: 'plain', action: { type: 'text', text: 'x' } }]));
    assert.deepEqual(t.hub.snapshot(), []);
    assert.equal(t.timers.active().length, 0);
    t.service.close();
  });

  it('reads builtin toggles once per builtin, polls them, and lights keys with the on look', async () => {
    let muted = false;
    let reads = 0;
    const presses: Array<boolean | undefined> = [];
    const mute: ToggleBackend = {
      read: async () => {
        reads++;
        return muted;
      },
      press: async (current) => {
        presses.push(current);
        muted = !muted;
        return { ok: true };
      },
    };
    const t = setup({ toggles: { mute } });
    const config = profile([
      { id: 'm1', toggle: { builtin: 'mute', onLabel: 'Muted', onIcon: 'mute' } },
      { id: 'm2', toggle: { builtin: 'mute' } },
    ]);
    t.service.setProfile(config);
    t.service.hold('phones', true);
    await flush();
    assert.equal(reads, 1, 'one read shared by both keys');
    assert.deepEqual(t.hub.snapshot(), [{ id: 'm1', on: false }, { id: 'm2', on: false }]);
    assert.ok(t.timers.active().some((x) => x.ms === TOGGLE_POLL_MS));

    assert.deepEqual(await t.service.pressToggle(key(config, 'm1')), { ok: true });
    assert.deepEqual(presses, [false], 'the press is told the last state');
    assert.deepEqual(t.hub.snapshot(), [{ id: 'm1', on: true, label: 'Muted', icon: 'mute' }, { id: 'm2', on: true }]);

    muted = false; // changed on the computer itself
    await t.timers.fire();
    assert.deepEqual(t.hub.snapshot(), [{ id: 'm1', on: false }, { id: 'm2', on: false }]);
    t.service.close();
  });

  it('stateless builtins never light up; missing builtins answer "not available"', async () => {
    const t = setup({ toggles: { meetingHand: { press: async () => ({ ok: true }) } } });
    const config = profile([{ id: 'hand', toggle: { builtin: 'meetingHand' } }, { id: 'dnd', toggle: { builtin: 'doNotDisturb' } }]);
    t.service.setProfile(config);
    t.service.hold('phones', true);
    await flush();
    assert.deepEqual(await t.service.pressToggle(key(config, 'hand')), { ok: true });
    assert.deepEqual(t.hub.snapshot(), []);
    assert.deepEqual(await t.service.pressToggle(key(config, 'dnd')), { ok: false, message: NOT_AVAILABLE });
    t.service.close();
  });

  it('custom toggles run on/off alternately, track their state, and survive a reload', async () => {
    const t = setup();
    const config = profile([{ id: 'c', toggle: { on: { type: 'text', text: 'on' }, off: { type: 'text', text: 'off' }, onLabel: 'ON' } }]);
    t.service.setProfile(config);
    t.service.hold('phones', true);
    await flush();
    assert.deepEqual(t.hub.snapshot(), [{ id: 'c', on: false }]);
    await t.service.pressToggle(key(config, 'c'));
    assert.equal(t.ran[0]?.[0]?.env['MD_TEXT'], 'on');
    assert.deepEqual(t.hub.snapshot(), [{ id: 'c', on: true, label: 'ON' }]);
    t.service.setProfile(config);
    assert.deepEqual(t.hub.snapshot(), [{ id: 'c', on: true, label: 'ON' }]);
    await t.service.pressToggle(key(config, 'c'));
    assert.equal(t.ran[1]?.[0]?.env['MD_TEXT'], 'off');
    assert.deepEqual(t.hub.snapshot(), [{ id: 'c', on: false }]);
    t.service.close();
  });

  it('a failed custom action does not flip the toggle; a non-toggle key is refused', async () => {
    const hub = createKeyStateHub({ minIntervalMs: 0 });
    const service = createLiveKeyService({
      hub,
      platform: 'mac',
      deps: { executor: { run: async () => ({ ok: false, message: 'nope' }) }, setTimer: fakeTimers().setTimer },
    });
    const config = profile([{ id: 'c', toggle: { on: { type: 'text', text: 'on' }, off: { type: 'text', text: 'off' } } }, { id: 'x', action: { type: 'text', text: 'x' } }]);
    service.setProfile(config);
    service.hold('phones', true);
    assert.deepEqual(await service.pressToggle(key(config, 'c')), { ok: false, message: 'nope' });
    assert.deepEqual(hub.snapshot(), [{ id: 'c', on: false }]);
    assert.equal((await service.pressToggle(key(config, 'x'))).ok, false);
    service.close();
  });

  it('toggleOverride', () => {
    assert.deepEqual(toggleOverride('k', { builtin: 'mute', onLabel: 'M', onIcon: 'mute' }, undefined), { id: 'k' });
    assert.deepEqual(toggleOverride('k', { builtin: 'mute', onLabel: 'M' }, false), { id: 'k', on: false });
    assert.deepEqual(toggleOverride('k', { builtin: 'mute', onLabel: 'M' }, true), { id: 'k', on: true, label: 'M' });
  });

  it('a key that is both toggle and live is a toggle; close stops everything', async () => {
    const t = setup({ toggles: { keepAwake: { read: async () => true, press: async () => ({ ok: true }) } } });
    t.service.setProfile(profile([{ id: 'k', toggle: { builtin: 'keepAwake' }, live: { source: 'clock' } }]));
    t.service.hold('phones', true);
    await flush();
    assert.deepEqual(t.hub.snapshot(), [{ id: 'k', on: true }]);
    t.service.close();
    assert.deepEqual(t.hub.snapshot(), []);
    t.service.hold('phones', true);
    await flush();
    assert.deepEqual(t.hub.snapshot(), [], 'closed services stay stopped');
  });
});
