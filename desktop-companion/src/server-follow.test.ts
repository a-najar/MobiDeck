// v1.4 follow-the-frontmost-app end to end through the server: a real socket on an ephemeral port,
// a fake frontmost source shared (like the companion does) between the strip and the follow
// service. Nothing here touches the OS or ~/.mobideck.

import { describe, it, after } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { startServer } from './server.ts';
import type { Logger } from './server.ts';
import { PairingService } from './pairing.ts';
import { createFileDeviceStore } from './device-store.ts';
import { validateProfileConfig } from './config.ts';
import { createFollowAppService } from './follow/service.ts';
import { createFrontmostHub } from './follow/shared-frontmost.ts';
import { createStripService } from './strip/service.ts';
import { FakeFrontmost } from './testing/strip-fakes.ts';
import { TestClient as Client } from './testing/ws-client.ts';
import type { Msg } from './testing/ws-client.ts';

const DEVICE = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const silent: Logger = { info() {}, warn() {}, error() {} };

describe('server: follow the frontmost app', () => {
  const dirs: string[] = [];
  after(() => {
    for (const d of dirs) rmSync(d, { recursive: true, force: true });
  });

  it('sends showPage after the layout when a phone connects, then on every mapped app switch', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'mobideck-follow-'));
    dirs.push(dir);
    const parsed = validateProfileConfig({
      name: 'Follow',
      columns: 3,
      rows: 2,
      pages: [
        { id: 'main', name: 'Main', keys: [{ id: 'k', slot: 0, label: 'K', action: { type: 'text', text: 'k' } }] },
        { id: 'browser', name: 'Browser', keys: [] },
      ],
      followApps: { apps: [{ match: 'Safari', page: 'browser' }], defaultPage: 'main' },
    });
    assert.ok(parsed.ok);
    const real = new FakeFrontmost();
    const hub = createFrontmostHub(real);
    const strip = createStripService({ platform: 'mac', logger: silent, deps: { frontmost: hub.subscriber(), sliders: [] } });
    const follow = createFollowAppService({ frontmost: hub.subscriber() });
    const pairing = new PairingService({ store: createFileDeviceStore(dir) });
    const server = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000001', serverName: 'Test Mac' },
      pairing,
      config: parsed.config,
      platform: 'mac',
      executor: { run: async () => ({ ok: true }) },
      logger: silent,
      strip,
      follow,
    });
    // The strip already knows Safari is in front (e.g. the window's preview was open).
    strip.hold('window', true);
    real.emit({ name: 'Safari', bundleId: 'com.apple.Safari' });

    const client = new Client(server.port);
    try {
      await client.opened;
      client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: pairing.code, features: ['folders', 'followApp'] });
      const seen: Msg[] = [];
      while (!seen.some((m) => m['type'] === 'showPage')) seen.push(await client.next());
      const types = seen.map((m) => m['type']);
      assert.equal(types[0], 'welcome');
      assert.ok(types.indexOf('layout') < types.indexOf('showPage'), `layout first: ${types.join(',')}`);
      assert.deepEqual(seen.at(-1), { type: 'showPage', pageId: 'browser', reason: 'app', app: 'Safari' });
      assert.equal(real.starts, 1, 'the strip and follow share one watcher');

      real.emit({ name: 'Notes', bundleId: 'com.apple.Notes' });
      for (;;) {
        const m = await client.next();
        if (m['type'] !== 'showPage') continue;
        assert.deepEqual(m, { type: 'showPage', pageId: 'main', reason: 'app', app: 'Notes' });
        break;
      }
    } finally {
      client.ws.terminate();
      await server.close();
      follow.close();
      strip.close();
    }
    assert.equal(real.active, false, 'nothing keeps watching after close');
  });
});
