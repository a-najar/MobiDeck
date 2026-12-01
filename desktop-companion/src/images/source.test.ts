import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { imageSourceFor, resolveUserPath, singleOpenApp, sourceId } from './source.ts';
import type { Action } from '../actions/types.ts';

const mac = { platform: 'mac' as const, profileDir: '/home/me/.mobideck', homeDir: '/home/me' };
const openSpotify: Action = { type: 'openApp', app: 'Spotify' };
const variant: Action = { mac: { type: 'openApp', app: 'Notes' }, windows: { type: 'openApp', app: 'notepad' } };
const hotkey: Action = { type: 'hotkey', keys: ['cmd', 'c'] };

describe('imageSourceFor', () => {
  it('maps app:<name> to an app source', () => {
    assert.deepEqual(imageSourceFor('app:Spotify', hotkey, mac), { kind: 'app', app: 'Spotify' });
    assert.deepEqual(imageSourceFor('app: /Applications/X.app ', hotkey, mac), { kind: 'app', app: '/Applications/X.app' });
  });

  it('maps paths to absolute file sources (~ expanded, relative → profile dir)', () => {
    assert.deepEqual(imageSourceFor('~/icons/obs.png', hotkey, mac), { kind: 'file', path: '/home/me/icons/obs.png' });
    assert.deepEqual(imageSourceFor('icons/obs.png', hotkey, mac), { kind: 'file', path: '/home/me/.mobideck/icons/obs.png' });
    assert.deepEqual(imageSourceFor('../x/../y.png', hotkey, mac), { kind: 'file', path: '/home/me/y.png' });
    assert.deepEqual(imageSourceFor('/abs/a.icns', hotkey, mac), { kind: 'file', path: '/abs/a.icns' });
  });

  it('uses the openApp icon automatically, per platform, unless image is null', () => {
    assert.deepEqual(imageSourceFor(undefined, openSpotify, mac), { kind: 'app', app: 'Spotify' });
    assert.deepEqual(imageSourceFor(undefined, variant, mac), { kind: 'app', app: 'Notes' });
    assert.deepEqual(imageSourceFor(undefined, variant, { ...mac, platform: 'windows' }), { kind: 'app', app: 'notepad' });
    assert.equal(imageSourceFor(null, openSpotify, mac), undefined);
    assert.equal(imageSourceFor(undefined, hotkey, mac), undefined);
  });

  it('an explicit image wins over the automatic icon', () => {
    assert.deepEqual(imageSourceFor('app:Music', openSpotify, mac), { kind: 'app', app: 'Music' });
  });
});

describe('singleOpenApp', () => {
  it('only counts a lone openApp on this platform', () => {
    assert.equal(singleOpenApp({ windows: { type: 'openApp', app: 'calc' } }, 'mac'), undefined);
    assert.equal(singleOpenApp(variant, 'unsupported'), undefined);
    assert.equal(singleOpenApp({ type: 'multi', delayMs: 0, actions: [openSpotify] }, 'mac'), undefined);
  });
});

describe('resolveUserPath / sourceId', () => {
  it('expands a bare ~ and distinguishes kinds in ids', () => {
    assert.equal(resolveUserPath('~', '/base', '/home/me'), '/home/me');
    assert.notEqual(sourceId({ kind: 'file', path: 'Spotify' }), sourceId({ kind: 'app', app: 'Spotify' }));
  });
});
