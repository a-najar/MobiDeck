import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { MAX_IMAGE_BYTES, checkKeyImage, encodeRgbaPng, hasPngSignature, readPngSize, sha256Hex } from './png.ts';

describe('png helpers', () => {
  it('sha256Hex is lowercase hex of the exact bytes', () => {
    assert.equal(sha256Hex(Buffer.from('test')), '9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08');
  });

  it('encodes a PNG whose IHDR reports the right size', () => {
    const png = encodeRgbaPng(7, 3, new Uint8Array(7 * 3 * 4));
    assert.ok(hasPngSignature(png));
    assert.deepEqual(readPngSize(png), { width: 7, height: 3 });
    assert.throws(() => encodeRgbaPng(2, 2, new Uint8Array(3)));
  });

  it('rejects non-PNG data and truncated headers', () => {
    assert.equal(readPngSize(Buffer.from('GIF89a……………………')), undefined);
    assert.equal(readPngSize(encodeRgbaPng(1, 1, new Uint8Array(4)).subarray(0, 20)), undefined);
    assert.equal(checkKeyImage(Buffer.from('nope')), 'not a PNG');
  });

  it('checkKeyImage enforces ≤256×256 and ≤512 KiB', () => {
    assert.equal(checkKeyImage(encodeRgbaPng(256, 256, new Uint8Array(256 * 256 * 4))), undefined);
    assert.match(checkKeyImage(encodeRgbaPng(257, 1, new Uint8Array(257 * 4))) ?? '', /more than 256×256/);
    const big = Buffer.concat([encodeRgbaPng(1, 1, new Uint8Array(4)), Buffer.alloc(MAX_IMAGE_BYTES)]);
    assert.match(checkKeyImage(big) ?? '', /bytes, more than/);
  });
});
