// v1.6 MDX1 binary chunk frames. PURE.
//
//   bytes 0..3    ASCII "MDX1"
//   bytes 4..19   transfer id, 16 raw UUID bytes
//   bytes 20..23  file index, u32 big-endian
//   bytes 24..31  offset in that file, u64 big-endian
//   bytes 32..    payload, 1..262144 bytes

import { CHUNK_HEADER_BYTES, MAX_CHUNK_BYTES, TRANSFER_ID_RE } from './wire.ts';

export const MDX1_MAGIC = Buffer.from('MDX1', 'ascii');

export interface Chunk {
  id: string;
  index: number;
  offset: number;
  payload: Buffer;
}

export type DecodeResult = { ok: true; chunk: Chunk } | { ok: false; reason: string; id?: string };

/** True when the frame starts with the MDX1 magic (it may still be malformed). */
export function isRelayFrame(frame: Uint8Array): boolean {
  return frame.length >= 4 && frame[0] === 0x4d && frame[1] === 0x44 && frame[2] === 0x58 && frame[3] === 0x31;
}

export function uuidToBytes(id: string): Buffer {
  if (!TRANSFER_ID_RE.test(id)) throw new Error('not a lowercase UUID');
  return Buffer.from(id.replace(/-/g, ''), 'hex');
}

export function bytesToUuid(bytes: Uint8Array): string {
  const hex = Buffer.from(bytes).toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20, 32)}`;
}

export function encodeChunk(id: string, index: number, offset: number, payload: Uint8Array): Buffer {
  if (payload.length < 1 || payload.length > MAX_CHUNK_BYTES) throw new RangeError(`chunk payload must be 1..${MAX_CHUNK_BYTES} bytes`);
  if (!Number.isInteger(index) || index < 0 || index > 0xffffffff) throw new RangeError('file index out of range');
  if (!Number.isSafeInteger(offset) || offset < 0) throw new RangeError('offset out of range');
  const frame = Buffer.allocUnsafe(CHUNK_HEADER_BYTES + payload.length);
  MDX1_MAGIC.copy(frame, 0);
  uuidToBytes(id).copy(frame, 4);
  frame.writeUInt32BE(index, 20);
  frame.writeBigUInt64BE(BigInt(offset), 24);
  frame.set(payload, CHUNK_HEADER_BYTES);
  return frame;
}

/** Decodes one frame. The payload is a view into `frame` (no copy). */
export function decodeChunk(frame: Buffer): DecodeResult {
  if (!isRelayFrame(frame)) return { ok: false, reason: 'not an MDX1 frame' };
  if (frame.length < CHUNK_HEADER_BYTES) return { ok: false, reason: 'MDX1 frame shorter than its header' };
  const id = bytesToUuid(frame.subarray(4, 20));
  const payloadLength = frame.length - CHUNK_HEADER_BYTES;
  if (payloadLength < 1) return { ok: false, reason: 'MDX1 frame without payload', id };
  if (payloadLength > MAX_CHUNK_BYTES) return { ok: false, reason: `MDX1 payload over ${MAX_CHUNK_BYTES} bytes`, id };
  const index = frame.readUInt32BE(20);
  const big = frame.readBigUInt64BE(24);
  if (big > BigInt(Number.MAX_SAFE_INTEGER)) return { ok: false, reason: 'MDX1 offset out of range', id };
  return { ok: true, chunk: { id, index, offset: Number(big), payload: frame.subarray(CHUNK_HEADER_BYTES) } };
}
