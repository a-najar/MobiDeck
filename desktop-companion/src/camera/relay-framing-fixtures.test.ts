// Golden vectors of the Camera Extension link (protocol/fixtures/camera-relay/), shared with the
// Kotlin companion's CameraRelayFramingTest: both implementations must produce and read these bytes.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { NO_CAMERA_DEMAND } from '../protocol.ts';
import { RelayFrameType, RelayFramingError, createRelayDecoder, encodeControl, encodeRelayFrame, parseDemand } from './relay-framing.ts';

const DIR = fileURLToPath(new URL('../../../protocol/fixtures/camera-relay/', import.meta.url));

interface Vector {
  frame: string;
  decoded?: Array<{ type: number; payload: string }>;
  control?: Record<string, unknown>;
  demand?: Record<string, unknown> | null;
  error?: string;
  incomplete?: boolean;
}

const vectors: Array<[string, Vector]> = readdirSync(DIR)
  .filter((f) => f.endsWith('.json'))
  .sort()
  .map((f) => [f, JSON.parse(readFileSync(join(DIR, f), 'utf8')) as Vector]);

/** Decodes in chunks of `step` bytes (0 = all at once). */
function decode(bytes: Buffer, step: number): Array<{ type: number; payload: Buffer }> {
  const decoder = createRelayDecoder();
  if (step === 0) return decoder.push(bytes);
  const out = [];
  for (let i = 0; i < bytes.length; i += step) out.push(...decoder.push(bytes.subarray(i, i + step)));
  return out;
}

describe('camera relay golden vectors', () => {
  it('has every kind of vector', () => {
    const kinds = new Set(vectors.map(([, v]) => (v.decoded ? 'decoded' : v.control ? 'control' : v.demand !== undefined ? 'demand' : v.error ? 'error' : 'incomplete')));
    assert.deepEqual([...kinds].sort(), ['control', 'decoded', 'demand', 'error', 'incomplete']);
  });

  for (const [name, vector] of vectors) {
    it(name, () => {
      const bytes = Buffer.from(vector.frame, 'hex');
      if (vector.error) {
        assert.throws(() => createRelayDecoder().push(bytes), RelayFramingError);
        return;
      }
      if (vector.incomplete) {
        assert.deepEqual(createRelayDecoder().push(bytes), []);
        return;
      }
      for (const step of [0, 1, 3]) {
        const frames = decode(bytes, step).map((f) => ({ type: f.type, payload: f.payload.toString('hex') }));
        if (vector.decoded) assert.deepEqual(frames, vector.decoded, `step ${step}`);
        else assert.equal(frames.length, 1, `step ${step}`);
      }
      const [first] = decode(bytes, 0);
      if (vector.decoded) {
        const encoded = Buffer.concat(vector.decoded.map((f) => encodeRelayFrame(f.type, Buffer.from(f.payload, 'hex'))));
        assert.equal(encoded.toString('hex'), vector.frame);
      }
      if (vector.control) {
        assert.equal(encodeControl(vector.control).toString('hex'), vector.frame);
        assert.equal(first?.type, RelayFrameType.CONTROL);
        assert.deepEqual(JSON.parse(first!.payload.toString('utf8')), vector.control);
      }
      if (vector.demand !== undefined) {
        assert.equal(first?.type, RelayFrameType.DEMAND);
        assert.deepEqual(parseDemand(first!.payload, NO_CAMERA_DEMAND) ?? null, vector.demand);
      }
    });
  }
});
