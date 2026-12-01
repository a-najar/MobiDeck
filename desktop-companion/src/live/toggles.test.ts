import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import type { Command } from '../actions/types.ts';
import type { CommandExecutor } from '../actions/executor.ts';
import { NOT_AVAILABLE } from '../actions/build-commands.ts';
import { MAC_KEEP_AWAKE, MAC_KEEP_AWAKE_ARGS } from '../action-catalog.ts';
import type { OutputResult } from './process.ts';
import { DEFAULT_MIC_LEVEL, FOCUS_NOT_SWITCHABLE, parseFocusAssertions, parseVolumeSettings, systemToggleBackends } from './toggles.ts';

function fakes(answer: (command: Command) => OutputResult) {
  const reads: Command[] = [];
  const ran: Command[][] = [];
  const executor: CommandExecutor = {
    run: async (commands) => {
      ran.push(commands);
      return { ok: true };
    },
  };
  const run = async (command: Command): Promise<OutputResult> => {
    reads.push(command);
    return answer(command);
  };
  return { reads, ran, executor, run };
}

describe('toggle parsing', () => {
  it('volume settings', () => {
    assert.deepEqual(parseVolumeSettings('output volume:44, input volume:75, alert volume:100, output muted:false'), { outputMuted: false, inputVolume: 75 });
    assert.deepEqual(parseVolumeSettings('output volume:44, input volume:missing value, alert volume:100, output muted:true'), { outputMuted: true });
    assert.equal(parseVolumeSettings(''), undefined);
  });

  it('Focus assertions', () => {
    assert.equal(parseFocusAssertions('{"data":[{"storeAssertionRecords":[{"x":1}]}]}'), true);
    assert.equal(parseFocusAssertions('{"data":[{"storeAssertionRecords":[]}]}'), false);
    assert.equal(parseFocusAssertions('{"data":[{}]}'), false);
    assert.equal(parseFocusAssertions('{}'), undefined);
    assert.equal(parseFocusAssertions('nope'), undefined);
  });
});

describe('system toggles (macOS, all fakes)', () => {
  it('mute reads "output muted" and flips with the mute action', async () => {
    const f = fakes(() => ({ code: 0, stdout: 'output volume:44, input volume:60, alert volume:100, output muted:true' }));
    const toggles = systemToggleBackends({ platform: 'mac', run: f.run, executor: f.executor });
    assert.equal(await toggles.mute?.read?.(), true);
    assert.deepEqual(await toggles.mute?.press(true), { ok: true });
    assert.match(f.ran[0]?.[0]?.args.join(' ') ?? '', /output muted/);
  });

  it('mic mute: input volume 0 is muted; a press mutes, the next restores the last level', async () => {
    let input = 60;
    const f = fakes(() => ({ code: 0, stdout: `output volume:44, input volume:${input}, alert volume:100, output muted:false` }));
    const toggles = systemToggleBackends({ platform: 'mac', run: f.run, executor: f.executor });
    assert.equal(await toggles.micMute?.read?.(), false);
    await toggles.micMute?.press(false);
    assert.deepEqual(f.ran[0]?.[0]?.env, { MD_VALUE: '0' });
    input = 0;
    assert.equal(await toggles.micMute?.read?.(), true);
    await toggles.micMute?.press(true);
    assert.deepEqual(f.ran[1]?.[0]?.env, { MD_VALUE: '60' }, 'restores the level seen before muting');
    const fresh = systemToggleBackends({ platform: 'mac', run: f.run, executor: f.executor });
    await fresh.micMute?.press(true);
    assert.deepEqual(f.ran[2]?.[0]?.env, { MD_VALUE: String(DEFAULT_MIC_LEVEL) });
  });

  it('keep awake: state = the marked caffeinate exists; press runs the catalogue script', async () => {
    let code = 0;
    const f = fakes(() => ({ code, stdout: '' }));
    const toggles = systemToggleBackends({ platform: 'mac', run: f.run, executor: f.executor });
    assert.equal(await toggles.keepAwake?.read?.(), true);
    assert.deepEqual(f.reads[0]?.args, ['-f', '-x', `/usr/bin/caffeinate ${MAC_KEEP_AWAKE_ARGS}`]);
    code = 1;
    assert.equal(await toggles.keepAwake?.read?.(), false);
    code = 2;
    assert.equal(await toggles.keepAwake?.read?.(), undefined);
    await toggles.keepAwake?.press(false);
    assert.deepEqual(f.ran[0]?.[0]?.args, ['-c', MAC_KEEP_AWAKE]);
  });

  it('Focus: read from the assertions file when readable; never switched', async () => {
    const f = fakes(() => ({ code: 0, stdout: '' }));
    const paths: string[] = [];
    const toggles = systemToggleBackends({
      platform: 'mac',
      run: f.run,
      executor: f.executor,
      home: '/Users/test',
      readText: async (path) => {
        paths.push(path);
        return '{"data":[{"storeAssertionRecords":[{}]}]}';
      },
    });
    assert.equal(await toggles.doNotDisturb?.read?.(), true);
    assert.deepEqual(paths, ['/Users/test/Library/DoNotDisturb/DB/Assertions.json']);
    assert.deepEqual(await toggles.doNotDisturb?.press(true), { ok: false, message: FOCUS_NOT_SWITCHABLE });
    const blocked = systemToggleBackends({ platform: 'mac', run: f.run, readText: async () => Promise.reject(new Error('EPERM')) });
    assert.equal(await blocked.doNotDisturb?.read?.(), undefined);
    assert.deepEqual(await blocked.mute?.press(false), { ok: false, message: NOT_AVAILABLE }, 'no executor');
  });

  it('Windows: mute key only, stateless; unsupported: nothing', async () => {
    const f = fakes(() => ({ code: 0, stdout: '' }));
    const win = systemToggleBackends({ platform: 'windows', run: f.run, executor: f.executor });
    assert.deepEqual(Object.keys(win), ['mute']);
    assert.equal(win.mute?.read, undefined);
    await win.mute?.press(undefined);
    assert.equal(f.ran[0]?.[0]?.file, 'powershell.exe');
    assert.deepEqual(systemToggleBackends({ platform: 'unsupported', run: f.run }), {});
  });
});
