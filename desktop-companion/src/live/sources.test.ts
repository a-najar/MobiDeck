import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import type { Command } from '../actions/types.ts';
import type { OutputResult } from './process.ts';
import { cpuOverride, createCpuSampler } from './sources/cpu.ts';
import { memoryOverride, parseVmStat, systemMemoryReader } from './sources/memory.ts';
import { batteryOverride, parsePmsetBatt, parseWindowsBattery, systemBatteryReader } from './sources/battery.ts';
import { clockOverride, formatClock, msUntilNextTick } from './sources/clock.ts';
import { artworkKey, createNowPlayingSource, isSpotifyArtworkUrl, parseNowPlaying, systemNowPlaying } from './sources/now-playing.ts';
import type { NowPlaying, NowPlayingReader } from './sources/now-playing.ts';
import { macMailApp, parseCount, systemUnreadMail, unreadMailOverride } from './sources/unread-mail.ts';

/** A runner that records commands and answers from a script; nothing is spawned. */
function fakeRunner(answer: (command: Command) => OutputResult) {
  const calls: Command[] = [];
  return {
    calls,
    run: async (command: Command): Promise<OutputResult> => {
      calls.push(command);
      return answer(command);
    },
  };
}

describe('cpu', () => {
  it('reports the busy share since the previous sample (the first one since boot)', () => {
    const samples = [
      { idle: 900, total: 1000 },
      { idle: 950, total: 1200 },
      { idle: 950, total: 1200 },
    ];
    const sample = createCpuSampler(() => samples.shift()!);
    assert.ok(Math.abs(sample()! - 0.1) < 1e-9);
    assert.equal(sample(), 0.75);
    assert.equal(sample(), undefined, 'no ticks elapsed');
    assert.deepEqual(cpuOverride('k', 0.374), { id: 'k', caption: '37%', value: 0.374 });
    assert.deepEqual(cpuOverride('k', undefined), { id: 'k', caption: '…' });
  });
});

describe('memory', () => {
  const VM_STAT = `Mach Virtual Memory Statistics: (page size of 16384 bytes)
Pages free:                               12345.
Pages active:                            100000.
Pages inactive:                           90000.
Pages wired down:                         50000.
Pages occupied by compressor:             10000.
`;
  it('vm_stat: active + wired + compressed pages', () => {
    assert.equal(parseVmStat(VM_STAT), 160000 * 16384);
    assert.equal(parseVmStat('nonsense'), undefined);
  });

  it('macOS reads vm_stat; anything unreadable falls back to the os module', async () => {
    const ok = fakeRunner(() => ({ code: 0, stdout: VM_STAT }));
    const reading = await systemMemoryReader('mac', ok.run)();
    assert.equal(ok.calls[0]?.file, '/usr/bin/vm_stat');
    assert.ok(reading && reading.used <= reading.total);
    const broken = fakeRunner(() => ({ code: -1, stdout: '' }));
    const fallback = await systemMemoryReader('mac', broken.run)();
    assert.ok(fallback && fallback.total > 0);
    const none = fakeRunner(() => ({ code: 0, stdout: '' }));
    await systemMemoryReader('windows', none.run)();
    assert.equal(none.calls.length, 0, 'Windows uses the os module only');
  });

  it('override: percent + GB as caption, fraction as gauge', () => {
    const gib = 1024 ** 3;
    assert.deepEqual(memoryOverride('m', { total: 16 * gib, used: 8 * gib }), { id: 'm', caption: '50% · 8.0 GB', value: 0.5 });
    assert.deepEqual(memoryOverride('m', undefined), { id: 'm', caption: 'Not available' });
  });
});

describe('battery', () => {
  it('parses pmset on battery, charging and on a desktop Mac', () => {
    assert.deepEqual(parsePmsetBatt("Now drawing from 'Battery Power'\n -InternalBattery-0 (id=4653155)\t84%; discharging; 5:12 remaining present: true\n"), { level: 0.84, pluggedIn: false, charging: false });
    assert.deepEqual(parsePmsetBatt("Now drawing from 'AC Power'\n -InternalBattery-0 (id=4653155)\t42%; charging; 1:02 remaining present: true\n"), { level: 0.42, pluggedIn: true, charging: true });
    assert.deepEqual(parsePmsetBatt("Now drawing from 'AC Power'\n -InternalBattery-0 (id=1)\t100%; charged; 0:00 remaining present: true\n"), { level: 1, pluggedIn: true, charging: false });
    assert.equal(parsePmsetBatt("Now drawing from 'AC Power'\n"), undefined, 'no battery');
  });

  it('parses Win32_Battery output', () => {
    assert.deepEqual(parseWindowsBattery('77;2\r\n'), { level: 0.77, pluggedIn: true, charging: false });
    assert.deepEqual(parseWindowsBattery('30;6'), { level: 0.3, pluggedIn: true, charging: true });
    assert.deepEqual(parseWindowsBattery('55;1'), { level: 0.55, pluggedIn: false, charging: false });
    assert.equal(parseWindowsBattery(''), undefined);
  });

  it('runs pmset on macOS, PowerShell on Windows', async () => {
    const mac = fakeRunner(() => ({ code: 0, stdout: "Now drawing from 'Battery Power'\n -InternalBattery-0\t50%; discharging;" }));
    assert.deepEqual(await systemBatteryReader('mac', mac.run)(), { level: 0.5, pluggedIn: false, charging: false });
    assert.deepEqual(mac.calls[0]?.args, ['-g', 'batt']);
    const win = fakeRunner(() => ({ code: 0, stdout: '10;2' }));
    assert.equal((await systemBatteryReader('windows', win.run)())?.level, 0.1);
    assert.equal(win.calls[0]?.file, 'powershell.exe');
    assert.equal(await systemBatteryReader('unsupported', win.run)(), undefined);
  });

  it('override: level as caption and gauge, icon follows the power source', () => {
    assert.deepEqual(batteryOverride('b', { level: 0.84, pluggedIn: false, charging: false }), { id: 'b', caption: '84%', value: 0.84, icon: 'battery' });
    assert.deepEqual(batteryOverride('b', { level: 0.4, pluggedIn: true, charging: true }), { id: 'b', caption: '40% · charging', value: 0.4, icon: 'battery-charging' });
    assert.deepEqual(batteryOverride('b', undefined), { id: 'b', caption: 'No battery' });
  });
});

describe('clock', () => {
  const at = new Date(2026, 11, 1, 14, 5, 9, 250); // Tue 1 Dec 2026, 14:05:09.250 local

  it('formats 24h / 12h, with or without seconds', () => {
    assert.deepEqual(formatClock(at), { time: '14:05', date: 'Tue 1 Dec' });
    assert.equal(formatClock(at, '12h').time, '2:05 PM');
    assert.equal(formatClock(at, '24h', true).time, '14:05:09');
    assert.equal(formatClock(new Date(2026, 0, 4, 0, 7), '12h').time, '12:07 AM');
    assert.deepEqual(clockOverride('c', at), { id: 'c', label: '14:05', caption: 'Tue 1 Dec' });
  });

  it('wakes on the next minute (or second)', () => {
    assert.equal(msUntilNextTick(at, false), 50_750);
    assert.equal(msUntilNextTick(at, true), 750);
  });
});

describe('now playing', () => {
  it('parses the JXA answer and trusts only Spotify CDN artwork URLs', () => {
    assert.equal(parseNowPlaying(''), undefined);
    assert.equal(parseNowPlaying('{nope'), undefined);
    assert.equal(parseNowPlaying('{"app":"VLC","playing":true}'), undefined);
    assert.deepEqual(parseNowPlaying('{"app":"Spotify","playing":true,"title":"Song","artist":"Band","artworkUrl":"https://i.scdn.co/image/ab67"}'), {
      app: 'Spotify', playing: true, title: 'Song', artist: 'Band', artworkUrl: 'https://i.scdn.co/image/ab67',
    });
    assert.equal(parseNowPlaying('{"app":"Spotify","playing":true,"title":"S","artist":"B","artworkUrl":"http://evil.example/x"}')?.artworkUrl, undefined);
    assert.equal(isSpotifyArtworkUrl('https://mosaic.scdn.co/640/x'), true);
    assert.equal(isSpotifyArtworkUrl('https://scdn.co.evil.example/x'), false);
    assert.equal(isSpotifyArtworkUrl('file:///etc/passwd'), false);
  });

  it('is macOS only; reads with JXA that never launches a player', async () => {
    const runner = fakeRunner(() => ({ code: 0, stdout: '' }));
    assert.equal(systemNowPlaying('windows', runner.run, undefined), undefined);
    const reader = systemNowPlaying('mac', runner.run, undefined);
    assert.ok(reader);
    assert.equal(await reader.read(), undefined);
    const script = runner.calls[0]?.args.join(' ') ?? '';
    assert.match(script, /\.running\(\)/);
    assert.doesNotMatch(script, /activate|launch|\.play\(/);
  });

  it('builds overrides and fetches artwork once per track', async () => {
    const art = Buffer.from('png-bytes');
    let track: NowPlaying | undefined = { app: 'Music', playing: true, title: 'A', artist: 'B' };
    let fetched = 0;
    const reader: NowPlayingReader = {
      read: async () => track,
      artwork: async () => {
        fetched++;
        return art;
      },
    };
    const tick = createNowPlayingSource(reader);
    const first = await tick('np', true);
    assert.equal(first.label, 'A');
    assert.equal(first.caption, 'B');
    assert.equal(first.icon, 'music');
    assert.equal(first.image?.length, 64);
    assert.equal(first.imageBytes, art);
    await tick('np', true);
    assert.equal(fetched, 1, 'same track: cached');
    track = { ...track, playing: false };
    const paused = await tick('np', true);
    assert.equal(paused.caption, 'Paused · B');
    assert.equal(paused.icon, 'pause');
    assert.equal(fetched, 1);
    assert.equal((await tick('np', false)).image, undefined, 'artwork off');
    track = undefined;
    assert.deepEqual(await tick('np', true), { id: 'np', caption: 'Not playing' });
    assert.deepEqual(await createNowPlayingSource(undefined)('np', true), { id: 'np', caption: 'Not available' });
    assert.notEqual(artworkKey({ app: 'Music', playing: true, title: 'A', artist: 'B' }), artworkKey({ app: 'Music', playing: true, title: 'A', artist: 'C' }));
  });
});

describe('unread mail', () => {
  it('maps known apps and parses counts', () => {
    assert.equal(macMailApp(undefined), 'Mail');
    assert.equal(macMailApp('outlook'), 'Microsoft Outlook');
    assert.equal(macMailApp('Thunderbird'), undefined);
    assert.equal(parseCount('12\n'), 12);
    assert.equal(parseCount(''), undefined);
    assert.equal(parseCount('-1'), undefined);
  });

  it('asks only a known, running app; the name travels in the environment', async () => {
    const runner = fakeRunner(() => ({ code: 0, stdout: '7\n' }));
    const read = systemUnreadMail('mac', runner.run);
    assert.ok(read);
    assert.equal(await read(undefined), 7);
    assert.deepEqual(runner.calls[0]?.env, { MD_APP: 'Mail' });
    assert.doesNotMatch(runner.calls[0]?.args.join(' ') ?? '', /Mail/);
    assert.equal(await read('Thunderbird'), undefined);
    assert.equal(runner.calls.length, 1, 'unknown app: nothing run');
    const win = systemUnreadMail('windows', runner.run);
    assert.equal(await win?.('Mail'), undefined, 'Windows: Outlook only');
    assert.equal(await win?.('Outlook'), 7);
    assert.equal(systemUnreadMail('unsupported', runner.run), undefined);
  });

  it('override: badge + caption', () => {
    assert.deepEqual(unreadMailOverride('m', 3, true), { id: 'm', caption: '3 unread', badge: 3 });
    assert.deepEqual(unreadMailOverride('m', 0, true), { id: 'm', caption: 'No unread', badge: 0 });
    assert.deepEqual(unreadMailOverride('m', undefined, true), { id: 'm', caption: 'Not running' });
    assert.deepEqual(unreadMailOverride('m', undefined, false), { id: 'm', caption: 'Not available' });
  });
});
