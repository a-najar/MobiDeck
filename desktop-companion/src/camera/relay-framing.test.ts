import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { NO_CAMERA_DEMAND } from '../protocol.ts';
import {
  MAX_RELAY_PAYLOAD_BYTES,
  RelayFrameType,
  RelayFramingError,
  createRelayDecoder,
  encodeControl,
  encodeRelayFrame,
  parseDemand,
  relayHeader,
} from './relay-framing.ts';

describe('relay framing', () => {
  it('encodes [type][u32 big-endian length][payload]', () => {
    const frame = encodeRelayFrame(RelayFrameType.JPEG, Buffer.from([0xff, 0xd8, 0xff]));
    assert.deepEqual([...frame], [0x01, 0, 0, 0, 3, 0xff, 0xd8, 0xff]);
    const control = encodeControl({ hello: 'mobideck', v: 1 });
    assert.equal(control[0], 0x02);
    assert.equal(control.readUInt32BE(1), control.length - 5);
    assert.deepEqual(JSON.parse(control.subarray(5).toString()), { hello: 'mobideck', v: 1 });
  });

  it('decodes frames split across chunks and several frames in one chunk', () => {
    const a = encodeRelayFrame(RelayFrameType.DEMAND, Buffer.from('{"want":true}'));
    const b = encodeRelayFrame(0x7f, Buffer.alloc(0));
    const bytes = Buffer.concat([a, b]);
    const decoder = createRelayDecoder();
    const out = [];
    for (let i = 0; i < bytes.length; i += 3) out.push(...decoder.push(bytes.subarray(i, i + 3)));
    assert.deepEqual(
      out.map((f) => [f.type, f.payload.toString()]),
      [
        [0x10, '{"want":true}'],
        [0x7f, ''],
      ],
    );
    assert.deepEqual(createRelayDecoder().push(bytes).length, 2);
  });

  it('rejects a header announcing more than 2 MiB, before the payload arrives', () => {
    const header = Buffer.alloc(5);
    header.writeUInt8(0x10, 0);
    header.writeUInt32BE(MAX_RELAY_PAYLOAD_BYTES + 1, 1);
    assert.throws(() => createRelayDecoder().push(header), RelayFramingError);
    assert.throws(() => relayHeader(0x01, MAX_RELAY_PAYLOAD_BYTES + 1), RelayFramingError);
    assert.doesNotThrow(() => relayHeader(0x01, MAX_RELAY_PAYLOAD_BYTES));
  });

  it('parses demand, clamping sizes and falling back to the defaults', () => {
    const json = (v: unknown): Buffer => Buffer.from(JSON.stringify(v));
    assert.deepEqual(parseDemand(json({ want: true, width: 1920, height: 1080, fps: 24 }), NO_CAMERA_DEMAND), { want: true, width: 1920, height: 1080, fps: 24 });
    assert.deepEqual(parseDemand(json({ want: true }), NO_CAMERA_DEMAND), { want: true, width: 1280, height: 720, fps: 30 });
    assert.deepEqual(parseDemand(json({ want: false, width: 99999, height: 1, fps: 120 }), NO_CAMERA_DEMAND), { want: false, width: 7680, height: 16, fps: 30 });
    assert.deepEqual(parseDemand(json({ want: true, width: 'big', fps: 29.6 }), NO_CAMERA_DEMAND), { want: true, width: 1280, height: 720, fps: 30 });
    assert.equal(parseDemand(json({ width: 1280 }), NO_CAMERA_DEMAND), undefined);
    assert.equal(parseDemand(json([true]), NO_CAMERA_DEMAND), undefined);
    assert.equal(parseDemand(Buffer.from('not json'), NO_CAMERA_DEMAND), undefined);
  });
});
