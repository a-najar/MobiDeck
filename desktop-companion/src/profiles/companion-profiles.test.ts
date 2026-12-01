// v1.4 decks end to end through startCompanion: temp data dir (a copy of the example profile),
// ephemeral port on 127.0.0.1, no mDNS, fake executor and image loader. Nothing touches
// ~/.mobideck or runs an OS action.

import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { copyFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startCompanion } from '../companion.ts';
import type { CompanionHandle, CompanionOptions } from '../companion.ts';
import { encodeRgbaPng } from '../images/png.ts';
import { TestClient } from '../testing/ws-client.ts';
import type { Msg } from '../testing/ws-client.ts';
import { parsePairingUri } from './pairing-uri.ts';
import { loadSettings } from '../settings.ts';

const EXAMPLE = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'examples', 'profile.example.json');
const DEVICE = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const silent = { info() {}, warn() {}, error() {} };
const icon = encodeRgbaPng(8, 8, new Uint8Array(256).fill(99));

const dirs: string[] = [];
const handles: CompanionHandle[] = [];
const clients: TestClient[] = [];

afterEach(async () => {
  for (const c of clients.splice(0)) c.ws.terminate();
  for (const h of handles.splice(0)) await h.stop();
  for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true });
});

function home(): string {
  const dir = mkdtempSync(join(tmpdir(), 'mobideck-companion-decks-'));
  dirs.push(dir);
  copyFileSync(EXAMPLE, join(dir, 'profile.json'));
  return dir;
}

async function start(dataDir: string, overrides: Partial<CompanionOptions> = {}): Promise<CompanionHandle> {
  const handle = await startCompanion({
    dataDir,
    port: 0,
    host: '127.0.0.1',
    exampleProfilePath: EXAMPLE,
    logger: silent,
    platform: 'mac',
    advertise: false,
    responsibleApp: 'TestTerm',
    executor: { run: async () => ({ ok: true }) },
    imageLoader: { load: async () => icon },
    strip: { frontmost: undefined, levels: undefined, sliders: [], loadAppIcon: async () => undefined },
    ...overrides,
  });
  handles.push(handle);
  return handle;
}

async function nextOfType(client: TestClient, type: string): Promise<Msg> {
  for (let i = 0; i < 20; i++) {
    const msg = await client.next(5000);
    if (msg['type'] === type) return msg;
  }
  throw new Error(`no ${type} message`);
}

async function pair(handle: CompanionHandle): Promise<{ client: TestClient; welcome: Msg; layout: Msg; profiles: Msg }> {
  const client = new TestClient(handle.port);
  clients.push(client);
  await client.opened;
  client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: handle.pairingCode, features: ['profiles', 'keyState'] });
  const welcome = await nextOfType(client, 'welcome');
  const layout = await nextOfType(client, 'layout');
  const profiles = await nextOfType(client, 'profiles');
  return { client, welcome, layout, profiles };
}

describe('companion decks (v1.4 profiles)', () => {
  it('advertises profiles and sends the deck list after the layout', async () => {
    const handle = await start(home());
    const { welcome, layout, profiles } = await pair(handle);
    assert.ok((welcome['features'] as string[]).includes('profiles'));
    assert.equal(layout['profile'].id, 'default');
    assert.deepEqual(profiles, { type: 'profiles', active: 'default', profiles: [{ id: 'default', name: 'My Deck' }] });
  });

  it('selectProfile from a phone switches the deck for every phone and persists it', async () => {
    const dir = home();
    const changes: string[] = [];
    const handle = await start(dir, { events: { profilesChanged: () => changes.push('changed') } });
    const { client, profiles: initial } = await pair(handle);
    assert.equal(initial['profiles'].length, 1);
    const created = handle.profiles.create('Coding');
    assert.ok(created.ok);
    assert.equal((await nextOfType(client, 'profiles'))['profiles'].length, 2, 'the window’s new deck reaches the phone');

    client.send({ type: 'selectProfile', id: 'coding' });
    const layout = await nextOfType(client, 'layout');
    assert.equal(layout['profile'].id, 'coding');
    assert.equal(layout['profile'].name, 'Coding');
    const profiles = await nextOfType(client, 'profiles');
    assert.equal(profiles['active'], 'coding');
    assert.equal(handle.profilePath, join(dir, 'profiles', 'coding.json'));
    assert.equal(loadSettings(dir).settings.activeProfile, 'coding');
    assert.ok(changes.length >= 2);

    client.send({ type: 'selectProfile', id: 'nope' });
    const error = await nextOfType(client, 'error');
    assert.equal(error['code'], 'UNKNOWN_PROFILE');

    // The watch moved to the active deck's file: editing it reaches the phone.
    await new Promise((r) => setTimeout(r, 150)); // let fs.watch arm (FSEvents is asynchronous)
    const json = JSON.parse(readFileSync(handle.profilePath, 'utf8'));
    json.pages[0].name = 'Edited';
    writeFileSync(handle.profilePath, JSON.stringify(json));
    const edited = await nextOfType(client, 'layout');
    assert.equal(edited['profile'].pages[0].name, 'Edited');
  });

  it('restarts on the persisted deck, and falls back to profile.json if it is gone', async () => {
    const dir = home();
    const first = await start(dir);
    assert.ok(first.profiles.create('Studio').ok);
    assert.ok((await first.profiles.select('studio')).ok);
    await first.stop();
    handles.splice(0);

    const second = await start(dir);
    assert.equal(second.layout().config.name, 'Studio');
    assert.equal(second.profiles.view().active, 'studio');
    await second.stop();
    handles.splice(0);

    rmSync(join(dir, 'profiles', 'studio.json'));
    const third = await start(dir);
    assert.equal(third.layout().config.name, 'My Deck');
    assert.equal(third.profilePath, join(dir, 'profile.json'));
  });

  it('a settings save from the window never changes the active deck', async () => {
    const dir = home();
    const handle = await start(dir);
    handle.profiles.create('Keep');
    await handle.profiles.select('keep');
    const settings = handle.settings();
    delete settings.activeProfile;
    handle.setSettings(settings);
    assert.equal(loadSettings(dir).settings.activeProfile, 'keep');
    assert.equal(handle.profiles.view().active, 'keep');
  });

  it('builds a QR pairing link that the strict parser accepts', async () => {
    const handle = await start(home());
    const uri = handle.pairingUri();
    if (uri === undefined) return; // no LAN address on this machine (e.g. a sandboxed CI runner)
    const link = parsePairingUri(uri);
    assert.ok(link);
    assert.equal(link.code, handle.pairingCode);
    assert.equal(link.serverId, handle.serverId);
    assert.equal(link.port, handle.port);
  });
});
