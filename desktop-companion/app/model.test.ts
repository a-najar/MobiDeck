import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { MAX_ICON_REQUEST, addFailure, formatPairingCode, hashList, initialState, isDeviceId, pngDataUrl, portInUseMessage, statusLine, stringList } from './model.ts';
import type { AppState } from './model.ts';

const running = (connected: boolean[]): AppState => ({
  ...initialState(7710),
  status: 'running',
  devices: connected.map((c, i) => ({ deviceId: `d${i}`, deviceName: `P${i}`, connected: c, lastSeenAt: '' })),
});

describe('app model', () => {
  it('statusLine counts connected phones', () => {
    assert.equal(statusLine(running([])), 'Running · no phones connected');
    assert.equal(statusLine(running([true, false])), 'Running · 1 phone connected');
    assert.equal(statusLine(running([true, true, true])), 'Running · 3 phones connected');
  });

  it('statusLine explains why it is not running', () => {
    assert.equal(statusLine(initialState(7710)), 'Starting…');
    assert.equal(statusLine({ ...initialState(7712), status: 'port-in-use' }), 'Not running · port 7712 is in use');
    assert.match(statusLine({ ...initialState(1), status: 'config-error' }), /profile\.json/);
    assert.match(statusLine({ ...initialState(1), status: 'error' }), /error/);
  });

  it('addFailure keeps the newest first and caps the list', () => {
    let list = addFailure([], { keyId: 'a', message: 'm', at: '1' }, 2);
    list = addFailure(list, { keyId: 'b', message: 'm', at: '2' }, 2);
    list = addFailure(list, { keyId: 'c', message: 'm', at: '3' }, 2);
    assert.deepEqual(list.map((f) => f.keyId), ['c', 'b']);
  });

  it('formats the pairing code and the port-in-use message', () => {
    assert.equal(formatPairingCode('123456'), '123 456');
    assert.equal(formatPairingCode(undefined), '––– –––');
    assert.match(portInUseMessage(7710), /Port 7710 is already in use.*command-line/);
  });

  it('isDeviceId only accepts UUIDs', () => {
    assert.equal(isDeviceId('3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f'), true);
    for (const bad of ['', '../etc', 42, null, '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6fX']) assert.equal(isDeviceId(bad), false);
  });
});

describe('IPC input checks for the deck editor', () => {
  it('stringList accepts short lists of non-empty strings (deduped) and nothing else', () => {
    assert.deepEqual(stringList(['/A.app', '/B.app', '/A.app'], 4), ['/A.app', '/B.app']);
    assert.equal(stringList('/A.app', 4), undefined);
    assert.equal(stringList(['/A.app', 3], 4), undefined);
    assert.equal(stringList([''], 4), undefined);
    assert.equal(stringList(['x'.repeat(1025)], 4), undefined);
    assert.equal(stringList(Array.from({ length: MAX_ICON_REQUEST + 1 }, (_, i) => `/${i}`), MAX_ICON_REQUEST), undefined);
  });

  it('hashList only accepts sha256 hex', () => {
    assert.deepEqual(hashList(['a'.repeat(64)]), ['a'.repeat(64)]);
    assert.equal(hashList(['A'.repeat(64)]), undefined);
    assert.equal(hashList(['../etc/passwd']), undefined);
  });

  it('pngDataUrl', () => {
    assert.equal(pngDataUrl(new Uint8Array([1, 2, 3])), 'data:image/png;base64,AQID');
  });
});
