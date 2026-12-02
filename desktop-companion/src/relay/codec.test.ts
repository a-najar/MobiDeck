import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { bytesToUuid, decodeChunk, encodeChunk, isRelayFrame, uuidToBytes } from './codec.ts';
import { MAX_CHUNK_BYTES } from './wire.ts';

const ID = '0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b';

describe('MDX1 codec', () => {
  it('round-trips id, index, offset and payload', () => {
    for (const [index, offset, size] of [[0, 0, 1], [7, 123_456_789, 1000], [999, 2 ** 31 + 5, MAX_CHUNK_BYTES], [0xffffffff, Number.MAX_SAFE_INTEGER - 10, 3]] as const) {
      const payload = Buffer.alloc(size, index % 256);
      const frame = encodeChunk(ID, index, offset, payload);
      assert.equal(frame.length, 32 + size);
      assert.equal(frame.subarray(0, 4).toString('ascii'), 'MDX1');
      assert.equal(frame.readUInt32BE(20), index);
      const decoded = decodeChunk(frame);
      if (!decoded.ok) assert.fail(decoded.reason);
      assert.equal(decoded.chunk.id, ID);
      assert.equal(decoded.chunk.index, index);
      assert.equal(decoded.chunk.offset, offset);
      assert.ok(decoded.chunk.payload.equals(payload));
    }
  });

  it('lays out the header exactly as the spec says', () => {
    const frame = encodeChunk(ID, 2, 0x0102030405, Buffer.from([0xaa]));
    assert.equal(frame.toString('hex'), '4d445831' + '0f8e4a2c1b3d4e5f8a9b0c1d2e3f4a5b' + '00000002' + '0000000102030405' + 'aa');
  });

  it('uuid bytes round-trip', () => {
    assert.equal(bytesToUuid(uuidToBytes(ID)), ID);
    assert.throws(() => uuidToBytes(ID.toUpperCase()));
  });

  it('rejects frames that are not MDX1, too short, empty, oversized or with a huge offset', () => {
    assert.equal(isRelayFrame(Buffer.from([0xff, 0xd8, 0, 0])), false);
    assert.equal(decodeChunk(Buffer.from([0xff, 0xd8, 1, 2])).ok, false);
    assert.equal(decodeChunk(Buffer.from('MDX1short')).ok, false);
    const header = encodeChunk(ID, 0, 0, Buffer.from([1])).subarray(0, 32);
    const empty = decodeChunk(Buffer.from(header));
    assert.equal(empty.ok, false);
    if (!empty.ok) assert.equal(empty.id, ID, 'the id is reported so the transfer can be cancelled');
    const big = Buffer.concat([header, Buffer.alloc(MAX_CHUNK_BYTES + 1)]);
    assert.equal(decodeChunk(big).ok, false);
    const huge = Buffer.from(encodeChunk(ID, 0, 0, Buffer.from([1])));
    huge.writeBigUInt64BE(2n ** 60n, 24);
    assert.equal(decodeChunk(huge).ok, false);
    assert.throws(() => encodeChunk(ID, 0, 0, Buffer.alloc(0)));
    assert.throws(() => encodeChunk(ID, 0, 0, Buffer.alloc(MAX_CHUNK_BYTES + 1)));
    assert.throws(() => encodeChunk(ID, -1, 0, Buffer.alloc(1)));
  });
});
