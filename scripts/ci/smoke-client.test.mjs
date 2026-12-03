// Tests for smoke-client.mjs: `node --test scripts/ci/*.test.mjs` (Node 22+, no npm install), against
// fake-companion.mjs on ephemeral loopback ports.

import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import http from 'node:http';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  checkRefusal, checkWelcome, exchange, freePort, parseArgs, parsePairingCode, runSmoke, UsageError, waitForPort, wrongCode,
} from './smoke-client.mjs';
import { CODE, LAYOUT, SERVER_ID, startCompanion, TOKEN } from './fake-companion.mjs';

const CLIENT = fileURLToPath(new URL('./smoke-client.mjs', import.meta.url));
async function smoke(companion, options = {}, deps = {}) {
  const lines = [];
  const failures = await runSmoke(
    { host: '127.0.0.1', port: companion.port, timeoutMs: 5_000, requirePairing: false, ...options },
    { report: (status, text) => lines.push(`${status}: ${text}`), codeWaitMs: 300, exchangeTimeoutMs: 1_000, ...deps },
  );
  return { failures, lines };
}

const logWith = (text) => ({ log: 'companion.log', readLog: () => text });

// ---- the whole run ----

test('a correct companion passes every check, pairing included', async (t) => {
  const companion = await startCompanion();
  t.after(companion.close);
  const { log, readLog } = logWith('MobiDeck Beta 1.0.0 (beta) headless\nlistening\nPairing code: 999 999\nPairing code: 123 456\n');
  const { failures, lines } = await smoke(companion, { log }, { readLog });
  assert.equal(failures, 0, lines.join('\n'));
  assert.equal(lines.filter((l) => l.startsWith('ok: ')).length, 6, lines.join('\n'));
  const types = companion.seen.map((m) => `${m.type}${m.code ? ':' + m.code : ''}`);
  assert.deepEqual(types, ['hello', 'hello', 'pair:000000', 'pair:123456', 'hello'], 'one connection per probe, the latest code');
  assert.equal(companion.seen.at(-1).token, TOKEN, 'resumes with the token it was given');
  assert.ok(companion.seen.every((m) => m.v !== undefined && m.origin === undefined), 'never sends an Origin header');
  assert.ok(companion.seen.slice(1).every((m) => m.deviceId === companion.seen[0].deviceId && m.deviceName === 'MobiDeck CI smoke'));
});

test('without the pairing code the pairing checks are skipped, or fail with --require-pairing', async (t) => {
  const companion = await startCompanion();
  t.after(companion.close);
  const skipped = await smoke(companion, logWith('listening\n'), logWith('listening\n'));
  assert.equal(skipped.failures, 0, skipped.lines.join('\n'));
  assert.match(skipped.lines.at(-1), /^skip: pairing and token resume \(no "Pairing code:" line in companion\.log\)/);

  const noLog = await smoke(companion);
  assert.match(noLog.lines.at(-1), /^skip: .*no --log/);

  const unreadable = await smoke(companion, { log: 'missing.log' }, { readLog: () => { throw new Error('ENOENT'); } });
  assert.equal(unreadable.failures, 0);

  const required = await smoke(companion, { requirePairing: true });
  assert.equal(required.failures, 1);
  assert.match(required.lines.at(-1), /^FAIL: pairing: no --log/);
});

for (const [fault, expected] of [
  [{ welcomeVersion: 2 }, /welcome\.v is 2/],
  [{ noLayout: true }, /no answer within|no layout/],
  [{ wrongCloseCode: 1000 }, /expected close 4003 after PAIRING_REQUIRED, got 1000/],
  [{ tokenOnHello: true }, /welcome after hello must not carry a token/],
  [{ notJson: true }, /not JSON/],
]) {
  test(`a companion that breaks the protocol fails: ${JSON.stringify(fault)}`, async (t) => {
    const companion = await startCompanion(fault);
    t.after(companion.close);
    const { failures, lines } = await smoke(companion, logWith('Pairing code: 123 456'), logWith('Pairing code: 123 456'));
    assert.ok(failures >= 1, lines.join('\n'));
    assert.ok(lines.some((l) => l.startsWith('FAIL: ') && expected.test(l)), lines.join('\n'));
  });
}

test('a port that never opens fails after the timeout; a process that exits fails at once', async () => {
  const port = await freePort();
  const lines = [];
  const started = Date.now();
  const failures = await runSmoke({ host: '127.0.0.1', port, timeoutMs: 600 }, { report: (s, t) => lines.push(`${s}: ${t}`) });
  assert.equal(failures, 1);
  assert.match(lines[0], new RegExp(`FAIL: 127\\.0\\.0\\.1:${port} did not accept connections within 600 ms`));
  assert.ok(Date.now() - started < 5_000);

  await assert.rejects(waitForPort('127.0.0.1', port, { timeoutMs: 60_000, alive: () => false }), /exited before/);
});

test('waitForPort resolves once something listens', async (t) => {
  const companion = await startCompanion();
  t.after(companion.close);
  const ms = await waitForPort('127.0.0.1', companion.port, { timeoutMs: 2_000 });
  assert.ok(ms >= 0 && ms < 2_000);
});

test('exchange reports a server that never answers, and a missing WebSocket', async (t) => {
  const silent = http.createServer();
  silent.on('upgrade', () => {}); // accepts TCP, never upgrades
  await new Promise((resolve) => silent.listen(0, '127.0.0.1', resolve));
  t.after(() => { silent.closeAllConnections?.(); silent.close(); });
  await assert.rejects(exchange(`ws://127.0.0.1:${silent.address().port}/`, { type: 'hello' }, { timeoutMs: 300 }), /no answer within 300 ms/);
  await assert.rejects(exchange('ws://127.0.0.1:1/', {}, { WebSocketImpl: null }), /Node 22 or later/);
});

// ---- the pieces ----

test('parsePairingCode takes the last code printed, with or without the space', () => {
  assert.equal(parsePairingCode('Pairing code: 004 213\n'), '004213');
  assert.equal(parsePairingCode('Pairing code: 111 111\nPaired phones: x\nPairing code: 222333\n'), '222333');
  assert.equal(parsePairingCode('listening on 0.0.0.0:7799'), null);
  assert.equal(parsePairingCode('Pairing code: 12 3456'), null);
});

test('wrongCode never equals the real code', () => {
  assert.equal(wrongCode(null), '000000');
  assert.equal(wrongCode('123456'), '000000');
  assert.equal(wrongCode('000000'), '000001');
});

test('checkRefusal and checkWelcome', () => {
  const refused = { messages: [{ type: 'error', code: 'BAD_CODE', message: 'x' }], closeCode: 4004 };
  assert.equal(checkRefusal(refused, 'BAD_CODE', 4004), null);
  assert.match(checkRefusal(refused, 'PAIRING_REQUIRED', 4003), /expected error PAIRING_REQUIRED, got BAD_CODE/);
  assert.match(checkRefusal({ messages: [], closeCode: 1006 }, 'BAD_CODE', 4004), /got \[\] then close 1006/);

  const welcome = { type: 'welcome', v: 1, serverId: SERVER_ID, serverName: 'Mac', token: TOKEN };
  const ok = { messages: [welcome, LAYOUT], closeCode: null };
  assert.equal(checkWelcome(ok, { withToken: true }), null);
  assert.match(checkWelcome(ok, { withToken: false }), /must not carry a token/);
  assert.match(checkWelcome({ messages: [{ ...welcome, serverId: 'nope' }, LAYOUT] }, { withToken: true }), /not a UUID/);
  assert.match(checkWelcome({ messages: [{ ...welcome, serverName: '' }, LAYOUT] }, { withToken: true }), /serverName/);
  assert.match(checkWelcome({ messages: [{ ...welcome, token: 'short' }, LAYOUT] }, { withToken: true }), /no base64url token/);
  assert.match(checkWelcome({ messages: [welcome, { type: 'layout', profile: {} }] }, { withToken: true }), /no pages/);
  assert.match(checkWelcome(ok, { withToken: true, serverId: randomUUID() }), /serverId changed/);
  assert.equal(checkWelcome(ok, { withToken: true, serverId: SERVER_ID.toUpperCase() }), null, 'serverId compared case-insensitively');
  assert.match(checkWelcome({ messages: [LAYOUT, welcome] }, { withToken: true }), /expected welcome first/);
});

test('parseArgs: defaults, every option, and what it refuses', () => {
  assert.deepEqual(parseArgs(['--port', '7799']), {
    command: 'smoke', host: '127.0.0.1', port: 7799, log: undefined, pid: undefined, requirePairing: false, timeoutMs: 120_000,
  });
  assert.deepEqual(
    parseArgs(['--port', '7712', '--host', '::1', '--log', 'a b.log', '--pid', '42', '--require-pairing', '--timeout-ms', '500']),
    { command: 'smoke', host: '::1', port: 7712, log: 'a b.log', pid: 42, requirePairing: true, timeoutMs: 500 },
  );
  assert.deepEqual(parseArgs(['free-port']), { command: 'free-port' });
  for (const [argv, message] of [
    [[], /--port is required/],
    [['--port', '7710'], /never port 7710/],
    [['--port', '0'], /between 1 and 65535/],
    [['--port', '70000'], /between 1 and 65535/],
    [['--port', 'x'], /was "x"/],
    [['--port'], /--port needs a value/],
    [['--port', '7799', '--bogus'], /unknown option "--bogus"/],
    [['free-port', '--port', '1'], /free-port takes no options/],
  ]) {
    assert.throws(() => parseArgs(argv), (error) => error instanceof UsageError && message.test(error.message), JSON.stringify(argv));
  }
});

test('freePort returns a bindable port that is never 7710', async () => {
  const port = await freePort();
  assert.ok(Number.isInteger(port) && port > 0 && port <= 65535 && port !== 7710);
});

test('the CLI: exit 2 with usage on bad arguments, a port from free-port, exit 1 when the companion is absent', async () => {
  const bad = spawnSync(process.execPath, [CLIENT, '--port', '7710'], { encoding: 'utf8' });
  assert.equal(bad.status, 2);
  assert.match(bad.stderr, /never port 7710[\s\S]*usage:/);

  const free = spawnSync(process.execPath, [CLIENT, 'free-port'], { encoding: 'utf8' });
  assert.equal(free.status, 0);
  assert.match(free.stdout.trim(), /^\d+$/);

  const port = await freePort();
  const absent = spawnSync(process.execPath, [CLIENT, '--port', String(port), '--timeout-ms', '300'], { encoding: 'utf8' });
  assert.equal(absent.status, 1);
  assert.match(absent.stdout, /FAIL: .*did not accept connections[\s\S]*smoke test FAILED \(1 check\)/);
});
