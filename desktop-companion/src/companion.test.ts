// startCompanion end to end: temp data dir, ephemeral port, no mDNS, fake executor and fake
// image loader. Nothing touches ~/.mobideck, spawns a process or runs an OS action.

import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:net';
import type { AddressInfo } from 'node:net';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { CompanionStartError, startCompanion } from './companion.ts';
import type { CompanionHandle, CompanionOptions, KeyFailure } from './companion.ts';
import type { ImageLoader } from './images/resolver.ts';
import { encodeRgbaPng, sha256Hex } from './images/png.ts';
import { TestClient } from './testing/ws-client.ts';
import { FakeFrontmost, FakeLevels, FakeSlider } from './testing/strip-fakes.ts';

const EXAMPLE = join(dirname(fileURLToPath(import.meta.url)), '..', 'examples', 'profile.example.json');
const DEVICE = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const silent = { info() {}, warn() {}, error() {} };
const icon = encodeRgbaPng(8, 8, new Uint8Array(256).fill(99));

const fakeLoader: ImageLoader = { load: async () => icon };

const dirs: string[] = [];
const handles: CompanionHandle[] = [];
const clients: TestClient[] = [];

afterEach(async () => {
  for (const c of clients.splice(0)) c.ws.terminate();
  for (const h of handles.splice(0)) await h.stop();
  for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
});

function tempDir(): string {
  const dir = mkdtempSync(join(tmpdir(), 'mobideck-companion-'));
  dirs.push(dir);
  return dir;
}

async function start(overrides: Partial<CompanionOptions> = {}): Promise<CompanionHandle> {
  const handle = await startCompanion({
    dataDir: overrides.dataDir ?? tempDir(),
    port: 0,
    host: '127.0.0.1',
    exampleProfilePath: EXAMPLE,
    logger: silent,
    platform: 'mac',
    advertise: false,
    responsibleApp: 'TestTerm',
    executor: { run: async () => ({ ok: true }) },
    imageLoader: fakeLoader,
    // No real frontmost/volume watchers or slider backends in tests.
    strip: { frontmost: undefined, levels: undefined, sliders: [], loadAppIcon: async () => undefined },
    ...overrides,
  });
  handles.push(handle);
  return handle;
}

async function pair(handle: CompanionHandle): Promise<{ client: TestClient; layout: Record<string, any> }> {
  const client = new TestClient(handle.port);
  clients.push(client);
  await client.opened;
  client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: handle.pairingCode });
  assert.equal((await client.next())['type'], 'welcome');
  const layout = await client.next();
  assert.equal(layout['type'], 'layout');
  assert.equal((await client.next())['type'], 'strip'); // v1.2: the strip follows the layout
  assert.equal((await client.next())['type'], 'profiles'); // v1.4: then the deck list
  return { client, layout };
}

describe('startCompanion', () => {
  it('creates profile.json from the example and serves its automatic openApp icons', async () => {
    const dir = tempDir();
    const handle = await start({ dataDir: dir });
    assert.ok(existsSync(join(dir, 'profile.json')));
    assert.equal(handle.profilePath, join(dir, 'profile.json'));
    assert.match(handle.pairingCode, /^\d{6}$/);

    const { client, layout } = await pair(handle);
    const apps = layout['profile'].pages[1].keys as Array<Record<string, string>>;
    assert.ok(apps.length > 0);
    for (const key of apps) {
      assert.equal(key['image'], sha256Hex(icon), key['id']);
    }
    // v1.3: the example is calm — named icons, no emoji glyphs, no colours.
    const keys = (layout['profile'].pages as Array<{ keys: Array<Record<string, string>> }>).flatMap((p) => p.keys);
    for (const key of keys) {
      assert.equal(key['glyph'], undefined, key['id']);
      assert.equal(key['background'], undefined, key['id']);
      assert.equal(key['foreground'], undefined, key['id']);
    }
    assert.equal(layout['profile'].pages[0].keys[1].icon, 'play-pause');
    // Keys without openApp and without an explicit image get none.
    assert.equal(layout['profile'].pages[0].keys[0].image, undefined);

    client.send({ type: 'getImage', hash: sha256Hex(icon) });
    const image = await client.next();
    assert.equal(sha256Hex(Buffer.from(image['data'], 'base64')), image['hash']);
  });

  it('reports PORT_IN_USE when the port is taken', async () => {
    const blocker = createServer();
    await new Promise<void>((r) => blocker.listen(0, '127.0.0.1', () => r()));
    const port = (blocker.address() as AddressInfo).port;
    try {
      await assert.rejects(start({ port }), (error: unknown) => error instanceof CompanionStartError && error.code === 'PORT_IN_USE');
    } finally {
      blocker.close();
    }
  });

  it('reports CONFIG_INVALID with the problem path', async () => {
    const dir = tempDir();
    writeFileSync(join(dir, 'profile.json'), JSON.stringify({ name: 'x', columns: 99, rows: 1, pages: [] }));
    await assert.rejects(start({ dataDir: dir }), (error: unknown) => error instanceof CompanionStartError && error.code === 'CONFIG_INVALID' && /columns/.test(error.message));
  });

  it('emits pairing, connection, code-rotation and revoke events; revoke disconnects the phone', async () => {
    const seen: string[] = [];
    const handle = await start({
      events: {
        pairingCodeChanged: () => seen.push('code'),
        devicePaired: (d) => seen.push(`paired:${d.deviceName}`),
        connectionsChanged: (d) => seen.push(`connections:${d.length}`),
        deviceRevoked: (id) => seen.push(`revoked:${id === DEVICE}`),
      },
    });
    const { client } = await pair(handle);
    assert.deepEqual(seen, ['code', 'connections:1', 'paired:Pixel 9']);
    assert.deepEqual(handle.devices().map((d) => [d.deviceName, d.connected]), [['Pixel 9', true]]);
    assert.equal(JSON.stringify(handle.devices()).includes('tokenHash'), false);

    assert.equal(handle.revoke(DEVICE), true);
    assert.equal((await client.next())['code'], 'PAIRING_REQUIRED');
    assert.equal((await client.closed).code, 4003);
    assert.deepEqual(seen.slice(3), ['connections:0', 'revoked:true']);
    assert.deepEqual(handle.devices(), []);
    assert.equal(handle.revoke(DEVICE), false);
  });

  it('reports key failures and the accessibility block with the responsible app', async () => {
    const failures: KeyFailure[] = [];
    const blocked: Array<string | undefined> = [];
    const handle = await start({
      executor: { run: async () => ({ ok: false, message: 'macOS blocked the keystroke…', accessibilityBlocked: true }) },
      events: { keyFailed: (f) => failures.push(f), accessibilityBlocked: (app) => blocked.push(app) },
    });
    const { client } = await pair(handle);
    client.send({ type: 'press', keyId: 'snippet-thanks', requestId: 'r-1' });
    assert.equal((await client.next())['ok'], false);
    assert.equal(failures[0]?.keyId, 'snippet-thanks');
    assert.ok(failures[0]?.at instanceof Date);
    assert.deepEqual(blocked, ['TestTerm']);
  });

  it('does not hold the layout back for slow images, then re-broadcasts with them', async () => {
    let release!: () => void;
    const gate = new Promise<void>((r) => (release = r));
    const t0 = Date.now();
    const handle = await start({
      imageWaitMs: 50,
      imageLoader: {
        async load() {
          await gate;
          return icon;
        },
      },
    });
    assert.ok(Date.now() - t0 < 2000);
    const { client, layout } = await pair(handle);
    assert.equal(layout['profile'].pages[1].keys[0].image, undefined);
    release();
    const next = await client.next();
    assert.equal(next['type'], 'layout');
    assert.equal(next['profile'].pages[1].keys[0].image, sha256Hex(icon));
  });

  it('hot-reloads profile.json, resolving images for the new version', async () => {
    const dir = tempDir();
    const iconPath = join(dir, 'custom.png');
    const custom = encodeRgbaPng(3, 3, new Uint8Array(36).fill(5));
    writeFileSync(iconPath, custom);
    const reloaded: string[] = [];
    const handle = await start({
      dataDir: dir,
      imageLoader: { load: async (source) => (source.kind === 'file' ? readFileSync(source.path) : icon) },
      events: { configReloaded: () => reloaded.push('ok'), configError: () => reloaded.push('error') },
    });
    const { client } = await pair(handle);
    await new Promise((r) => setTimeout(r, 150)); // let fs.watch arm (FSEvents is asynchronous)
    const profile = JSON.parse(readFileSync(handle.profilePath, 'utf8'));
    profile.pages[0].keys[0].image = 'custom.png'; // relative → profile dir
    writeFileSync(handle.profilePath, JSON.stringify(profile));
    const layout = await client.next(5000);
    assert.equal(layout['profile'].pages[0].keys[0].image, sha256Hex(custom));
    writeFileSync(handle.profilePath, '{ broken');
    for (let i = 0; i < 100 && !reloaded.includes('error'); i++) await new Promise((r) => setTimeout(r, 20));
    assert.deepEqual(reloaded, ['ok', 'error']);
  });

  it('Touch strip: preview for the window, change events, strip item images, frontmost icons', async () => {
    const dir = tempDir();
    const example = JSON.parse(readFileSync(EXAMPLE, 'utf8'));
    example.touchStrip = { items: [{ id: 'obs', label: 'OBS', image: 'app:OBS', action: { type: 'hotkey', keys: ['cmd', 'shift', 'r'] } }] };
    writeFileSync(join(dir, 'profile.json'), JSON.stringify(example));
    const frontmost = new FakeFrontmost();
    const appIcon = encodeRgbaPng(2, 2, new Uint8Array(16).fill(7));
    let changes = 0;
    const handle = await start({
      dataDir: dir,
      strip: { frontmost, levels: new FakeLevels(), sliders: [new FakeSlider('volume')], loadAppIcon: async () => ({ hash: sha256Hex(appIcon), bytes: appIcon }) },
      events: { stripChanged: () => changes++ },
    });
    const preview = handle.stripPreview();
    assert.equal(preview.source, 'profile-items');
    assert.equal(preview.watching, false);
    const obs = preview.message.items[0];
    assert.equal(obs?.kind === 'button' && obs.image, sha256Hex(icon), 'strip item images go through the profile image pipeline');
    assert.ok(handle.imageBytes(sha256Hex(icon)));

    handle.holdStripPreview(true); // the window's preview keeps the watcher running without a phone
    assert.equal(frontmost.active, true);
    frontmost.emit({ name: 'Finder', bundleId: 'com.apple.finder', path: '/System/Library/CoreServices/Finder.app' });
    for (let i = 0; i < 50 && handle.stripPreview().message.app?.image === undefined; i++) await new Promise((r) => setTimeout(r, 5));
    const finder = handle.stripPreview();
    assert.equal(finder.source, 'built-in-app');
    assert.deepEqual(finder.message.app, { name: 'Finder', image: sha256Hex(appIcon) });
    assert.ok(handle.imageBytes(sha256Hex(appIcon)));
    assert.ok(changes >= 2);
    handle.holdStripPreview(false);
    assert.equal(frontmost.active, false);
  });
});

describe('startCompanion v1.5 camera relay', () => {
  it('is off unless configured: no camera feature and no status', async () => {
    const handle = await start();
    assert.equal(handle.cameraStatus(), undefined);
  });

  it('connects to the (fake) extension, advertises camera and reports the status', async () => {
    const { FakeCameraExtension } = await import('./testing/fake-camera-extension.ts');
    const ext = new FakeCameraExtension();
    const port = await ext.listen(0);
    try {
      let changes = 0;
      const handle = await start({ camera: { port }, events: { cameraChanged: () => changes++ } });
      await ext.until(() => ext.controls().length >= 2);
      assert.deepEqual(ext.controls()[0], { hello: 'mobideck', v: 1 });
      ext.sendDemand({ want: true, width: 1280, height: 720, fps: 30 });
      await ext.until(() => handle.cameraStatus()?.demand.want === true);
      assert.equal(handle.cameraStatus()?.extensionConnected, true);
      assert.ok(changes > 0);

      const client = new TestClient(handle.port);
      clients.push(client);
      await client.opened;
      client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: handle.pairingCode, features: ['camera'] });
      const welcome = await client.next();
      assert.ok((welcome['features'] as string[]).includes('camera'));
      await handle.stop();
      await ext.until(() => ext.connected === 0);
    } finally {
      await ext.close();
    }
  });
  it('serves the loopback stream for OBS (ephemeral port) and counts the Webcam window as demand', async () => {
    const { FakeCameraExtension } = await import('./testing/fake-camera-extension.ts');
    const ext = new FakeCameraExtension();
    const relayPort = await ext.listen(0);
    const placeholderJpegPath = join(dirname(fileURLToPath(import.meta.url)), '..', 'assets', 'webcam-placeholder.jpg');
    try {
      const handle = await start({ camera: { port: relayPort }, webcamHttp: { port: 0, placeholderJpegPath } });
      const url = handle.cameraStatus()?.streamUrl;
      assert.match(url ?? '', /^http:\/\/127\.0\.0\.1:\d+\/webcam$/);
      assert.doesNotMatch(url!, /:7720\//);
      const page = await fetch(url!);
      assert.equal(page.status, 200);
      assert.match(await page.text(), /MobiDeck Webcam/);
      assert.equal(handle.cameraStatus()?.demand.want, false);
      handle.setWebcamWindowOpen(true);
      handle.setWebcamWindowOpen(true); // once
      assert.deepEqual([handle.cameraStatus()?.windowOpen, handle.cameraStatus()?.demand.want], [true, true]);
      handle.setWebcamWindowOpen(false);
      assert.deepEqual([handle.cameraStatus()?.windowOpen, handle.cameraStatus()?.demand.want], [false, false]);
      await handle.stop();
      await assert.rejects(fetch(url!), 'the stream server is closed with the companion');
    } finally {
      await ext.close();
    }
  });

  it('a taken stream port only turns the OBS route off', async () => {
    const { FakeCameraExtension } = await import('./testing/fake-camera-extension.ts');
    const ext = new FakeCameraExtension();
    const relayPort = await ext.listen(0);
    const blocker = createServer();
    await new Promise<void>((resolve) => blocker.listen(0, '127.0.0.1', resolve));
    const taken = (blocker.address() as AddressInfo).port;
    const warnings: string[] = [];
    try {
      const handle = await start({
        camera: { port: relayPort },
        webcamHttp: { port: taken, placeholderJpegPath: join(dirname(fileURLToPath(import.meta.url)), '..', 'assets', 'webcam-placeholder.jpg') },
        logger: { info() {}, warn: (m) => void warnings.push(m), error() {} },
      });
      assert.equal(handle.cameraStatus()?.streamUrl, null);
      assert.ok(warnings.some((w) => w.includes(`port ${taken} is already in use`)), warnings.join('\n'));
      await handle.stop();
    } finally {
      blocker.close();
      await ext.close();
    }
  });
});
