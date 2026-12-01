// v1.4 T4 end to end through the server: clipboard previews reach only keyState clients, pasteClip
// and snippet presses become `text` commands (fake executor, FAKE clipboard — nothing here reads
// this computer's clipboard or types anything).

import { describe, it, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { startServer } from './server.ts';
import type { CompanionServer, Logger } from './server.ts';
import { PairingService } from './pairing.ts';
import { createFileDeviceStore } from './device-store.ts';
import { validateProfileConfig } from './config.ts';
import type { ProfileConfig } from './config.ts';
import type { Command } from './actions/types.ts';
import { MAC_TYPE_TEXT_JXA } from './actions/build-commands.ts';
import { createKeyStateHub } from './keystate/hub.ts';
import type { KeyStateHub } from './keystate/hub.ts';
import { createClipboardHistory } from './clipboard/history.ts';
import type { ClipboardHistory } from './clipboard/history.ts';
import { CLIPBOARD_OFF } from './actions/prepare.ts';
import { FakeClipboard, manualTimers, settle } from './testing/clipboard-fakes.ts';
import { TestClient as Client } from './testing/ws-client.ts';
import type { Msg } from './testing/ws-client.ts';

const silent: Logger = { info() {}, warn() {}, error() {} };

function profile(): ProfileConfig {
  const r = validateProfileConfig({
    name: 'Clips',
    columns: 3,
    rows: 1,
    pages: [
      {
        id: 'main',
        name: 'Main',
        keys: [
          { id: 'clip-1', slot: 0, label: 'Clip 1', action: { type: 'pasteClip', index: 0 } },
          { id: 'clip-2', slot: 1, label: 'Clip 2', action: { type: 'pasteClip', index: 1 } },
          { id: 'sig', slot: 2, label: 'Sig', action: { type: 'snippet', snippet: 'sig' } },
        ],
      },
    ],
    snippets: [{ id: 'sig', name: 'Signature', text: 'Cheers 👋 {date} {{ok}} {clipboard}' }],
  });
  assert.ok(r.ok, r.ok ? '' : JSON.stringify(r.errors));
  return r.config;
}

describe('server: clipboard history and snippets (v1.4 T4)', () => {
  let dir: string;
  let server: CompanionServer;
  let pairing: PairingService;
  let hub: KeyStateHub;
  let clip: FakeClipboard;
  let history: ClipboardHistory;
  let timers: ReturnType<typeof manualTimers>;
  let executed: Command[][];
  const clients: Client[] = [];

  const connect = async (features: string[]): Promise<Client> => {
    const client = new Client(server.port);
    clients.push(client);
    await client.opened;
    // A fresh device per connection: re-pairing one device would invalidate its other session.
    client.send({ type: 'pair', v: 1, deviceId: randomUUID(), deviceName: 'Pixel 9', code: pairing.code, features });
    assert.equal((await client.next())['type'], 'welcome');
    assert.equal((await client.next())['type'], 'layout');
    return client;
  };

  const nextOf = async (client: Client, type: string): Promise<Msg> => {
    for (;;) {
      const m = await client.next();
      if (m['type'] === type) return m;
    }
  };

  before(async () => {
    dir = mkdtempSync(join(tmpdir(), 'mobideck-clip-'));
    pairing = new PairingService({ store: createFileDeviceStore(dir) });
    hub = createKeyStateHub({ minIntervalMs: 0 });
    clip = new FakeClipboard();
    timers = manualTimers();
    history = createClipboardHistory({ hub, reader: clip, settings: { enabled: false, maxItems: 8 }, setTimer: timers.setTimer });
    server = await startServer({
      port: 0,
      host: '127.0.0.1',
      identity: { serverId: 'b1d0c0de-0000-4000-8000-000000000002', serverName: 'Test Mac' },
      pairing,
      config: profile(),
      platform: 'mac',
      now: () => new Date(2026, 4, 6, 7, 8),
      executor: {
        async run(commands) {
          executed.push(commands);
          return { ok: true };
        },
      },
      logger: silent,
      keyStates: hub,
      clipboard: history,
    });
  });

  beforeEach(() => {
    executed = [];
  });

  after(async () => {
    for (const c of clients) c.ws.terminate();
    await server.close();
    history.close();
    hub.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('with history off: no clipboard read, no previews, and a paste answers ok:false', async () => {
    clip.copy('private');
    const client = await connect(['keyState']);
    await timers.fire();
    assert.equal(clip.reads, 0);
    client.send({ type: 'press', keyId: 'clip-1', requestId: 'r1' });
    const result = await nextOf(client, 'pressResult');
    assert.equal(result['ok'], false);
    assert.equal(result['message'], CLIPBOARD_OFF);
    assert.equal(executed.length, 0);
    client.ws.terminate();
    await settle();
  });

  it('with history on: previews go only to keyState clients; a tap types the full text', async () => {
    history.setSettings({ enabled: true, maxItems: 8 });
    const plain = await connect([]);
    const renders = await connect(['keyState']);
    await settle();
    clip.copy('A rather long piece of copied text that must never travel whole');
    await timers.fire();
    let state = await nextOf(renders, 'keyState');
    while (!JSON.stringify(state).includes('A rather')) state = await nextOf(renders, 'keyState');
    const keys = state['keys'] as Array<{ id: string; label?: string }>;
    const first = keys.find((k) => k.id === 'clip-1');
    assert.ok(first?.label && first.label.length <= 24, JSON.stringify(state));
    assert.ok(!JSON.stringify(state).includes('never travel whole'));

    plain.send({ type: 'press', keyId: 'clip-1', requestId: 'p1' });
    const answer = await plain.next();
    assert.equal(answer['type'], 'pressResult', 'a client without keyState must never get clipboard previews');
    assert.equal(answer['ok'], true);
    assert.equal(executed.length, 1);
    assert.deepEqual(executed[0]![0]!.args, ['-l', 'JavaScript', '-e', MAC_TYPE_TEXT_JXA]);
    assert.equal(executed[0]![0]!.env['MD_TEXT'], 'A rather long piece of copied text that must never travel whole');

    // What was on the clipboard when history was switched on is the second item.
    renders.send({ type: 'press', keyId: 'clip-2', requestId: 'p2' });
    assert.equal((await nextOf(renders, 'pressResult'))['ok'], true);
    assert.equal(executed[1]![0]!.env['MD_TEXT'], 'private');
    plain.ws.terminate();
    renders.ws.terminate();
    await settle();
  });

  it('a snippet key types its expanded text through the Unicode typing path', async () => {
    clip.copy('CLIP');
    const client = await connect([]);
    client.send({ type: 'press', keyId: 'sig', requestId: 's1' });
    const result = await nextOf(client, 'pressResult');
    assert.equal(result['ok'], true);
    assert.equal(executed[0]![0]!.env['MD_TEXT'], 'Cheers 👋 2026-05-06 {ok} CLIP');
    assert.ok(!executed[0]![0]!.args.join(' ').includes('Cheers'));
    client.ws.terminate();
    await settle();
  });

  it('turning history off clears the previews on the phone', async () => {
    history.setSettings({ enabled: true, maxItems: 8 });
    clip.copy('visible');
    const client = await connect(['keyState']);
    await settle();
    await timers.fire();
    history.setSettings({ enabled: false, maxItems: 8 });
    assert.deepEqual(hub.snapshot(), []);
    assert.equal(history.item(0), undefined);
    // The phone gets id-only entries (clear) for every clipboard key.
    const cleared = (m: Msg): boolean => (m['keys'] as Array<Record<string, unknown>>).every((k) => Object.keys(k).length === 1);
    let state = await nextOf(client, 'keyState');
    while (!cleared(state)) state = await nextOf(client, 'keyState');
    assert.deepEqual((state['keys'] as Array<{ id: string }>).map((k) => k.id).sort(), ['clip-1', 'clip-2']);
    client.ws.terminate();
    await settle();
  });
});
