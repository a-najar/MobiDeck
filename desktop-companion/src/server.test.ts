// Integration test: real WebSocket server on an ephemeral port, temp data dir, fake executor.
// Nothing here touches ~/.mobideck or runs OS actions.

import { describe, it, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { WebSocket } from 'ws';
import { isAllowedUpgradeOrigin, startServer } from './server.ts';
import type { CompanionServer, Logger } from './server.ts';
import { PairingService } from './pairing.ts';
import { createFileDeviceStore } from './device-store.ts';
import { validateProfileConfig } from './config.ts';
import type { ProfileConfig } from './config.ts';
import type { CommandExecutor } from './actions/executor.ts';
import type { Command } from './actions/types.ts';
import { createHash } from 'node:crypto';
import { encodeRgbaPng, sha256Hex } from './images/png.ts';
import type { ProfileImages } from './images/resolver.ts';
import { TestClient as Client } from './testing/ws-client.ts';
import type { Msg } from './testing/ws-client.ts';

const DEVICE = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const silent: Logger = { info() {}, warn() {}, error() {} };

function profile(label = 'Hello'): ProfileConfig {
  const r = validateProfileConfig({
    name: 'Test',
    columns: 2,
    rows: 2,
    pages: [
      {
        id: 'main',
        name: 'Main',
        keys: [
          { id: 'say-hi', slot: 0, label, action: { type: 'text', text: 'hi' } },
          { id: 'win-only', slot: 1, label: 'Win', action: { windows: { type: 'openApp', app: 'notepad' } } },
        ],
      },
    ],
  });
  assert.ok(r.ok);
  return r.config;
}

describe('companion server', () => {
  let dir: string;
  let server: CompanionServer;
  let pairing: PairingService;
  let executed: Command[][];
  let executor: CommandExecutor;
  const clients: Client[] = [];

  const connect = async (): Promise<Client> => {
    const c = new Client(server.port);
    clients.push(c);
    await c.opened;
    return c;
  };

  const pairNewClient = async (): Promise<{ client: Client; token: string }> => {
    const client = await connect();
    client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: pairing.code });
    const welcome = await client.next();
    assert.equal(welcome['type'], 'welcome');
    const layout = await client.next();
    assert.equal(layout['type'], 'layout');
    return { client, token: welcome['token'] as string };
  };

  before(async () => {
    dir = mkdtempSync(join(tmpdir(), 'mobideck-server-'));
    pairing = new PairingService({ store: createFileDeviceStore(dir) });
    executor = {
      async run(commands) {
        executed.push(commands);
        return { ok: true };
      },
    };
    server = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000001', serverName: 'Test Mac' },
      pairing,
      config: profile(),
      platform: 'mac',
      executor: { run: (c) => executor.run(c) },
      logger: silent,
      handshakeTimeoutMs: 300,
    });
  });

  beforeEach(() => {
    executed = [];
  });

  after(async () => {
    for (const c of clients) c.ws.terminate();
    await server.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('pairs with the code, sends welcome + layout, and runs a pressed key', async () => {
    const client = await connect();
    const codeBefore = pairing.code;
    client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: codeBefore });

    const welcome = await client.next();
    assert.equal(welcome['type'], 'welcome');
    assert.equal(welcome['v'], 1);
    assert.equal(welcome['serverId'], 'b1d0c0de-0000-4000-8000-000000000001');
    assert.equal(welcome['serverName'], 'Test Mac');
    assert.match(welcome['token'], /^[A-Za-z0-9_-]{43}$/);
    assert.notEqual(pairing.code, codeBefore, 'code rotates after a successful pairing');

    const layout = await client.next();
    assert.equal(layout['type'], 'layout');
    assert.equal(layout['profile'].pages[0].keys[0].label, 'Hello');
    assert.ok(!JSON.stringify(layout).includes('action'), 'actions never go on the wire');

    client.send({ type: 'press', keyId: 'say-hi', requestId: 'r-1' });
    assert.deepEqual(await client.next(), { type: 'pressResult', requestId: 'r-1', keyId: 'say-hi', ok: true });
    assert.equal(executed.length, 1);
    assert.deepEqual(executed[0]?.[0]?.env, { MD_TEXT: 'hi' });
    client.close();
  });

  it('resumes with hello + token (welcome carries no token)', async () => {
    const { client: first, token } = await pairNewClient();
    first.close();
    const client = await connect();
    client.send({ type: 'hello', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', token });
    const welcome = await client.next();
    assert.equal(welcome['type'], 'welcome');
    assert.equal('token' in welcome, false);
    assert.equal((await client.next())['type'], 'layout');
    client.close();
  });

  it('rejects hello with a bad token: PAIRING_REQUIRED + close 4003', async () => {
    const client = await connect();
    client.send({ type: 'hello', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', token: 'bm90LWEtcmVhbC10b2tlbg' });
    assert.deepEqual((await client.next())['code'], 'PAIRING_REQUIRED');
    assert.equal((await client.closed).code, 4003);
  });

  it('closes 4001 on press before authentication', async () => {
    const client = await connect();
    client.send({ type: 'press', keyId: 'say-hi', requestId: 'r-1' });
    assert.equal((await client.next())['code'], 'NOT_AUTHENTICATED');
    assert.equal((await client.closed).code, 4001);
    assert.equal(executed.length, 0);
  });

  it('closes 4001 on garbage before authentication', async () => {
    const client = await connect();
    client.send('not json');
    assert.equal((await client.next())['code'], 'BAD_MESSAGE');
    assert.equal((await client.closed).code, 4001);
  });

  it('closes 4002 on an unsupported version', async () => {
    const client = await connect();
    client.send({ type: 'hello', v: 2, deviceId: DEVICE, deviceName: 'x', token: 'abc' });
    assert.equal((await client.next())['code'], 'UNSUPPORTED_VERSION');
    assert.equal((await client.closed).code, 4002);
  });

  it('closes 4001 when no handshake arrives in time', async () => {
    const client = await connect();
    assert.equal((await client.next())['code'], 'NOT_AUTHENTICATED');
    assert.equal((await client.closed).code, 4001);
  });

  it('wrong code: BAD_CODE (4004) four times, then TOO_MANY_ATTEMPTS (4005) and the code rotates', async () => {
    const code = pairing.code;
    const wrong = code === '000000' ? '111111' : '000000';
    for (let i = 0; i < 4; i++) {
      const client = await connect();
      client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'x', code: wrong });
      assert.equal((await client.next())['code'], 'BAD_CODE');
      assert.equal((await client.closed).code, 4004);
      assert.equal(pairing.code, code);
    }
    const client = await connect();
    client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'x', code: wrong });
    assert.equal((await client.next())['code'], 'TOO_MANY_ATTEMPTS');
    assert.equal((await client.closed).code, 4005);
    assert.notEqual(pairing.code, code);
  });

  it('refuses a WebSocket upgrade that carries a browser Origin (403), accepts one without (D1)', async () => {
    const status = await new Promise<number>((resolve, reject) => {
      const ws = new WebSocket(`ws://127.0.0.1:${server.port}/`, { origin: 'http://evil.example' });
      ws.on('error', () => {});
      ws.once('unexpected-response', (req, res) => {
        resolve(res.statusCode ?? 0);
        req.destroy();
      });
      ws.once('open', () => reject(new Error('a browser origin was let in')));
    });
    assert.equal(status, 403);
    const client = await connect();
    client.send({ type: 'hello', v: 1, deviceId: DEVICE, deviceName: 'x', token: 'AAAA' });
    assert.equal((await client.next())['code'], 'PAIRING_REQUIRED');
  });

  it('isAllowedUpgradeOrigin lets in only clients without an Origin', () => {
    assert.ok(isAllowedUpgradeOrigin(undefined));
    assert.ok(isAllowedUpgradeOrigin(''));
    for (const origin of ['http://localhost:3000', 'https://example.com', 'null', 'file://', 'chrome-extension://abc']) {
      assert.ok(!isAllowedUpgradeOrigin(origin), origin);
    }
  });

  it('a second burnt code pauses pairing for every connection: TOO_MANY_ATTEMPTS (4005) even with the right code (D1)', async () => {
    const own = mkdtempSync(join(tmpdir(), 'mobideck-server-pause-'));
    const service = new PairingService({ store: createFileDeviceStore(own) });
    const paused = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000002', serverName: 'Test Mac' },
      pairing: service,
      config: profile(),
      platform: 'mac',
      executor: { run: async () => ({ ok: true }) },
      logger: silent,
    });
    const attempt = async (code: string): Promise<{ code: string; close: number }> => {
      const c = new Client(paused.port);
      await c.opened;
      c.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'x', code });
      const error = await c.next();
      return { code: error['code'], close: (await c.closed).code };
    };
    try {
      for (let burnt = 0; burnt < 2; burnt++) {
        const wrong = service.code === '000000' ? '111111' : '000000';
        for (let i = 0; i < 4; i++) assert.equal((await attempt(wrong)).code, 'BAD_CODE');
        assert.deepEqual(await attempt(wrong), { code: 'TOO_MANY_ATTEMPTS', close: 4005 });
      }
      assert.deepEqual(await attempt(service.code), { code: 'TOO_MANY_ATTEMPTS', close: 4005 });
      assert.ok(service.pausedForMs > 0);
    } finally {
      await paused.close();
      rmSync(own, { recursive: true, force: true });
    }
  });

  it('answers unknown keys with UNKNOWN_KEY + pressResult ok:false and stays open', async () => {
    const { client } = await pairNewClient();
    client.send({ type: 'press', keyId: 'ghost', requestId: 'r-9' });
    assert.equal((await client.next())['code'], 'UNKNOWN_KEY');
    const result = await client.next();
    assert.equal(result['type'], 'pressResult');
    assert.equal(result['ok'], false);
    assert.equal(result['requestId'], 'r-9');
    // Still open: unknown type is BAD_MESSAGE without closing once authenticated.
    client.send({ type: 'mystery' });
    assert.equal((await client.next())['code'], 'BAD_MESSAGE');
    client.send({ type: 'press', keyId: 'say-hi', requestId: 'r-10' });
    assert.equal((await client.next())['ok'], true);
    client.close();
  });

  it('reports a missing platform variant as not available', async () => {
    const { client } = await pairNewClient();
    client.send({ type: 'press', keyId: 'win-only', requestId: 'r-2' });
    assert.deepEqual(await client.next(), { type: 'pressResult', requestId: 'r-2', keyId: 'win-only', ok: false, message: 'Not available on this computer' });
    assert.equal(executed.length, 0);
    client.close();
  });

  it('rate-limits more than 20 presses per second', async () => {
    const { client } = await pairNewClient();
    for (let i = 0; i < 25; i++) client.send({ type: 'press', keyId: 'say-hi', requestId: `r-${i}` });
    const messages: Msg[] = [];
    // 25 pressResults plus one RATE_LIMITED error per rejected press.
    for (let i = 0; i < 30; i++) messages.push(await client.next());
    assert.equal(messages.filter((m) => m['code'] === 'RATE_LIMITED').length, 5);
    assert.equal(messages.filter((m) => m['type'] === 'pressResult' && m['ok'] === true).length, 20);
    assert.equal(executed.length, 20);
    client.close();
  });

  it('broadcasts a new layout when the config changes', async () => {
    const { client } = await pairNewClient();
    server.updateConfig(profile('Renamed'));
    const layout = await client.next();
    assert.equal(layout['type'], 'layout');
    assert.equal(layout['profile'].pages[0].keys[0].label, 'Renamed');
    server.updateConfig(profile());
    await client.next();
    client.close();
  });

  it('closes 1009 on frames over 64 KiB', async () => {
    const { client } = await pairNewClient();
    client.send({ type: 'press', keyId: 'say-hi', requestId: 'x'.repeat(70 * 1024) });
    assert.equal((await client.closed).code, 1009);
  });

  it('disconnects a revoked device on its next press (4003)', async () => {
    const { client } = await pairNewClient();
    pairing.revoke(DEVICE);
    client.send({ type: 'press', keyId: 'say-hi', requestId: 'r-1' });
    assert.equal((await client.next())['code'], 'PAIRING_REQUIRED');
    assert.equal((await client.closed).code, 4003);
    assert.equal(executed.length, 0);
  });
});

describe('companion server — key images (v1.1)', () => {
  let dir: string;
  let server: CompanionServer;
  let pairing: PairingService;
  const clients: Client[] = [];
  const png = encodeRgbaPng(4, 4, new Uint8Array(64).fill(0x7f));
  const hash = sha256Hex(png);
  const images = (): ProfileImages => ({ byKey: new Map([['say-hi', hash]]), byHash: new Map([[hash, png]]) });
  const paired: Array<{ deviceId: string }> = [];
  const connections: number[] = [];
  const failures: string[] = [];

  const connect = async (): Promise<Client> => {
    const c = new Client(server.port);
    clients.push(c);
    await c.opened;
    return c;
  };

  const pairNewClient = async (): Promise<{ client: Client; layout: Msg }> => {
    const client = await connect();
    client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: pairing.code });
    assert.equal((await client.next())['type'], 'welcome');
    const layout = await client.next();
    assert.equal(layout['type'], 'layout');
    return { client, layout };
  };

  before(async () => {
    dir = mkdtempSync(join(tmpdir(), 'mobideck-server-img-'));
    pairing = new PairingService({ store: createFileDeviceStore(dir) });
    server = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000002', serverName: 'Test Mac' },
      pairing,
      config: profile(),
      images: images(),
      platform: 'mac',
      executor: { run: async () => ({ ok: false, message: 'blocked', accessibilityBlocked: true }) },
      logger: silent,
      handshakeTimeoutMs: 300,
      events: {
        devicePaired: (d) => paired.push(d),
        connectionsChanged: (d) => connections.push(d.length),
        keyFailed: (f) => failures.push(`${f.keyId}:${f.message}:${f.accessibilityBlocked}`),
      },
    });
  });

  after(async () => {
    for (const c of clients) c.ws.terminate();
    await server.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('puts the image hash on the key in the layout, never the source', async () => {
    const { client, layout } = await pairNewClient();
    const keys = layout['profile'].pages[0].keys;
    assert.equal(keys[0].image, hash);
    assert.equal('image' in keys[1], false);
    client.close();
  });

  it('serves getImage after auth; the client-side hash check passes', async () => {
    const { client } = await pairNewClient();
    client.send({ type: 'getImage', hash });
    const msg = await client.next();
    assert.equal(msg['type'], 'image');
    assert.equal(msg['hash'], hash);
    assert.equal(msg['mime'], 'image/png');
    const bytes = Buffer.from(msg['data'] as string, 'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'), hash);
    assert.deepEqual(bytes, png);
    client.close();
  });

  it('answers an unknown hash with UNKNOWN_IMAGE and stays open', async () => {
    const { client } = await pairNewClient();
    client.send({ type: 'getImage', hash: 'a'.repeat(64) });
    assert.equal((await client.next())['code'], 'UNKNOWN_IMAGE');
    client.send({ type: 'getImage', hash: 'NOT-A-HASH' });
    assert.equal((await client.next())['code'], 'BAD_MESSAGE');
    client.send({ type: 'getImage', hash });
    assert.equal((await client.next())['type'], 'image');
    client.close();
  });

  it('closes 4001 on getImage before authentication', async () => {
    const client = await connect();
    client.send({ type: 'getImage', hash });
    assert.equal((await client.next())['code'], 'NOT_AUTHENTICATED');
    assert.equal((await client.closed).code, 4001);
  });

  it('rate-limits more than 64 getImage per second and stays open', async () => {
    const { client } = await pairNewClient();
    for (let i = 0; i < 70; i++) client.send({ type: 'getImage', hash });
    const messages: Msg[] = [];
    for (let i = 0; i < 70; i++) messages.push(await client.next());
    assert.equal(messages.filter((m) => m['type'] === 'image').length, 64);
    assert.equal(messages.filter((m) => m['code'] === 'RATE_LIMITED').length, 6);
    client.close();
  });

  it('only serves images of the current profile, and re-sends the layout when images change', async () => {
    const { client } = await pairNewClient();
    server.updateConfig(profile(), images()); // identical: no new layout
    server.updateConfig(profile()); // images gone
    const layout = await client.next();
    assert.equal(layout['type'], 'layout');
    assert.equal('image' in layout['profile'].pages[0].keys[0], false);
    client.send({ type: 'getImage', hash });
    assert.equal((await client.next())['code'], 'UNKNOWN_IMAGE');
    server.updateConfig(profile(), images());
    assert.equal((await client.next())['profile'].pages[0].keys[0].image, hash);
    client.close();
  });

  it('reports pairings, connection counts and key failures to observers', async () => {
    paired.length = 0;
    failures.length = 0;
    const { client } = await pairNewClient();
    assert.deepEqual(paired, [{ deviceId: DEVICE, deviceName: 'Pixel 9' }]);
    assert.equal(server.connectedDevices().length, 1);
    client.send({ type: 'press', keyId: 'say-hi', requestId: 'r-1' });
    assert.equal((await client.next())['ok'], false);
    assert.deepEqual(failures, ['say-hi:blocked:true']);
    connections.length = 0;
    client.close();
    await client.closed;
    await new Promise((r) => setTimeout(r, 20));
    assert.deepEqual(connections, [0]);
  });

  it('disconnectDevice closes the phone with PAIRING_REQUIRED (4003)', async () => {
    const { client } = await pairNewClient();
    server.disconnectDevice(DEVICE);
    assert.equal((await client.next())['code'], 'PAIRING_REQUIRED');
    assert.equal((await client.closed).code, 4003);
    assert.equal(server.connectedDevices().length, 0);
  });
});
