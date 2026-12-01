import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { clampResultMessage, parseClientMessage } from './protocol.ts';

const DEVICE_ID = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';

function json(value: unknown): string {
  return JSON.stringify(value);
}

describe('parseClientMessage', () => {
  it('rejects malformed JSON and non-objects', () => {
    for (const raw of ['{', 'null', '[]', '42', '"hello"']) {
      const r = parseClientMessage(raw);
      assert.equal(r.ok, false, raw);
      if (!r.ok) assert.equal(r.code, 'BAD_MESSAGE');
    }
  });

  it('rejects a missing or non-string type', () => {
    for (const msg of [{}, { type: 3 }]) {
      const r = parseClientMessage(json(msg));
      assert.equal(r.ok, false);
    }
  });

  it('reports unknown types as BAD_MESSAGE with the type', () => {
    const r = parseClientMessage(json({ type: 'runCommand', command: 'rm -rf /' }));
    assert.deepEqual(r.ok ? null : { code: r.code, type: r.type }, { code: 'BAD_MESSAGE', type: 'runCommand' });
  });

  describe('hello', () => {
    const valid = { type: 'hello', v: 1, deviceId: DEVICE_ID, deviceName: 'Pixel 9', token: 'abc_DEF-123' };

    it('accepts a valid hello and ignores unknown fields', () => {
      const r = parseClientMessage(json({ ...valid, future: true }));
      assert.deepEqual(r, { ok: true, message: { ...valid, features: [] } });
    });

    it('returns UNSUPPORTED_VERSION for v != 1, before checking other fields', () => {
      const r = parseClientMessage(json({ type: 'hello', v: 2 }));
      assert.equal(r.ok ? null : r.code, 'UNSUPPORTED_VERSION');
    });

    it('rejects missing v, bad deviceId, long deviceName and bad token', () => {
      const cases = [
        { ...valid, v: undefined },
        { ...valid, v: '1' },
        { ...valid, deviceId: 'not-a-uuid' },
        { ...valid, deviceName: 'x'.repeat(65) },
        { ...valid, deviceName: 5 },
        { ...valid, token: 'has spaces' },
        { ...valid, token: undefined },
      ];
      for (const c of cases) {
        const r = parseClientMessage(json(c));
        assert.equal(r.ok ? null : r.code, 'BAD_MESSAGE', json(c));
      }
    });

    it('accepts a 64-char deviceName and an empty one', () => {
      assert.equal(parseClientMessage(json({ ...valid, deviceName: 'x'.repeat(64) })).ok, true);
      assert.equal(parseClientMessage(json({ ...valid, deviceName: '' })).ok, true);
    });
  });

  describe('pair', () => {
    const valid = { type: 'pair', v: 1, deviceId: DEVICE_ID, deviceName: 'Pixel 9', code: '123456' };

    it('accepts a valid pair', () => {
      assert.deepEqual(parseClientMessage(json(valid)), { ok: true, message: { ...valid, features: [] } });
    });

    it('accepts a wrong-format code (it must count as a failed attempt, not BAD_MESSAGE)', () => {
      assert.equal(parseClientMessage(json({ ...valid, code: '12' })).ok, true);
    });

    it('rejects a non-string code and a wrong version', () => {
      assert.equal(parseClientMessage(json({ ...valid, code: 123456 })).ok, false);
      const r = parseClientMessage(json({ ...valid, v: 0 }));
      assert.equal(r.ok ? null : r.code, 'UNSUPPORTED_VERSION');
    });
  });

  describe('press', () => {
    it('accepts a valid press', () => {
      const msg = { type: 'press', keyId: 'obs-record', requestId: 'r-42' };
      assert.deepEqual(parseClientMessage(json(msg)), { ok: true, message: { ...msg, gesture: 'tap' } });
    });

    it('rejects missing keyId/requestId and reports type press', () => {
      for (const msg of [{ type: 'press', requestId: 'r' }, { type: 'press', keyId: 'k' }, { type: 'press', keyId: '', requestId: 'r' }]) {
        const r = parseClientMessage(json(msg));
        assert.equal(r.ok, false);
        if (!r.ok) assert.equal(r.type, 'press');
      }
    });
  });
});

describe('getImage (v1.1)', () => {
  const hash = '9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08';

  it('accepts a 64-char lowercase hex hash and ignores unknown fields', () => {
    assert.deepEqual(parseClientMessage(json({ type: 'getImage', hash, extra: 1 })), { ok: true, message: { type: 'getImage', hash } });
  });

  it('rejects a missing, uppercase, short or non-string hash as BAD_MESSAGE (type getImage)', () => {
    for (const bad of [undefined, hash.toUpperCase(), hash.slice(1), 42, `${hash}0`]) {
      const r = parseClientMessage(json({ type: 'getImage', hash: bad }));
      assert.deepEqual(r.ok ? null : { code: r.code, type: r.type }, { code: 'BAD_MESSAGE', type: 'getImage' }, String(bad));
    }
  });
});

describe('clampResultMessage', () => {
  it('caps messages at 200 chars', () => {
    assert.equal(clampResultMessage('short'), 'short');
    assert.equal(clampResultMessage('x'.repeat(500)).length, 200);
  });
});
