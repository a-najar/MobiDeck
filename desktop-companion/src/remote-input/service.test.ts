import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { createHelperBackend, createRemoteInput, FAILURE_REPORT_INTERVAL_MS, REMOTE_INPUT_OFF } from './service.ts';
import type { InputBackend, RemoteInputOptions } from './service.ts';
import type { HelperReply, InputCommand } from './commands.ts';
import { STUCK_BUTTON_RELEASE_MS } from '../protocol.ts';
import { UNSUPPORTED_PLATFORM } from '../actions/build-commands.ts';
import { createFakeHelper } from '../testing/remote-input-fakes.ts';

interface Recorder extends InputBackend {
  sent: InputCommand[];
  closed: number;
  reply: HelperReply;
}

function fakeBackend(): Recorder {
  const backend: Recorder = {
    sent: [],
    closed: 0,
    reply: { kind: 'ok', detail: '' },
    send(command) {
      backend.sent.push(command);
      return Promise.resolve(backend.reply);
    },
    close() {
      backend.closed++;
    },
  };
  return backend;
}

interface Timers {
  setTimer: NonNullable<RemoteInputOptions['setTimer']>;
  clearTimer: NonNullable<RemoteInputOptions['clearTimer']>;
  pending: Map<number, { cb: () => void; ms: number }>;
  fireAll(): void;
}

function fakeTimers(): Timers {
  let next = 1;
  const pending = new Map<number, { cb: () => void; ms: number }>();
  return {
    pending,
    setTimer: (cb, ms) => {
      const id = next++;
      pending.set(id, { cb, ms });
      return id;
    },
    clearTimer: (h) => {
      pending.delete(h as number);
    },
    fireAll() {
      for (const [id, t] of [...pending]) {
        pending.delete(id);
        t.cb();
      }
    },
  };
}

function setup(overrides: Partial<RemoteInputOptions> = {}) {
  const backend = fakeBackend();
  const timers = fakeTimers();
  let t = 0;
  const blocked: number[] = [];
  const input = createRemoteInput({
    platform: 'mac',
    settings: { enabled: true, pointerSpeed: 1 },
    backend,
    setTimer: timers.setTimer,
    clearTimer: timers.clearTimer,
    now: () => t,
    onAccessibilityBlocked: () => blocked.push(t),
    responsibleApp: 'Terminal',
    ...overrides,
  });
  return { input, backend, timers, blocked, advance: (ms: number) => (t += ms) };
}

describe('createRemoteInput', () => {
  it('moves and scrolls with integer deltas, carrying the fractions', async () => {
    const { input, backend } = setup();
    assert.deepEqual(await input.pointer(0.4, 0), { ok: true });
    assert.deepEqual(await input.pointer(0.4, 0), { ok: true });
    assert.equal(backend.sent.length, 0, 'sub-pixel moves accumulate instead of being sent');
    await input.pointer(0.4, -2.5);
    await input.scroll(0, 40);
    assert.deepEqual(backend.sent, [
      { kind: 'move', dx: 1, dy: -2 },
      { kind: 'scroll', dx: 0, dy: 40 },
    ]);
  });

  it('scales pointer and scroll by pointerSpeed and follows setSettings', async () => {
    const { input, backend } = setup({ settings: { enabled: true, pointerSpeed: 2 } });
    await input.pointer(10, -5);
    input.setSettings({ enabled: true, pointerSpeed: 0.5 });
    await input.scroll(0, 10);
    assert.deepEqual(backend.sent, [
      { kind: 'move', dx: 20, dy: -10 },
      { kind: 'scroll', dx: 0, dy: 5 },
    ]);
  });

  it('a click is down + up; down/up hold the button for drags', async () => {
    const { input, backend } = setup();
    await input.click('right', 'click');
    await input.click('left', 'down');
    await input.pointer(5, 0);
    await input.click('left', 'up');
    await input.click('left', 'up'); // not held: nothing sent
    assert.deepEqual(backend.sent, [
      { kind: 'button', button: 'right', down: true },
      { kind: 'button', button: 'right', down: false },
      { kind: 'button', button: 'left', down: true },
      { kind: 'move', dx: 5, dy: 0 },
      { kind: 'button', button: 'left', down: false },
    ]);
  });

  it('a repeated down only restarts the safety timer', async () => {
    const { input, backend, timers } = setup();
    await input.click('left', 'down');
    await input.click('left', 'down');
    assert.equal(backend.sent.length, 1);
    assert.equal(timers.pending.size, 1);
  });

  it('releases a button left down after STUCK_BUTTON_RELEASE_MS', async () => {
    const { input, backend, timers } = setup();
    await input.click('middle', 'down');
    assert.equal([...timers.pending.values()][0]!.ms, STUCK_BUTTON_RELEASE_MS);
    timers.fireAll();
    assert.deepEqual(backend.sent.at(-1), { kind: 'button', button: 'middle', down: false });
    await input.click('middle', 'up');
    assert.equal(backend.sent.length, 2, 'the late up is not sent twice');
  });

  it('a click while the button is held finishes the drag', async () => {
    const { input, backend } = setup();
    await input.click('left', 'down');
    await input.click('left', 'click');
    assert.deepEqual(backend.sent, [
      { kind: 'button', button: 'left', down: true },
      { kind: 'button', button: 'left', down: false },
    ]);
  });

  it('releaseAll lets go of every held button and clears timers', async () => {
    const { input, backend, timers } = setup();
    await input.click('left', 'down');
    await input.click('right', 'down');
    input.releaseAll();
    assert.deepEqual(backend.sent.slice(2), [
      { kind: 'button', button: 'left', down: false },
      { kind: 'button', button: 'right', down: false },
    ]);
    assert.equal(timers.pending.size, 0);
  });

  it('types text and keys (modifiers de-duplicated)', async () => {
    const { input, backend } = setup();
    await input.typeText('hi\n');
    await input.typeKey('c', ['cmd', 'cmd', 'shift']);
    assert.deepEqual(backend.sent, [
      { kind: 'text', text: 'hi\n' },
      { kind: 'key', key: 'c', modifiers: ['cmd', 'shift'] },
    ]);
  });

  it('refuses everything while switched off, and switching off releases and stops the helper', async () => {
    const { input, backend } = setup();
    await input.click('left', 'down');
    input.setSettings({ enabled: false, pointerSpeed: 1 });
    assert.deepEqual(backend.sent.at(-1), { kind: 'button', button: 'left', down: false });
    assert.equal(backend.closed, 1);
    const outcome = await input.pointer(5, 5);
    assert.deepEqual(outcome, { ok: false, message: REMOTE_INPUT_OFF });
    assert.equal(backend.sent.length, 2);
  });

  it('reports Accessibility blocks with the hint, at most once per interval', async () => {
    const { input, backend, blocked, advance } = setup();
    backend.reply = { kind: 'ax' };
    const first = await input.pointer(5, 0);
    assert.equal(first.ok, false);
    assert.match(first.message!, /Allow "Terminal" in System Settings > Privacy & Security > Accessibility/);
    assert.deepEqual(await input.pointer(5, 0), { ok: true }, 'repeats are dropped quietly (no error flood at 120/s)');
    assert.equal(blocked.length, 1);
    advance(FAILURE_REPORT_INTERVAL_MS);
    assert.equal((await input.typeText('x')).ok, false);
    assert.equal(blocked.length, 2);
  });

  it('passes helper errors through (throttled)', async () => {
    const { input, backend } = setup();
    backend.reply = { kind: 'err', message: 'Windows blocked the input' };
    assert.deepEqual(await input.click('left', 'click'), { ok: false, message: 'Windows blocked the input' });
  });

  it('answers unsupported platforms without a backend', async () => {
    const input = createRemoteInput({ platform: 'unsupported', settings: { enabled: true, pointerSpeed: 1 } });
    assert.deepEqual(await input.pointer(3, 3), { ok: false, message: UNSUPPORTED_PLATFORM });
    input.close();
  });

  it('close releases held buttons and closes the backend', async () => {
    const { input, backend } = setup();
    await input.click('left', 'down');
    input.close();
    assert.deepEqual(backend.sent.at(-1), { kind: 'button', button: 'left', down: false });
    assert.equal(backend.closed, 1);
  });
});

describe('createHelperBackend (fake child process — nothing is posted)', () => {
  it('writes encoded lines to one persistent mac helper, in order', async () => {
    const fake = createFakeHelper();
    const backend = createHelperBackend('mac', { spawn: fake.spawn, dryRun: true });
    const input = createRemoteInput({ platform: 'mac', settings: { enabled: true, pointerSpeed: 1 }, backend });
    await Promise.all([input.pointer(3, 4), input.click('left', 'click'), input.typeKey('v', ['cmd']), input.typeText('ok')]);
    assert.deepEqual(fake.lines, ['m 3 4', 'b l d', 'b l u', 'k 9 1048576', `t ${Buffer.from('ok').toString('base64')}`]);
    assert.equal(fake.specs.length, 1);
    assert.equal(fake.specs[0]!.file, '/usr/bin/osascript');
    assert.deepEqual(fake.specs[0]!.env, { MD_INPUT_DRY_RUN: '1' });
    input.close();
    assert.equal(fake.children[0]!.ended, true);
  });

  it('uses the windows helper and refuses keys missing on a platform before spawning', async () => {
    const fake = createFakeHelper();
    const macBackend = createHelperBackend('mac', { spawn: fake.spawn });
    assert.deepEqual(await macBackend.send({ kind: 'key', key: 'f22', modifiers: [] }), {
      kind: 'err',
      message: 'Not available on this computer: "f22" does not exist on macOS',
    });
    assert.equal(fake.specs.length, 0);
    const winBackend = createHelperBackend('windows', { spawn: fake.spawn });
    await winBackend.send({ kind: 'scroll', dx: 0, dy: -12 });
    assert.equal(fake.specs[0]!.file, 'powershell.exe');
    assert.deepEqual(fake.lines, ['s 0 -12']);
    winBackend.close();
  });
});
