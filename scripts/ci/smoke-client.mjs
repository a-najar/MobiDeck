#!/usr/bin/env node
// Smoke client for a packaged MobiDeck desktop companion started headless (CI, phase 7).
//
//   node scripts/ci/smoke-client.mjs --port 7799 [--host 127.0.0.1] [--log <file>] [--pid <pid>]
//                                    [--require-pairing] [--timeout-ms 120000]
//   node scripts/ci/smoke-client.mjs free-port        prints a free loopback TCP port
//
// No npm install: Node 22+'s built-in WebSocket and node:net only.
//
// 1. Waits for the TCP port (polling: the Windows launcher is a GUI exe whose stdout may not be
//    attached, so "listening" can't be waited for). Gives up early if --pid has exited.
// 2. The handshake of protocol/PROTOCOL.md, each on its own connection:
//    - hello v:2                    → error UNSUPPORTED_VERSION, close 4002
//    - hello with an unknown token  → error PAIRING_REQUIRED,    close 4003
//    - pair with a wrong code       → error BAD_CODE,            close 4004
//    - pair with the code           → welcome v:1 (serverId, serverName, token) then layout
//    - hello with that token        → welcome v:1 without a token, then layout
//    The last two need the pairing code, read from the companion's stdout (--log: the last
//    "Pairing code: 123 456" line). Without it they are skipped, or fail with --require-pairing.
// Prints "ok: …" / "skip: …" / "FAIL: …" lines; exits 0 when nothing failed, 1 otherwise, 2 on bad usage.
// Never sends an Origin header (the server refuses browsers) and never uses port 7710.

import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const RESERVED_PORT = 7710; // the installed MobiDeck: never touched by CI or agents
export const DEFAULT_TIMEOUT_MS = 120_000;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export class UsageError extends Error {}

/** Parses the CLI; throws [UsageError] on anything it does not know. */
export function parseArgs(argv) {
  if (argv[0] === 'free-port') {
    if (argv.length > 1) throw new UsageError('free-port takes no options');
    return { command: 'free-port' };
  }
  const options = { command: 'smoke', host: '127.0.0.1', port: undefined, log: undefined, pid: undefined, requirePairing: false, timeoutMs: DEFAULT_TIMEOUT_MS };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    const value = () => {
      if (i + 1 >= argv.length) throw new UsageError(`${arg} needs a value`);
      return argv[++i];
    };
    switch (arg) {
      case '--host': options.host = value(); break;
      case '--port': options.port = integer(arg, value(), 1, 65535); break;
      case '--log': options.log = value(); break;
      case '--pid': options.pid = integer(arg, value(), 1, Number.MAX_SAFE_INTEGER); break;
      case '--timeout-ms': options.timeoutMs = integer(arg, value(), 1, 3_600_000); break;
      case '--require-pairing': options.requirePairing = true; break;
      default: throw new UsageError(`unknown option "${arg}"`);
    }
  }
  if (options.port === undefined) throw new UsageError('--port is required');
  if (options.port === RESERVED_PORT) throw new UsageError(`never port ${RESERVED_PORT} (the installed MobiDeck)`);
  return options;
}

function integer(name, text, min, max) {
  const n = /^\d+$/.test(text) ? Number(text) : NaN;
  if (!Number.isSafeInteger(n) || n < min || n > max) throw new UsageError(`${name} needs a number between ${min} and ${max}, was "${text}"`);
  return n;
}

/** The last pairing code the companion printed ("Pairing code: 123 456"), digits only, or null. */
export function parsePairingCode(text) {
  const matches = [...text.matchAll(/Pairing code: (\d{3}) ?(\d{3})\b/g)];
  const last = matches.at(-1);
  return last ? last[1] + last[2] : null;
}

/** A six-digit code that is not [code] (the "wrong code" probe must never pair by accident). */
export function wrongCode(code) {
  return code === '000000' ? '000001' : '000000';
}

/** Whether a process is still running (signal 0 checks without sending anything). */
export function isAlive(pid) {
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    return error.code === 'EPERM'; // it exists, it just isn't ours
  }
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function canConnect(host, port, timeoutMs = 1_000) {
  return new Promise((resolve) => {
    const socket = net.connect({ host, port });
    const done = (ok) => { socket.destroy(); resolve(ok); };
    socket.setTimeout(timeoutMs, () => done(false));
    socket.once('connect', () => done(true));
    socket.once('error', () => done(false));
  });
}

/**
 * Polls until [host]:[port] accepts a TCP connection. Resolves with the milliseconds it took;
 * rejects when [timeoutMs] passes or [alive] says the process has gone.
 */
export async function waitForPort(host, port, { timeoutMs = DEFAULT_TIMEOUT_MS, intervalMs = 250, alive = () => true } = {}) {
  const started = Date.now();
  for (;;) {
    if (await canConnect(host, port)) return Date.now() - started;
    if (!alive()) throw new Error(`the companion exited before ${host}:${port} accepted connections`);
    if (Date.now() - started >= timeoutMs) throw new Error(`${host}:${port} did not accept connections within ${timeoutMs} ms`);
    await sleep(intervalMs);
  }
}

/**
 * Opens a WebSocket, sends [message], and collects what the server sends until it closes the
 * connection or [until] is satisfied by the messages so far (then the client closes, 1000).
 * Resolves with { messages, closeCode }; closeCode is null when the client closed.
 */
export function exchange(url, message, { until = () => false, timeoutMs = 10_000, WebSocketImpl = globalThis.WebSocket } = {}) {
  return new Promise((resolve, reject) => {
    if (typeof WebSocketImpl !== 'function') {
      reject(new Error('no built-in WebSocket: Node 22 or later is needed'));
      return;
    }
    const messages = [];
    let settled = false;
    const socket = new WebSocketImpl(url);
    const finish = (error, closeCode) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      if (error) reject(error);
      else resolve({ messages, closeCode });
    };
    const timer = setTimeout(() => {
      finish(new Error(`no answer within ${timeoutMs} ms (got ${JSON.stringify(messages.map((m) => m.type))})`));
      try { socket.close(); } catch { /* already closing */ }
    }, timeoutMs);
    socket.addEventListener('open', () => socket.send(JSON.stringify(message)));
    socket.addEventListener('message', (event) => {
      if (typeof event.data !== 'string') return; // binary frames (camera, relay) are not part of the handshake
      try {
        messages.push(JSON.parse(event.data));
      } catch {
        finish(new Error(`the server sent text that is not JSON: ${event.data.slice(0, 200)}`));
        return;
      }
      if (until(messages)) {
        finish(null, null);
        socket.close(1000);
      }
    });
    socket.addEventListener('close', (event) => finish(null, event.code));
    socket.addEventListener('error', () => {
      // A refused upgrade or a reset; the close event that follows carries the code.
      setTimeout(() => finish(new Error(`WebSocket error on ${url}`)), 50);
    });
  });
}

/** Checks a refused handshake: an `error` with [code] and the server closing with [closeCode]. */
export function checkRefusal(result, code, closeCode) {
  const error = result.messages.find((m) => m.type === 'error');
  if (!error) return `expected error ${code}, got ${describe(result)}`;
  if (error.code !== code) return `expected error ${code}, got ${error.code} ("${error.message}")`;
  if (result.closeCode !== closeCode) return `expected close ${closeCode} after ${code}, got ${result.closeCode}`;
  return null;
}

/** Checks a `welcome` (with a token after `pair`, none after `hello`) followed by a `layout`. */
export function checkWelcome(result, { withToken, serverId } = {}) {
  const [welcome] = result.messages;
  if (welcome?.type !== 'welcome') return `expected welcome first, got ${describe(result)}`;
  if (welcome.v !== 1) return `welcome.v is ${JSON.stringify(welcome.v)}, expected 1`;
  if (typeof welcome.serverId !== 'string' || !UUID.test(welcome.serverId)) return `welcome.serverId is not a UUID: ${JSON.stringify(welcome.serverId)}`;
  if (serverId && welcome.serverId.toLowerCase() !== serverId.toLowerCase()) return `welcome.serverId changed: ${welcome.serverId} after ${serverId}`;
  if (typeof welcome.serverName !== 'string' || welcome.serverName.length === 0) return 'welcome.serverName is missing';
  if (withToken && (typeof welcome.token !== 'string' || !/^[A-Za-z0-9_-]{20,}$/.test(welcome.token))) return 'welcome after pair has no base64url token';
  if (!withToken && welcome.token !== undefined) return 'welcome after hello must not carry a token';
  const layout = result.messages.find((m) => m.type === 'layout');
  if (!layout) return `no layout after welcome (got ${describe(result)})`;
  if (typeof layout.profile !== 'object' || layout.profile === null || !Array.isArray(layout.profile.pages)) return 'layout.profile has no pages';
  return null;
}

function describe(result) {
  const types = result.messages.map((m) => (m.type === 'error' ? `error ${m.code}` : m.type));
  return `[${types.join(', ')}] then close ${result.closeCode}`;
}

const hasLayout = (messages) => messages.some((m) => m.type === 'layout');

/**
 * Runs every check against a companion on [options.host]:[options.port]. [report] gets
 * ("ok" | "skip" | "FAIL", text). Resolves with the number of failures.
 */
export async function runSmoke(options, { report = printReport, readLog = (file) => readFileSync(file, 'utf8'), WebSocketImpl = globalThis.WebSocket, codeWaitMs = 15_000, exchangeTimeoutMs = 10_000 } = {}) {
  let failures = 0;
  const fail = (text) => { failures++; report('FAIL', text); };
  const check = (label, problem) => (problem ? fail(`${label}: ${problem}`) : report('ok', label));

  try {
    const ms = await waitForPort(options.host, options.port, {
      timeoutMs: options.timeoutMs,
      alive: options.pid ? () => isAlive(options.pid) : () => true,
    });
    report('ok', `port ${options.port} accepts connections (after ${(ms / 1000).toFixed(1)} s)`);
  } catch (error) {
    fail(error.message);
    return failures;
  }

  const url = `ws://${options.host}:${options.port}/`;
  const device = { deviceId: randomUUID(), deviceName: 'MobiDeck CI smoke' };
  const run = async (label, message, verify, until) => {
    try {
      const result = await exchange(url, message, { until, WebSocketImpl, timeoutMs: exchangeTimeoutMs });
      check(label, verify(result));
      return result;
    } catch (error) {
      fail(`${label}: ${error.message}`);
      return null;
    }
  };

  await run('hello v:2 is refused with UNSUPPORTED_VERSION (4002)', { type: 'hello', v: 2, ...device, token: 'x' },
    (r) => checkRefusal(r, 'UNSUPPORTED_VERSION', 4002));
  await run('hello with an unknown token is refused with PAIRING_REQUIRED (4003)', { type: 'hello', v: 1, ...device, token: 'not-a-real-token-' + randomUUID() },
    (r) => checkRefusal(r, 'PAIRING_REQUIRED', 4003));

  const code = options.log ? await waitForCode(options.log, readLog, codeWaitMs) : null;
  await run('pair with a wrong code is refused with BAD_CODE (4004)', { type: 'pair', v: 1, ...device, code: wrongCode(code) },
    (r) => checkRefusal(r, 'BAD_CODE', 4004));

  if (!code) {
    const why = options.log ? `no "Pairing code:" line in ${options.log}` : 'no --log to read the pairing code from';
    if (options.requirePairing) fail(`pairing: ${why}`);
    else report('skip', `pairing and token resume (${why})`);
    return failures;
  }

  const paired = await run('pair with the code: welcome v:1 with a token, then layout', { type: 'pair', v: 1, ...device, code },
    (r) => checkWelcome(r, { withToken: true }), hasLayout);
  const welcome = paired?.messages[0];
  if (welcome?.type === 'welcome' && typeof welcome.token === 'string') {
    await run('hello with the token: welcome v:1 without a token, then layout', { type: 'hello', v: 1, ...device, token: welcome.token },
      (r) => checkWelcome(r, { withToken: false, serverId: welcome.serverId }), hasLayout);
  }
  return failures;
}

async function waitForCode(file, readLog, waitMs) {
  const deadline = Date.now() + waitMs;
  for (;;) {
    let code = null;
    try {
      code = parsePairingCode(readLog(file));
    } catch {
      // not written yet
    }
    if (code || Date.now() >= deadline) return code;
    await sleep(200);
  }
}

function printReport(status, text) {
  console.log(`${status}: ${text}`);
}

/** A free loopback port from the OS (for MOBIDECK_CAMERA_PORT / MOBIDECK_WEBCAM_HTTP_PORT). */
export function freePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      server.close(() => resolve(port));
    });
  });
}

async function main(argv) {
  let options;
  try {
    options = parseArgs(argv);
  } catch (error) {
    if (!(error instanceof UsageError)) throw error;
    console.error(`smoke-client: ${error.message}`);
    console.error('usage: smoke-client.mjs --port N [--host H] [--log FILE] [--pid PID] [--require-pairing] [--timeout-ms MS] | free-port');
    return 2;
  }
  if (options.command === 'free-port') {
    let port;
    do port = await freePort(); while (port === RESERVED_PORT);
    console.log(port);
    return 0;
  }
  const failures = await runSmoke(options);
  console.log(failures === 0 ? 'smoke test passed' : `smoke test FAILED (${failures} check${failures === 1 ? '' : 's'})`);
  return failures === 0 ? 0 : 1;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === path.resolve(process.argv[1])) {
  process.exitCode = await main(process.argv.slice(2));
}
