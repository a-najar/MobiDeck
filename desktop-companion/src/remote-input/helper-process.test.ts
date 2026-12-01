import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { createHelperProcess, HELPER_UNAVAILABLE, realSpawn } from './helper-process.ts';
import { createFakeHelper } from '../testing/remote-input-fakes.ts';

const spec = { file: '/bin/fake', args: ['x'], env: { A: '1' } };

describe('createHelperProcess', () => {
  it('starts lazily, once, and matches replies to commands in order', async () => {
    const fake = createFakeHelper((l) => (l === 'b l d' ? 'ax' : `ok ${l}`));
    const helper = createHelperProcess({ spec, spawn: fake.spawn });
    assert.equal(fake.specs.length, 0);
    const replies = await Promise.all([helper.send('m 1 2'), helper.send('b l d'), helper.send('s 0 3')]);
    assert.deepEqual(replies, [{ kind: 'ok', detail: 'm 1 2' }, { kind: 'ax' }, { kind: 'ok', detail: 's 0 3' }]);
    assert.equal(fake.specs.length, 1);
    assert.deepEqual(fake.specs[0], spec);
    helper.close();
  });

  it('handles replies split across and merged into chunks', async () => {
    const fake = createFakeHelper(() => undefined);
    const helper = createHelperProcess({ spec, spawn: fake.spawn });
    const a = helper.send('p');
    const b = helper.send('p');
    const child = fake.current()!;
    child.emitStdout('o');
    child.emitStdout('k\nerr no');
    child.emitStdout('pe\n');
    assert.deepEqual(await a, { kind: 'ok', detail: '' });
    assert.deepEqual(await b, { kind: 'err', message: 'nope' });
    helper.close();
  });

  it('rejects lines containing newlines (one command per line)', async () => {
    const fake = createFakeHelper();
    const helper = createHelperProcess({ spec, spawn: fake.spawn });
    assert.equal((await helper.send('p\nm 1 1')).kind, 'err');
    assert.equal(fake.lines.length, 0);
  });

  it('fails pending commands when the helper exits and restarts on the next command', async () => {
    const fake = createFakeHelper(() => undefined);
    const helper = createHelperProcess({ spec, spawn: fake.spawn });
    const pending = helper.send('m 1 1');
    fake.current()!.exit(1);
    assert.equal((await pending).kind, 'err');
    const fake2Reply = helper.send('p');
    fake.children[1]!.emitStdout('ok\n');
    assert.equal((await fake2Reply).kind, 'ok');
    assert.equal(fake.children.length, 2);
    helper.close();
  });

  it('gives up respawning after repeated crashes inside the window', async () => {
    let t = 0;
    const fake = createFakeHelper(() => undefined);
    const helper = createHelperProcess({ spec, spawn: fake.spawn, maxRestarts: 2, restartWindowMs: 1000, now: () => t });
    for (let i = 0; i < 2; i++) {
      const p = helper.send('p');
      fake.current()!.exit(1);
      await p;
    }
    assert.deepEqual(await helper.send('p'), { kind: 'err', message: HELPER_UNAVAILABLE });
    assert.equal(fake.children.length, 2);
    t = 5000; // the window has passed
    const p = helper.send('p');
    fake.children[2]!.emitStdout('ok\n');
    assert.equal((await p).kind, 'ok');
    helper.close();
  });

  it('times out a silent helper, kills it, and starts fresh', async () => {
    const fake = createFakeHelper(() => undefined);
    const helper = createHelperProcess({ spec, spawn: fake.spawn, replyTimeoutMs: 10 });
    const reply = await helper.send('p');
    assert.deepEqual(reply, { kind: 'err', message: 'Remote input helper did not answer' });
    assert.equal(fake.children[0]!.killed, true);
    const next = helper.send('p');
    fake.children[1]!.emitStdout('ok\n');
    assert.equal((await next).kind, 'ok');
    helper.close();
  });

  it('close ends stdin (the helper releases held buttons itself) and fails pending', async () => {
    const fake = createFakeHelper(() => undefined);
    const helper = createHelperProcess({ spec, spawn: fake.spawn });
    const pending = helper.send('b l d');
    const child = fake.current()!;
    helper.close();
    assert.equal(child.ended, true);
    assert.equal((await pending).kind, 'err');
  });

  it('reports an unavailable helper when spawning throws', async () => {
    const helper = createHelperProcess({
      spec,
      spawn: () => {
        throw new Error('ENOENT');
      },
    });
    assert.deepEqual(await helper.send('p'), { kind: 'err', message: HELPER_UNAVAILABLE });
  });

  it('a helper whose stdin pipe broke (EPIPE) fails the command instead of crashing the app', async () => {
    // A real, harmless child: plain Node that closes its stdin and idles (no OS input involved).
    const crashes: unknown[] = [];
    const onUncaught = (error: unknown): void => {
      crashes.push(error);
    };
    process.on('uncaughtException', onUncaught);
    try {
      const helper = createHelperProcess({
        spec: { file: process.execPath, args: ['-e', "require('node:fs').closeSync(0); setTimeout(() => {}, 3000)"], env: {} },
        spawn: realSpawn,
        replyTimeoutMs: 1_000,
      });
      const first = helper.send('p'); // starts the child
      await new Promise((r) => setTimeout(r, 300)); // it has closed its stdin by now
      const replies = await Promise.all([first, helper.send('p'), helper.send('p')]);
      for (const reply of replies) assert.equal(reply.kind, 'err');
      helper.close();
      await new Promise((r) => setTimeout(r, 50));
      assert.deepEqual(crashes, []);
    } finally {
      process.off('uncaughtException', onUncaught);
    }
  });
});
