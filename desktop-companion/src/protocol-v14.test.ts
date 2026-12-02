import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { AUTHENTICATED_TYPES, FEATURE_FOR_MESSAGE, MAX_KEY_STATE_TEXT, normaliseKeyState, parseClientMessage, parseFeatureList } from './protocol.ts';

const DEVICE_ID = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';
const json = (value: unknown): string => JSON.stringify(value);

function expectBad(message: unknown, type: string): void {
  const r = parseClientMessage(json(message));
  assert.deepEqual(r.ok ? null : { code: r.code, type: r.type }, { code: 'BAD_MESSAGE', type }, json(message));
}

describe('v1.4 features on hello/pair', () => {
  const hello = { type: 'hello', v: 1, deviceId: DEVICE_ID, deviceName: 'Pixel', token: 'tok' };

  it('keeps well-formed names, de-duplicates, drops garbled entries', () => {
    const r = parseClientMessage(json({ ...hello, features: ['keyState', 'keyState', 'folders', 'bad name', 3, 'x'.repeat(33)] }));
    assert.deepEqual(r.ok && r.message.type === 'hello' ? r.message.features : null, ['keyState', 'folders']);
  });

  it('rejects a non-array or an oversized list', () => {
    expectBad({ ...hello, features: 'keyState' }, 'hello');
    expectBad({ ...hello, features: Array.from({ length: 33 }, (_, i) => `f${'a'.repeat(i % 5)}`) }, 'hello');
    expectBad({ type: 'pair', v: 1, deviceId: DEVICE_ID, deviceName: 'P', code: '123456', features: {} }, 'pair');
  });

  it('parseFeatureList: absent is the empty set', () => {
    assert.deepEqual(parseFeatureList(undefined), []);
    assert.equal(parseFeatureList(null), undefined);
  });
});

describe('v1.4 press gesture', () => {
  it('accepts tap, hold and double; absent is tap', () => {
    for (const gesture of ['tap', 'hold', 'double']) {
      const r = parseClientMessage(json({ type: 'press', keyId: 'k', requestId: 'r', gesture }));
      assert.equal(r.ok && r.message.type === 'press' ? r.message.gesture : null, gesture);
    }
  });

  it('rejects an unknown gesture as BAD_MESSAGE', () => {
    expectBad({ type: 'press', keyId: 'k', requestId: 'r', gesture: 'triple' }, 'press');
    expectBad({ type: 'press', keyId: 'k', requestId: 'r', gesture: 1 }, 'press');
  });
});

describe('selectProfile', () => {
  it('accepts a profile id', () => {
    assert.deepEqual(parseClientMessage(json({ type: 'selectProfile', id: 'code-2' })), { ok: true, message: { type: 'selectProfile', id: 'code-2' } });
  });
  it('rejects malformed ids', () => {
    for (const id of [undefined, '', 'has space', 'x'.repeat(65), 7]) expectBad({ type: 'selectProfile', id }, 'selectProfile');
  });
});

describe('pointer / scroll', () => {
  it('accepts finite deltas and clamps them to ±1000', () => {
    assert.deepEqual(parseClientMessage(json({ type: 'pointer', dx: 1.5, dy: -3 })), { ok: true, message: { type: 'pointer', dx: 1.5, dy: -3 } });
    assert.deepEqual(parseClientMessage(json({ type: 'scroll', dx: 5000, dy: -5000 })), { ok: true, message: { type: 'scroll', dx: 1000, dy: -1000 } });
  });
  it('rejects missing or non-numeric deltas', () => {
    expectBad({ type: 'pointer', dx: 1 }, 'pointer');
    expectBad({ type: 'scroll', dx: '1', dy: 2 }, 'scroll');
    // JSON can't carry NaN/Infinity; they arrive as null.
    expectBad({ type: 'pointer', dx: Number.NaN, dy: 0 }, 'pointer');
  });
});

describe('click', () => {
  it('defaults state to click', () => {
    assert.deepEqual(parseClientMessage(json({ type: 'click', button: 'right' })), { ok: true, message: { type: 'click', button: 'right', state: 'click' } });
    assert.deepEqual(parseClientMessage(json({ type: 'click', button: 'left', state: 'down' })), { ok: true, message: { type: 'click', button: 'left', state: 'down' } });
  });
  it('rejects unknown buttons and states', () => {
    expectBad({ type: 'click', button: 'back' }, 'click');
    expectBad({ type: 'click', button: 'left', state: 'hold' }, 'click');
  });
});

describe('typeText', () => {
  it('accepts text with newlines and tabs', () => {
    assert.deepEqual(parseClientMessage(json({ type: 'typeText', text: 'hi\tthere\n' })), { ok: true, message: { type: 'typeText', text: 'hi\tthere\n' } });
    assert.equal(parseClientMessage(json({ type: 'typeText', text: 'x'.repeat(256) })).ok, true);
  });
  it('rejects empty, too long and control characters', () => {
    for (const text of ['', 'x'.repeat(257), 'a\u0000b', 'esc\u001b[31m', '\r', '\u007f', 5]) expectBad({ type: 'typeText', text }, 'typeText');
  });
});

describe('typeKey', () => {
  it('accepts a key name with unique modifiers', () => {
    assert.deepEqual(parseClientMessage(json({ type: 'typeKey', key: 'enter' })), { ok: true, message: { type: 'typeKey', key: 'enter', modifiers: [] } });
    assert.deepEqual(parseClientMessage(json({ type: 'typeKey', key: 'a', modifiers: ['cmd', 'shift'] })), { ok: true, message: { type: 'typeKey', key: 'a', modifiers: ['cmd', 'shift'] } });
  });
  it('rejects unknown keys, modifiers as keys, duplicate or unknown modifiers', () => {
    expectBad({ type: 'typeKey', key: 'hyper' }, 'typeKey');
    expectBad({ type: 'typeKey', key: 'cmd' }, 'typeKey');
    expectBad({ type: 'typeKey', key: 'A' }, 'typeKey');
    expectBad({ type: 'typeKey', key: 'a', modifiers: ['cmd', 'cmd'] }, 'typeKey');
    expectBad({ type: 'typeKey', key: 'a', modifiers: ['meta'] }, 'typeKey');
    expectBad({ type: 'typeKey', key: 'a', modifiers: 'cmd' }, 'typeKey');
  });
});

describe('message tables', () => {
  it('every v1.4 client message needs auth and the right feature', () => {
    for (const type of ['selectProfile', 'pointer', 'scroll', 'click', 'typeText', 'typeKey']) assert.ok(AUTHENTICATED_TYPES.has(type), type);
    assert.ok(!AUTHENTICATED_TYPES.has('hello'));
    assert.deepEqual(FEATURE_FOR_MESSAGE, { selectProfile: 'profiles', pointer: 'pointer', scroll: 'pointer', click: 'pointer', typeText: 'keyboard', typeKey: 'keyboard', cameraStatus: 'camera',
      // v1.6
      peers: 'relay', clipRequest: 'relay', xferOffer: 'relay', xferAccept: 'relay', xferProgress: 'relay', xferEnd: 'relay', xferDone: 'relay', xferCancel: 'relay' });
  });
});

describe('normaliseKeyState', () => {
  it('truncates texts, clamps value and badge, drops malformed fields', () => {
    const out = normaliseKeyState({
      id: 'k',
      on: true,
      label: 'x'.repeat(40),
      caption: 'ok',
      icon: 'Not An Icon',
      image: 'nothex',
      value: 3,
      badge: 1_000_000.4,
    });
    assert.equal(out.label?.length, MAX_KEY_STATE_TEXT);
    assert.deepEqual({ ...out, label: undefined }, { id: 'k', on: true, label: undefined, caption: 'ok', value: 1, badge: 99_999 });
  });
  it('keeps an id-only entry as a clear', () => {
    assert.deepEqual(normaliseKeyState({ id: 'k' }), { id: 'k' });
  });
});
