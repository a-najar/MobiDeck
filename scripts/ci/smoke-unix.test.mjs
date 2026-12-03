// Tests for smoke-unix.sh: `node --test scripts/ci/*.test.mjs` (macOS / Linux; skipped on Windows,
// where smoke-windows.ps1 runs in CI against the real MSI app image). The companion is
// fake-companion.mjs on an ephemeral port, so no app, no OS edge and no osascript is involved.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { freePort } from './smoke-client.mjs';

const SCRIPT = fileURLToPath(new URL('./smoke-unix.sh', import.meta.url));
const FAKE = fileURLToPath(new URL('./fake-companion.mjs', import.meta.url));
const skip = process.platform === 'win32' ? 'bash script (Windows CI uses smoke-windows.ps1)' : false;

function run(args) {
  return new Promise((resolve) => {
    // MOBIDECK_PORT=7710 in the caller's env must not leak into the companion (the script unsets it).
    const child = spawn('bash', [SCRIPT, ...args], { env: { ...process.env, MOBIDECK_PORT: '7710' } });
    let output = '';
    child.stdout.on('data', (d) => { output += d; });
    child.stderr.on('data', (d) => { output += d; });
    child.on('close', (status) => resolve({ status, output }));
  });
}

const fake = (port, ...faults) => [process.execPath, FAKE, '--port', String(port), ...faults.flatMap((f) => ['--fault', f])];

test('a healthy companion: every check passes, it stops on SIGTERM, its temp home is removed', { skip }, async () => {
  const port = await freePort();
  const { status, output } = await run(['--port', String(port), '--require-pairing', '--', ...fake(port)]);
  assert.equal(status, 0, output);
  assert.match(output, /ok: pair with the code: welcome v:1 with a token, then layout/);
  assert.match(output, /ok: hello with the token: welcome v:1 without a token, then layout/);
  assert.match(output, /ok: the companion stopped on SIGTERM/);
  assert.match(output, /ok: no osascript spawned/);
  const home = /MOBIDECK_HOME=(\S+),/.exec(output)[1];
  assert.match(home, /mobideck-smoke\./);
  assert.equal(existsSync(home), false, 'temp home removed after a pass');
});

test('a companion that breaks the protocol fails the run and prints its log', { skip }, async () => {
  const port = await freePort();
  const { status, output } = await run(['--port', String(port), '--', ...fake(port, 'tokenOnHello')]);
  assert.equal(status, 1, output);
  assert.match(output, /FAIL: hello with the token: .*: welcome after hello must not carry a token/);
  assert.match(output, /smoke: FAILED; companion log[\s\S]*fake companion listening/);
});

test('a companion that ignores SIGTERM is killed and fails the run', { skip, timeout: 60_000 }, async () => {
  const port = await freePort();
  const { status, output } = await run(['--port', String(port), '--', ...fake(port, 'ignoreSigterm')]);
  assert.equal(status, 1, output);
  assert.match(output, /smoke test passed/);
  assert.match(output, /FAIL: the companion ignored SIGTERM for 15 s \(killed\)/);
});

test('a companion that exits at once fails fast', { skip }, async () => {
  const port = await freePort();
  const started = Date.now();
  const { status, output } = await run(['--port', String(port), '--', process.execPath, '-e', 'console.log("boom"); process.exit(3)']);
  assert.equal(status, 1, output);
  assert.match(output, /FAIL: the companion exited before/);
  assert.match(output, /FAIL: the companion was not running/);
  assert.match(output, /\n {4}boom/);
  assert.ok(Date.now() - started < 20_000);
});

test('bad usage exits 2: port 7710, no command, unknown option, a port that is not a number', { skip }, async () => {
  for (const args of [['--port', '7710', '--', 'true'], ['--port', '7799'], ['--bogus', '--', 'true'], ['--port', 'x', '--', 'true']]) {
    const { status, output } = await run(args);
    assert.equal(status, 2, `${args.join(' ')}: ${output}`);
  }
  assert.match((await run(['--port', '7710', '--', 'true'])).output, /never port 7710/);
});
