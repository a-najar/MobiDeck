import { describe, it, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createFileDeviceStore } from './device-store.ts';
import { MAX_FAILED_ATTEMPTS, PairingService, generatePairingCode, generateToken, hashToken, safeEqual, verifyToken } from './pairing.ts';

const DEVICE = '3f1c2a9e-8b7d-4c6e-9f00-1a2b3c4d5e6f';

describe('pairing primitives', () => {
  it('generates 6-digit codes', () => {
    for (let i = 0; i < 200; i++) assert.match(generatePairingCode(), /^\d{6}$/);
  });

  it('generates 32-byte base64url tokens', () => {
    const token = generateToken();
    assert.match(token, /^[A-Za-z0-9_-]{43}$/);
    assert.equal(Buffer.from(token, 'base64url').length, 32);
  });

  it('hashes tokens as sha256 hex and verifies them', () => {
    const token = generateToken();
    const hash = hashToken(token);
    assert.match(hash, /^[0-9a-f]{64}$/);
    assert.ok(verifyToken(token, hash));
    assert.ok(!verifyToken(`${token}x`, hash));
    assert.ok(!safeEqual('123456', '12345'));
  });
});

describe('PairingService', () => {
  let dir: string;
  let codes: string[];
  let service: PairingService;

  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'mobideck-pairing-'));
    codes = [];
    let n = 100000;
    service = new PairingService({
      store: createFileDeviceStore(dir),
      onCodeChange: (c) => codes.push(c),
      generateCode: () => String(n++),
    });
  });

  afterEach(() => rmSync(dir, { recursive: true, force: true }));

  it('announces the first code', () => {
    assert.deepEqual(codes, ['100000']);
  });

  it('pairs with the right code, stores only the hash, and rotates', () => {
    const outcome = service.pair(DEVICE, 'Pixel 9', '100000');
    assert.equal(outcome.result, 'ok');
    if (outcome.result !== 'ok') return;
    assert.equal(service.code, '100001');
    assert.deepEqual(codes, ['100000', '100001']);

    const file = readFileSync(join(dir, 'devices.json'), 'utf8');
    assert.ok(!file.includes(outcome.token), 'raw token must never be written to disk');
    assert.ok(file.includes(hashToken(outcome.token)));
    assert.equal(statSync(join(dir, 'devices.json')).mode & 0o777, 0o600);
    assert.equal(statSync(dir).mode & 0o777, 0o700);

    // The used code no longer works.
    assert.equal(service.pair(DEVICE, 'Pixel 9', '100000').result, 'badCode');
  });

  it('authenticates with the token and rejects a wrong one', () => {
    const outcome = service.pair(DEVICE, 'Pixel 9', '100000');
    assert.ok(outcome.result === 'ok');
    assert.equal(service.authenticate(DEVICE, 'Pixel 9', outcome.token)?.deviceId, DEVICE);
    assert.equal(service.authenticate(DEVICE, 'Pixel 9', generateToken()), undefined);
    assert.equal(service.authenticate('00000000-0000-0000-0000-000000000000', 'x', outcome.token), undefined);
  });

  it('rotates after 5 failures', () => {
    for (let i = 1; i < MAX_FAILED_ATTEMPTS; i++) {
      assert.deepEqual(service.pair(DEVICE, 'P', '999999'), { result: 'badCode', attemptsLeft: MAX_FAILED_ATTEMPTS - i });
    }
    assert.equal(service.code, '100000');
    assert.deepEqual(service.pair(DEVICE, 'P', '999999'), { result: 'tooManyAttempts' });
    assert.equal(service.code, '100001');
    // The counter restarts with the new code.
    assert.equal(service.pair(DEVICE, 'P', '999999').result, 'badCode');
    assert.equal(service.pair(DEVICE, 'P', '100001').result, 'ok');
  });

  it('revokes a device', () => {
    const outcome = service.pair(DEVICE, 'Pixel 9', '100000');
    assert.ok(outcome.result === 'ok');
    assert.ok(service.isStillPaired(DEVICE, hashToken(outcome.token)));
    assert.equal(service.revoke(DEVICE), true);
    assert.equal(service.revoke(DEVICE), false);
    assert.ok(!service.isStillPaired(DEVICE, hashToken(outcome.token)));
    assert.equal(service.authenticate(DEVICE, 'Pixel 9', outcome.token), undefined);
  });

  it('re-pairing replaces the old token', () => {
    const first = service.pair(DEVICE, 'Pixel 9', '100000');
    const second = service.pair(DEVICE, 'Pixel 9', '100001');
    assert.ok(first.result === 'ok' && second.result === 'ok');
    assert.equal(service.authenticate(DEVICE, 'Pixel 9', first.token), undefined);
    assert.ok(service.authenticate(DEVICE, 'Pixel 9', second.token));
    assert.equal(createFileDeviceStore(dir).list().length, 1);
  });
});
