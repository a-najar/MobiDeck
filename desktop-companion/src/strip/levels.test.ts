import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  MAC_LEVELS_JXA,
  createLevelsSource,
  levelsCommand,
  macBrightnessCommand,
  macSetVolumeCommand,
  parseLevelsLine,
  systemSliderBackends,
  windowsSetBrightnessCommand,
  windowsSetVolumeCommand,
} from './levels.ts';
import type { LevelsReading } from './levels.ts';
import type { Command } from '../actions/types.ts';
import type { CommandExecutor } from '../actions/executor.ts';
import { fakeSpawner } from '../testing/strip-fakes.ts';

function recordingExecutor(ok = true): { executor: CommandExecutor; ran: Command[] } {
  const ran: Command[] = [];
  return { ran, executor: { run: async (commands) => (ran.push(...commands), ok ? { ok: true } : { ok: false, message: 'nope' }) } };
}

describe('levels (volume / brightness)', () => {
  it('monitor commands: macOS JXA reads volume + DisplayServices brightness (read-only); Windows loop', () => {
    const mac = levelsCommand('mac');
    assert.equal(mac?.file, '/usr/bin/osascript');
    assert.match(MAC_LEVELS_JXA, /getVolumeSettings/);
    assert.match(MAC_LEVELS_JXA, /DisplayServicesGetBrightness/);
    assert.doesNotMatch(MAC_LEVELS_JXA, /SetBrightness/);
    assert.match(levelsCommand('windows')?.args.at(-1) ?? '', /WmiMonitorBrightness/);
    assert.equal(levelsCommand('unsupported'), undefined);
  });

  it('parses readings, dropping null and out-of-range values', () => {
    assert.deepEqual(parseLevelsLine('{"volume":0.42,"brightness":0.87}'), { volume: 0.42, brightness: 0.87 });
    assert.deepEqual(parseLevelsLine('{"volume":null,"brightness":0.5}'), { brightness: 0.5 });
    assert.deepEqual(parseLevelsLine('{"volume":7,"brightness":-1}'), {});
    assert.equal(parseLevelsLine('nope'), undefined);
  });

  it('the source forwards readings while started', () => {
    const { spawner, procs } = fakeSpawner();
    const source = createLevelsSource('mac', { warn() {} }, spawner);
    const seen: LevelsReading[] = [];
    source?.start((r) => seen.push(r));
    procs[0]?.line('{"volume":0.5,"brightness":null}');
    source?.stop();
    procs[0]?.line('{"volume":0.6}');
    assert.deepEqual(seen, [{ volume: 0.5 }]);
    assert.equal(procs[0]?.killed, true);
  });

  it('write commands keep values out of the script source (env only)', () => {
    const volume = macSetVolumeCommand(0.555);
    assert.equal(volume.env['MD_VALUE'], '56');
    assert.ok(!volume.args.join(' ').includes('56'));
    const up = macBrightnessCommand(3);
    assert.equal(up?.env['MD_STEPS'], '3');
    assert.ok(up?.args.includes('key code 144'));
    const down = macBrightnessCommand(-40);
    assert.equal(down?.env['MD_STEPS'], '16', 'never more than the full range');
    assert.ok(down?.args.includes('key code 145'));
    assert.equal(macBrightnessCommand(0), undefined);
    assert.equal(windowsSetVolumeCommand(0.25).env['MD_VALUE'], '0.2500');
    assert.equal(windowsSetBrightnessCommand(1.5).env['MD_VALUE'], '100');
  });

  it('macOS backends: volume and brightness are both absolute (brightness via DisplayServices, no Accessibility)', async () => {
    const { executor, ran } = recordingExecutor();
    const backends = systemSliderBackends('mac', executor);
    const volume = backends.find((b) => b.id === 'volume')!;
    const brightness = backends.find((b) => b.id === 'brightness')!;
    assert.equal(volume.relative, false);
    assert.equal(brightness.relative, false);

    assert.equal(await volume.apply(0.333, 0.9), 0.33);
    assert.equal(ran.at(-1)?.env['MD_VALUE'], '33');
    // No ASObjC prelude: under `use framework` set volume gets an ObjC object (-1700).
    assert.ok(!ran.at(-1)?.args.some((a) => a.includes('use framework')));

    assert.equal(await brightness.apply(0.75, 0.5), 0.75);
    assert.equal(ran.at(-1)?.env['MD_VALUE'], '0.7500');
    assert.ok(ran.at(-1)?.args.some((a) => a.includes('DisplayServicesSetBrightness')));
    assert.ok(!ran.some((c) => c.args.some((a) => a.includes('key code'))), 'no keystrokes when the direct path works');
  });

  it('macOS brightness falls back to 16 key steps when DisplayServices refuses', async () => {
    const ran: Command[] = [];
    const executor: CommandExecutor = {
      async run(commands) {
        ran.push(...commands);
        const direct = commands.some((c) => c.args.some((a) => a.includes('DisplayServicesSetBrightness')));
        return direct ? { ok: false, message: 'DisplayServices unavailable' } : { ok: true };
      },
    };
    const brightness = systemSliderBackends('mac', executor).find((b) => b.id === 'brightness')!;
    // From 0.5 to 0.75 is +4 steps of 1/16.
    assert.equal(await brightness.apply(0.75, 0.5), 0.75);
    assert.equal(ran.at(-1)?.env['MD_STEPS'], '4');
    assert.ok(ran.at(-1)?.args.includes('key code 144'));
  });

  it('a failed write rejects (the slider controller logs it and echoes the old value)', async () => {
    const { executor } = recordingExecutor(false);
    const [volume] = systemSliderBackends('mac', executor);
    await assert.rejects(volume!.apply(0.5, 0.2), /nope/);
  });

  it('Windows backends exist (untested on real Windows); brightness waits for a reading', () => {
    const { executor } = recordingExecutor();
    const backends = systemSliderBackends('windows', executor);
    assert.deepEqual(backends.map((b) => [b.id, b.needsReading]), [['volume', false], ['brightness', true]]);
    assert.deepEqual(systemSliderBackends('unsupported', executor), []);
  });
});
