// v1.4 wiring of the server: features, gestures routing, folder/back/toggle/live presses, keyState
// broadcast, profiles, remote input gating and rate limits. Real sockets on an ephemeral port,
// fake executor and fake services — nothing here touches the OS or ~/.mobideck.

import { describe, it, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { startServer } from './server.ts';
import type { CompanionServer, Logger } from './server.ts';
import { PairingService } from './pairing.ts';
import { createFileDeviceStore } from './device-store.ts';
import { validateProfileConfig } from './config.ts';
import type { ConfigKey, ProfileConfig } from './config.ts';
import type { Command } from './actions/types.ts';
import { createKeyStateHub } from './keystate/hub.ts';
import type { KeyStateHub } from './keystate/hub.ts';
import type { LiveKeyService } from './live/service.ts';
import type { RemoteInput } from './remote-input/service.ts';
import type { ProfileSwitcher } from './profiles/switcher.ts';
import { TestClient as Client } from './testing/ws-client.ts';
import type { Msg } from './testing/ws-client.ts';

const DEVICE = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const silent: Logger = { info() {}, warn() {}, error() {} };
const CLIENT_FEATURES = ['keyState', 'gestures', 'folders', 'followApp', 'profiles', 'pointer', 'keyboard'];

function profile(): ProfileConfig {
  const r = validateProfileConfig({
    name: 'V14',
    columns: 3,
    rows: 2,
    pages: [
      {
        id: 'main',
        name: 'Main',
        keys: [
          {
            id: 'multi-key',
            slot: 0,
            label: 'Tap',
            action: { type: 'text', text: 'tap' },
            holdAction: { type: 'text', text: 'hold' },
            doubleAction: { type: 'text', text: 'double' },
          },
          { id: 'plain', slot: 1, label: 'Plain', action: { type: 'text', text: 'plain' } },
          { id: 'mute', slot: 2, label: 'Mute', toggle: { builtin: 'micMute' } },
          { id: 'cpu', slot: 3, label: 'CPU', live: { source: 'cpu' } },
          { id: 'apps', slot: 4, label: 'Apps', folder: 'apps-folder' },
        ],
      },
      { id: 'apps-folder', name: 'Apps', hidden: true, keys: [{ id: 'apps-back', slot: 0, label: 'Back', back: true }] },
    ],
  });
  assert.ok(r.ok, r.ok ? '' : JSON.stringify(r.errors));
  return r.config;
}

describe('companion server v1.4', () => {
  let dir: string;
  let server: CompanionServer;
  let pairing: PairingService;
  let hub: KeyStateHub;
  let executed: Command[][];
  let toggles: string[];
  let inputs: string[];
  let selected: string[];
  let profileListeners: Array<() => void>;
  const clients: Client[] = [];

  const live: LiveKeyService = {
    setProfile() {},
    hold() {},
    async pressToggle(key: ConfigKey) {
      toggles.push(key.id);
      hub.set([{ id: key.id, on: true }]);
      return { ok: true };
    },
    close() {},
  };
  const remoteInput: RemoteInput = {
    setSettings() {},
    async pointer(dx, dy) {
      inputs.push(`pointer ${dx},${dy}`);
      return { ok: true };
    },
    async scroll(dx, dy) {
      inputs.push(`scroll ${dx},${dy}`);
      return { ok: true };
    },
    async click(button, state) {
      inputs.push(`click ${button} ${state}`);
      return { ok: true };
    },
    async typeText(text) {
      inputs.push(`text ${text}`);
      return { ok: true };
    },
    async typeKey(key, modifiers) {
      inputs.push(`key ${[...modifiers, key].join('+')}`);
      return { ok: true };
    },
    releaseAll() {
      inputs.push('releaseAll');
    },
    close() {},
  };
  let active = 'default';
  const profiles: ProfileSwitcher = {
    activeId: () => active,
    list: () => [
      { id: 'default', name: 'Default' },
      { id: 'code', name: 'Coding' },
    ],
    async select(id) {
      selected.push(id);
      if (id !== 'default' && id !== 'code') return { ok: false, code: 'UNKNOWN_PROFILE', message: `No profile ${id}` };
      active = id;
      for (const l of profileListeners) l();
      return { ok: true };
    },
    subscribe(listener) {
      profileListeners.push(listener);
      return () => {};
    },
  };

  const connect = async (features: string[] = CLIENT_FEATURES): Promise<{ client: Client; welcome: Msg; layout: Msg; profilesMsg: Msg }> => {
    const client = new Client(server.port);
    clients.push(client);
    await client.opened;
    client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: pairing.code, features });
    const welcome = await client.next();
    const layout = await client.next();
    const profilesMsg = await client.next();
    return { client, welcome, layout, profilesMsg };
  };

  /** Next message that isn't a keyState (pressResult answers can race with key-state pushes). */
  const nextOf = async (client: Client, type: string): Promise<Msg> => {
    for (;;) {
      const m = await client.next();
      if (m['type'] === type) return m;
    }
  };

  before(async () => {
    dir = mkdtempSync(join(tmpdir(), 'mobideck-v14-'));
    pairing = new PairingService({ store: createFileDeviceStore(dir) });
    hub = createKeyStateHub({ minIntervalMs: 0 });
    profileListeners = [];
    server = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000001', serverName: 'Test Mac' },
      pairing,
      config: profile(),
      platform: 'mac',
      executor: {
        async run(commands) {
          executed.push(commands);
          return { ok: true };
        },
      },
      logger: silent,
      keyStates: hub,
      live,
      remoteInput,
      profiles,
    });
  });

  beforeEach(() => {
    executed = [];
    toggles = [];
    inputs = [];
    selected = [];
  });

  after(async () => {
    for (const c of clients) c.ws.terminate();
    await server.close();
    hub.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('advertises features, sends the v1.4 layout fields and the profile list', async () => {
    const { welcome, layout, profilesMsg } = await connect();
    assert.deepEqual(welcome['features'], ['gestures', 'profiles']);
    const wire = layout['profile'];
    assert.equal(wire.id, 'default');
    const keys = wire.pages[0].keys;
    assert.deepEqual(keys.find((k: Msg) => k.id === 'multi-key').gestures, ['hold', 'double']);
    assert.equal(keys.find((k: Msg) => k.id === 'mute').toggle, true);
    assert.equal(keys.find((k: Msg) => k.id === 'mute').icon, 'mic');
    assert.equal(keys.find((k: Msg) => k.id === 'cpu').icon, 'cpu');
    assert.equal(keys.find((k: Msg) => k.id === 'apps').folder, 'apps-folder');
    assert.equal(wire.pages[1].hidden, true);
    assert.equal(wire.pages[1].keys[0].back, true);
    assert.deepEqual(profilesMsg, { type: 'profiles', active: 'default', profiles: [{ id: 'default', name: 'Default' }, { id: 'code', name: 'Coding' }] });
  });

  it('routes tap / hold / double to the right action', async () => {
    const { client } = await connect();
    for (const gesture of ['tap', 'hold', 'double']) {
      client.send({ type: 'press', keyId: 'multi-key', requestId: gesture, gesture });
      const result = await nextOf(client, 'pressResult');
      assert.equal(result['ok'], true);
    }
    assert.deepEqual(
      executed.map((c) => c[0]?.env['MD_TEXT']),
      ['tap', 'hold', 'double'],
    );
  });

  it('answers ok:false for a gesture the key does not have, without running anything', async () => {
    const { client } = await connect();
    client.send({ type: 'press', keyId: 'plain', requestId: 'r1', gesture: 'hold' });
    const result = await nextOf(client, 'pressResult');
    assert.equal(result['ok'], false);
    assert.match(result['message'], /no hold action/);
    assert.equal(executed.length, 0);
  });

  it('folder and back keys answer old clients with ok:false', async () => {
    const { client } = await connect();
    for (const keyId of ['apps', 'apps-back']) {
      client.send({ type: 'press', keyId, requestId: keyId });
      const result = await nextOf(client, 'pressResult');
      assert.equal(result['ok'], false);
      assert.match(result['message'], /Update MobiDeck/);
    }
    assert.equal(executed.length, 0);
  });

  it('a toggle press goes to the live service and its state is pushed as keyState', async () => {
    const { client } = await connect();
    client.send({ type: 'press', keyId: 'mute', requestId: 't1' });
    const state = await nextOf(client, 'keyState');
    assert.deepEqual(state['keys'], [{ id: 'mute', on: true }]);
    assert.equal((await nextOf(client, 'pressResult'))['ok'], true);
    assert.deepEqual(toggles, ['mute']);
    hub.set([{ id: 'mute' }]); // clear for the next test
  });

  it('a display-only live key answers ok without running anything', async () => {
    const { client } = await connect();
    client.send({ type: 'press', keyId: 'cpu', requestId: 'c1' });
    assert.equal((await nextOf(client, 'pressResult'))['ok'], true);
    assert.equal(executed.length, 0);
  });

  it('keyState goes only to clients that listed keyState, filtered to layout keys; new clients get a replace snapshot', async () => {
    const { client: renders } = await connect();
    const { client: old } = await connect(['folders']);
    hub.set([{ id: 'cpu', caption: '42%', value: 0.42 }, { id: 'not-a-key', label: 'x' }]);
    const pushed = await nextOf(renders, 'keyState');
    assert.deepEqual(pushed['keys'], [{ id: 'cpu', caption: '42%', value: 0.42 }]);

    old.send({ type: 'press', keyId: 'cpu', requestId: 'o1' });
    const oldNext = await old.next();
    assert.equal(oldNext['type'], 'pressResult', 'a client without keyState must not get keyState');
    hub.set([{ id: 'cpu' }]);
  });

  it('a late joiner gets the current overrides as one replace:true keyState right after the layout', async () => {
    hub.set([{ id: 'cpu', caption: '7%' }]);
    const client = new Client(server.port);
    clients.push(client);
    await client.opened;
    client.send({ type: 'pair', v: 1, deviceId: DEVICE, deviceName: 'Pixel 9', code: pairing.code, features: ['keyState'] });
    assert.equal((await client.next())['type'], 'welcome');
    assert.equal((await client.next())['type'], 'layout');
    assert.deepEqual(await client.next(), { type: 'keyState', replace: true, keys: [{ id: 'cpu', caption: '7%' }] });
    assert.equal((await client.next())['type'], 'profiles');
    hub.set([{ id: 'cpu' }]);
  });

  it('selectProfile goes to the switcher; unknown ids answer UNKNOWN_PROFILE; changes broadcast profiles', async () => {
    const { client } = await connect();
    client.send({ type: 'selectProfile', id: 'code' });
    const msg = await nextOf(client, 'profiles');
    assert.equal(msg['active'], 'code');
    client.send({ type: 'selectProfile', id: 'nope' });
    const err = await nextOf(client, 'error');
    assert.equal(err['code'], 'UNKNOWN_PROFILE');
    assert.deepEqual(selected, ['code', 'nope']);
    active = 'default';
  });

  it('remote input is FEATURE_DISABLED until advertised, then reaches the service', async () => {
    const { client } = await connect();
    client.send({ type: 'pointer', dx: 1, dy: 2 });
    assert.equal((await nextOf(client, 'error'))['code'], 'FEATURE_DISABLED');
    client.send({ type: 'typeText', text: 'hi' });
    assert.equal((await nextOf(client, 'error'))['code'], 'FEATURE_DISABLED');
    assert.deepEqual(inputs, []);

    server.setFeatures(['gestures', 'profiles', 'pointer', 'keyboard']);
    assert.deepEqual(await nextOf(client, 'features'), { type: 'features', features: ['gestures', 'profiles', 'pointer', 'keyboard'] });
    client.send({ type: 'pointer', dx: 1, dy: 2 });
    client.send({ type: 'scroll', dx: 0, dy: -3 });
    client.send({ type: 'click', button: 'right' });
    client.send({ type: 'typeText', text: 'hi' });
    client.send({ type: 'typeKey', key: 'a', modifiers: ['cmd'] });
    for (let i = 0; i < 50 && inputs.length < 5; i++) await new Promise((r) => setTimeout(r, 10));
    assert.deepEqual(inputs, ['pointer 1,2', 'scroll 0,-3', 'click right click', 'text hi', 'key cmd+a']);
    server.setFeatures(['gestures', 'profiles']);
  });

  it('remote input over the rate limit is dropped with at most one RATE_LIMITED per second; closing releases buttons', async () => {
    server.setFeatures(['gestures', 'profiles', 'pointer', 'keyboard']);
    const { client } = await connect();
    for (let i = 0; i < 40; i++) client.send({ type: 'click', button: 'left' });
    const err = await nextOf(client, 'error');
    assert.equal(err['code'], 'RATE_LIMITED');
    for (let i = 0; i < 50 && inputs.filter((x) => x.startsWith('click')).length < 30; i++) await new Promise((r) => setTimeout(r, 10));
    assert.equal(inputs.filter((x) => x.startsWith('click')).length, 30);
    client.close();
    for (let i = 0; i < 50 && !inputs.includes('releaseAll'); i++) await new Promise((r) => setTimeout(r, 10));
    assert.ok(inputs.includes('releaseAll'));
    server.setFeatures(['gestures', 'profiles']);
  });

  it('v1.4 messages before authentication close with NOT_AUTHENTICATED', async () => {
    for (const msg of [{ type: 'pointer', dx: 1, dy: 1 }, { type: 'selectProfile', id: 'code' }, { type: 'typeKey', key: 'a' }]) {
      const client = new Client(server.port);
      clients.push(client);
      await client.opened;
      client.send(msg);
      const err = await client.next();
      assert.equal(err['code'], 'NOT_AUTHENTICATED');
      assert.equal((await client.closed).code, 4001);
    }
  });

  it('a non-tap gesture is FEATURE_DISABLED when gestures are not advertised', async () => {
    server.setFeatures(['profiles']);
    const { client } = await connect();
    client.send({ type: 'press', keyId: 'multi-key', requestId: 'g', gesture: 'hold' });
    assert.equal((await nextOf(client, 'error'))['code'], 'FEATURE_DISABLED');
    assert.equal(executed.length, 0);
    server.setFeatures(['gestures', 'profiles']);
  });
});
