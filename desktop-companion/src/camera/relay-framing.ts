// v1.5 camera: framing of the loopback link between the companion and the macOS Camera Extension
// (PROTOCOL.md "Companion ↔ camera extension"). Pure: no sockets, so it is unit-tested directly.
//
//   [1 byte type][4-byte big-endian payload length][payload]
//
// Payloads larger than MAX_RELAY_PAYLOAD_BYTES are a protocol violation: the reader of such a
// header must close the connection rather than buffer it.

import { MAX_CAMERA_FPS } from '../protocol.ts';
import type { CameraDemand } from '../protocol.ts';

export const RelayFrameType = {
  /** companion → extension: one JPEG frame, forwarded byte-for-byte from the phone. */
  JPEG: 0x01,
  /** companion → extension: UTF-8 JSON control (`{"hello":"mobideck","v":1}`, `{"source":…}`). */
  CONTROL: 0x02,
  /** extension → companion: UTF-8 JSON `{"want","width","height","fps"}`. */
  DEMAND: 0x10,
} as const;

export const RELAY_HEADER_BYTES = 5;
export const MAX_RELAY_PAYLOAD_BYTES = 2 * 1024 * 1024;
export const RELAY_PROTOCOL_VERSION = 1;

export interface RelayFrame {
  type: number;
  payload: Buffer;
}

export class RelayFramingError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'RelayFramingError';
  }
}

/** Just the 5-byte header, so a large payload can be written without copying it. */
export function relayHeader(type: number, payloadBytes: number): Buffer {
  if (payloadBytes > MAX_RELAY_PAYLOAD_BYTES) throw new RelayFramingError(`Relay payload of ${payloadBytes} bytes exceeds ${MAX_RELAY_PAYLOAD_BYTES}`);
  const header = Buffer.allocUnsafe(RELAY_HEADER_BYTES);
  header.writeUInt8(type, 0);
  header.writeUInt32BE(payloadBytes, 1);
  return header;
}

export function encodeRelayFrame(type: number, payload: Buffer): Buffer {
  return Buffer.concat([relayHeader(type, payload.length), payload]);
}

export function encodeControl(message: Record<string, unknown>): Buffer {
  return encodeRelayFrame(RelayFrameType.CONTROL, Buffer.from(JSON.stringify(message), 'utf8'));
}

/** Incremental reader for a byte stream; `push` throws RelayFramingError on an oversized frame. */
export interface RelayDecoder {
  push(chunk: Buffer): RelayFrame[];
}

export function createRelayDecoder(maxPayloadBytes = MAX_RELAY_PAYLOAD_BYTES): RelayDecoder {
  let buffered: Buffer = Buffer.alloc(0);
  return {
    push(chunk) {
      buffered = buffered.length === 0 ? chunk : Buffer.concat([buffered, chunk]);
      const frames: RelayFrame[] = [];
      while (buffered.length >= RELAY_HEADER_BYTES) {
        const length = buffered.readUInt32BE(1);
        if (length > maxPayloadBytes) throw new RelayFramingError(`Relay payload of ${length} bytes exceeds ${maxPayloadBytes}`);
        if (buffered.length < RELAY_HEADER_BYTES + length) break;
        frames.push({ type: buffered.readUInt8(0), payload: Buffer.from(buffered.subarray(RELAY_HEADER_BYTES, RELAY_HEADER_BYTES + length)) });
        buffered = buffered.subarray(RELAY_HEADER_BYTES + length);
      }
      return frames;
    },
  };
}

// Generous sanity bounds for what a camera consumer may ask for; anything outside is clamped.
const MIN_SIDE = 16;
const MAX_WIDTH = 7680;
const MAX_HEIGHT = 4320;

function boundedInt(value: unknown, min: number, max: number): number | undefined {
  if (typeof value !== 'number' || !Number.isFinite(value)) return undefined;
  return Math.min(max, Math.max(min, Math.round(value)));
}

/**
 * Parses a 0x10 payload. `fps` is capped at MAX_CAMERA_FPS (what phones may send). Missing/invalid sizes fall back to `defaults` (1280×720 @ 30); a payload
 * without a boolean `want` (or not JSON at all) is rejected with undefined.
 */
export function parseDemand(payload: Buffer, defaults: CameraDemand): CameraDemand | undefined {
  let data: unknown;
  try {
    data = JSON.parse(payload.toString('utf8'));
  } catch {
    return undefined;
  }
  if (typeof data !== 'object' || data === null || Array.isArray(data)) return undefined;
  const raw = data as Record<string, unknown>;
  if (typeof raw['want'] !== 'boolean') return undefined;
  return {
    want: raw['want'],
    width: boundedInt(raw['width'], MIN_SIDE, MAX_WIDTH) ?? defaults.width,
    height: boundedInt(raw['height'], MIN_SIDE, MAX_HEIGHT) ?? defaults.height,
    fps: boundedInt(raw['fps'], 1, MAX_CAMERA_FPS) ?? defaults.fps,
  };
}
