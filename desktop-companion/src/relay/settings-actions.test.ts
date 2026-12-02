// v1.6 settings (relay.*), the sendClipboard / sendFiles actions and their catalogue entries.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { join } from 'node:path';
import { DEFAULT_SETTINGS, defaultDownloadDir, resolveRelaySettings, validateSettings } from '../settings.ts';
import type { MachineSettings } from '../settings.ts';
import { validateAction } from '../actions/validate.ts';
import type { ValidationError } from '../actions/validate.ts';
import { buildCommands } from '../actions/build-commands.ts';
import { buildCatalogKey, parseActionParams } from '../action-catalog.ts';
import { relayActionFor } from '../server.ts';
import { validateProfileConfig } from '../config.ts';

const PEER = 'b0000000-0000-4000-8000-00000000000b';

describe('relay settings', () => {
  it('absent → both receive switches on, files into <home>/Downloads/MobiDeck', () => {
    const base = structuredClone(DEFAULT_SETTINGS) as MachineSettings;
    assert.deepEqual(resolveRelaySettings(base, '/home/u'), { receiveFiles: true, receiveClipboard: true, downloadDir: join('/home/u', 'Downloads', 'MobiDeck') });
    assert.equal(defaultDownloadDir('/h'), join('/h', 'Downloads', 'MobiDeck'));
    assert.deepEqual(resolveRelaySettings({ ...base, relay: { receiveFiles: false, receiveClipboard: true, downloadDir: '/data/in' } }, '/home/u'), { receiveFiles: false, receiveClipboard: true, downloadDir: '/data/in' });
  });

  it('validates relay.* and fills missing fields with defaults', () => {
    const ok = validateSettings({ relay: { receiveClipboard: false } });
    assert.ok(ok.ok);
    if (ok.ok) assert.deepEqual(ok.settings.relay, { receiveFiles: true, receiveClipboard: false });
    const dir = validateSettings({ relay: { downloadDir: '/Volumes/Data/MobiDeck' } });
    assert.ok(dir.ok && dir.settings.relay?.downloadDir === '/Volumes/Data/MobiDeck');
    assert.ok(validateSettings({ relay: { downloadDir: 'C:\\Users\\me\\Downloads' } }).ok);
    for (const bad of [{ relay: 1 }, { relay: { receiveFiles: 'yes' } }, { relay: { downloadDir: 'relative/dir' } }, { relay: { downloadDir: '/a\nb' } }, { relay: { downloadDir: `/${'x'.repeat(1024)}` } }]) {
      assert.equal(validateSettings(bad).ok, false, JSON.stringify(bad).slice(0, 60));
    }
    const plain = validateSettings({});
    assert.ok(plain.ok && plain.settings.relay === undefined, 'nothing written until changed');
  });
});

describe('sendClipboard / sendFiles actions', () => {
  const check = (value: unknown, multiDepth = false): { action: unknown; errors: ValidationError[] } => {
    const errors: ValidationError[] = [];
    const action = validateAction(multiDepth ? { type: 'multi', actions: [value, { type: 'text', text: 'x' }] } : value, 'a', errors);
    return { action, errors };
  };

  it('validate: "other" or a serverId (lowercased), optional short name; not inside a multi', () => {
    assert.deepEqual(check({ type: 'sendClipboard', to: 'other' }).action, { type: 'sendClipboard', to: 'other' });
    assert.deepEqual(check({ type: 'sendFiles', to: PEER.toUpperCase(), toName: 'PC' }).action, { type: 'sendFiles', to: PEER, toName: 'PC' });
    for (const bad of [{ type: 'sendFiles' }, { type: 'sendFiles', to: 'x' }, { type: 'sendClipboard', to: 'other', toName: '' }, { type: 'sendClipboard', to: 'other', toName: 'a\u0000' }]) {
      assert.ok(check(bad).errors.length > 0, JSON.stringify(bad));
    }
    assert.match(check({ type: 'sendClipboard', to: 'other' }, true).errors[0]!.message, /can't be a step of a multi/);
    assert.ok(validateProfileConfig({ name: 'T', columns: 1, rows: 1, pages: [{ id: 'p', name: 'P', keys: [{ id: 'k', slot: 0, label: 'K', action: { mac: { type: 'sendFiles', to: 'other' } } }] }] }).ok);
  });

  it('never becomes a process; the server routes it (platform variants too)', () => {
    assert.equal(buildCommands({ type: 'sendClipboard', to: 'other' }, 'mac').ok, false);
    assert.deepEqual(relayActionFor({ type: 'sendFiles', to: 'other', toName: 'X' }, 'mac'), { type: 'sendFiles', to: 'other', toName: 'X' });
    assert.deepEqual(relayActionFor({ windows: { type: 'sendClipboard', to: PEER } }, 'windows'), { type: 'sendClipboard', to: PEER });
    assert.equal(relayActionFor({ windows: { type: 'sendClipboard', to: PEER } }, 'mac'), undefined);
    assert.equal(relayActionFor({ type: 'text', text: 'x' }, 'mac'), undefined);
  });

  it('catalogue: "Other computer" by default, or a peer from the current list (id and name stored)', () => {
    const ctx = { platform: 'mac' as const, findPickedPath: () => undefined, peers: () => [{ id: PEER, name: 'Gaming PC' }] };
    const other = buildCatalogKey('send-clipboard', {}, ctx);
    assert.ok(other.ok);
    if (other.ok) assert.deepEqual(other.key.action, { type: 'sendClipboard', to: 'other' });
    const peer = buildCatalogKey('send-files', { peer: PEER }, ctx);
    assert.ok(peer.ok);
    if (peer.ok) {
      assert.deepEqual(peer.key.action, { type: 'sendFiles', to: PEER, toName: 'Gaming PC' });
      assert.equal(peer.key.label, 'Send → Gaming PC');
      assert.equal(peer.key.icon, 'share');
    }
    const gone = buildCatalogKey('send-files', { peer: 'c0000000-0000-4000-8000-00000000000c' }, ctx);
    assert.equal(gone.ok, false);
    assert.equal(buildCatalogKey('send-files', { peer: 'nonsense' }, ctx).ok, false);
    assert.deepEqual(parseActionParams({ peer: PEER }), { peer: PEER });
    assert.equal(parseActionParams({ peer: 'x'.repeat(37) }), undefined);
  });
});
