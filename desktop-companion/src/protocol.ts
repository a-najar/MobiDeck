// Wire types and client-message validation for MobiDeck protocol v1.
// Normative source: ../protocol/PROTOCOL.md. Pure module: no I/O.

export const PROTOCOL_VERSION = 1;
export const DEFAULT_PORT = 7710;
export const MAX_FRAME_BYTES = 64 * 1024;
export const HANDSHAKE_TIMEOUT_MS = 10_000;
export const MAX_PRESSES_PER_SECOND = 20;
/** v1.1: servers may rate-limit getImage above this (connection stays open). */
export const MAX_IMAGE_REQUESTS_PER_SECOND = 64;
/** v1.2: `slide` messages have their own limit (connection stays open). */
export const MAX_SLIDES_PER_SECOND = 30;
export const MAX_DEVICE_NAME_LENGTH = 64;
export const MAX_RESULT_MESSAGE_LENGTH = 200;
// Not fixed by the spec; generous caps so a hostile client cannot make us store or echo huge strings.
export const MAX_REQUEST_ID_LENGTH = 128;

export const ErrorCodes = {
  UNSUPPORTED_VERSION: 'UNSUPPORTED_VERSION',
  PAIRING_REQUIRED: 'PAIRING_REQUIRED',
  BAD_CODE: 'BAD_CODE',
  TOO_MANY_ATTEMPTS: 'TOO_MANY_ATTEMPTS',
  NOT_AUTHENTICATED: 'NOT_AUTHENTICATED',
  BAD_MESSAGE: 'BAD_MESSAGE',
  UNKNOWN_KEY: 'UNKNOWN_KEY',
  RATE_LIMITED: 'RATE_LIMITED',
  UNKNOWN_IMAGE: 'UNKNOWN_IMAGE',
} as const;
export type ErrorCode = (typeof ErrorCodes)[keyof typeof ErrorCodes];

export const CloseCodes = {
  FRAME_TOO_LARGE: 1009,
  NOT_AUTHENTICATED: 4001,
  UNSUPPORTED_VERSION: 4002,
  PAIRING_REQUIRED: 4003,
  BAD_CODE: 4004,
  TOO_MANY_ATTEMPTS: 4005,
} as const;

// ---- Profile (what the phone renders; never contains actions) ----

export interface WireKey {
  id: string;
  slot: number;
  label: string;
  glyph?: string;
  background?: string;
  foreground?: string;
  /** v1.1: SHA-256 (64 lowercase hex) of the PNG served by `getImage`. */
  image?: string;
  /** v1.3: named icon the client draws (see icons.ts). */
  icon?: string;
}

export interface WirePage {
  id: string;
  name: string;
  keys: WireKey[];
}

export interface WireProfile {
  name: string;
  columns: number;
  rows: number;
  pages: WirePage[];
}

// ---- Client -> server ----

export interface HelloMessage {
  type: 'hello';
  v: 1;
  deviceId: string;
  deviceName: string;
  token: string;
}

export interface PairMessage {
  type: 'pair';
  v: 1;
  deviceId: string;
  deviceName: string;
  code: string;
}

export interface PressMessage {
  type: 'press';
  keyId: string;
  requestId: string;
}

/** v1.1, after authentication only. */
export interface GetImageMessage {
  type: 'getImage';
  hash: string;
}

/** v1.2, after authentication only. `value` is clamped to [0,1] by the server. */
export interface SlideMessage {
  type: 'slide';
  id: string;
  value: number;
}

export type ClientMessage = HelloMessage | PairMessage | PressMessage | GetImageMessage | SlideMessage;

// ---- Server -> client ----

export interface WelcomeMessage {
  type: 'welcome';
  v: 1;
  serverId: string;
  serverName: string;
  token?: string;
}

export interface LayoutMessage {
  type: 'layout';
  profile: WireProfile;
}

export interface PressResultMessage {
  type: 'pressResult';
  requestId: string;
  keyId: string;
  ok: boolean;
  message?: string;
}

export interface ErrorMessage {
  type: 'error';
  code: ErrorCode;
  message: string;
}

/** v1.1: answer to getImage. `data` is base64 of the PNG whose SHA-256 is `hash`. */
export interface ImageMessage {
  type: 'image';
  hash: string;
  mime: 'image/png';
  data: string;
}

// ---- v1.2 Touch strip ----

export interface WireStripButton {
  kind: 'button';
  id: string;
  label: string;
  icon?: string;
  glyph?: string;
  image?: string;
  background?: string;
}

export interface WireStripSlider {
  kind: 'slider';
  id: string;
  label: string;
  icon?: string;
  glyph?: string;
  image?: string;
  value: number;
  step: number;
}

export interface WireScrubberEntry {
  id: string;
  label: string;
  icon?: string;
  glyph?: string;
}

export interface WireStripScrubber {
  kind: 'scrubber';
  id: string;
  label: string;
  icon?: string;
  glyph?: string;
  items: WireScrubberEntry[];
}

export type WireStripItem = WireStripButton | WireStripSlider | WireStripScrubber;

export interface StripMessage {
  type: 'strip';
  app: { name: string; image?: string } | null;
  escape: WireStripButton | null;
  items: WireStripItem[];
  controls: WireStripItem[];
  functionKeys: boolean;
}

export interface SliderValueMessage {
  type: 'sliderValue';
  id: string;
  value: number;
}

export type ServerMessage = WelcomeMessage | LayoutMessage | PressResultMessage | ErrorMessage | ImageMessage | StripMessage | SliderValueMessage;

// ---- Parsing ----

export type ParseResult =
  | { ok: true; message: ClientMessage }
  // `type` is reported when it could be read, so the server can tell "press before auth" apart from garbage.
  | { ok: false; code: 'BAD_MESSAGE' | 'UNSUPPORTED_VERSION'; reason: string; type?: string };

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const BASE64URL_RE = /^[A-Za-z0-9_-]{1,256}$/;

function bad(reason: string, type?: string): ParseResult {
  return type === undefined
    ? { ok: false, code: 'BAD_MESSAGE', reason }
    : { ok: false, code: 'BAD_MESSAGE', reason, type };
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** Validates one text frame. Unknown fields are ignored (forward compatibility). */
export function parseClientMessage(raw: string): ParseResult {
  let data: unknown;
  try {
    data = JSON.parse(raw);
  } catch {
    return bad('Malformed JSON');
  }
  if (!isRecord(data)) return bad('Message must be a JSON object');
  const type = data['type'];
  if (typeof type !== 'string') return bad('Missing string field "type"');

  switch (type) {
    case 'hello':
    case 'pair':
      return parseHandshake(type, data);
    case 'press':
      return parsePress(data);
    case 'getImage':
      return parseGetImage(data);
    case 'slide':
      return parseSlide(data);
    default:
      return bad(`Unknown message type "${type.slice(0, 32)}"`, type);
  }
}

function parseHandshake(type: 'hello' | 'pair', data: Record<string, unknown>): ParseResult {
  // Version is checked before anything else so a future client with different fields
  // gets UNSUPPORTED_VERSION rather than a confusing BAD_MESSAGE.
  const v = data['v'];
  if (typeof v !== 'number') return bad('Missing numeric field "v"', type);
  if (v !== PROTOCOL_VERSION) {
    return { ok: false, code: 'UNSUPPORTED_VERSION', reason: `Protocol version ${v} is not supported (server speaks 1)`, type };
  }

  const deviceId = data['deviceId'];
  if (typeof deviceId !== 'string' || !UUID_RE.test(deviceId)) return bad('"deviceId" must be a UUID', type);
  const deviceName = data['deviceName'];
  if (typeof deviceName !== 'string' || deviceName.length > MAX_DEVICE_NAME_LENGTH) {
    return bad(`"deviceName" must be a string of at most ${MAX_DEVICE_NAME_LENGTH} chars`, type);
  }

  if (type === 'hello') {
    const token = data['token'];
    if (typeof token !== 'string' || !BASE64URL_RE.test(token)) return bad('"token" must be a base64url string', type);
    return { ok: true, message: { type, v: 1, deviceId, deviceName, token } };
  }

  // Any string is accepted here: a wrong-format code is still a wrong code and must count
  // as a failed attempt, not slip past the attempt counter as a BAD_MESSAGE.
  const code = data['code'];
  if (typeof code !== 'string' || code.length > 32) return bad('"code" must be a string', type);
  return { ok: true, message: { type, v: 1, deviceId, deviceName, code } };
}

function parsePress(data: Record<string, unknown>): ParseResult {
  const keyId = data['keyId'];
  if (typeof keyId !== 'string' || keyId.length === 0 || keyId.length > 256) return bad('"keyId" must be a non-empty string', 'press');
  const requestId = data['requestId'];
  if (typeof requestId !== 'string' || requestId.length === 0 || requestId.length > MAX_REQUEST_ID_LENGTH) {
    return bad(`"requestId" must be a string of 1..${MAX_REQUEST_ID_LENGTH} chars`, 'press');
  }
  return { ok: true, message: { type: 'press', keyId, requestId } };
}

// A hash is 64 lowercase hex chars. Anything else can't name an image we serve; it's reported
// as BAD_MESSAGE (a malformed field) rather than UNKNOWN_IMAGE.
const IMAGE_HASH_RE = /^[0-9a-f]{64}$/;

function parseGetImage(data: Record<string, unknown>): ParseResult {
  const hash = data['hash'];
  if (typeof hash !== 'string' || !IMAGE_HASH_RE.test(hash)) return bad('"hash" must be 64 lowercase hex chars', 'getImage');
  return { ok: true, message: { type: 'getImage', hash } };
}

function parseSlide(data: Record<string, unknown>): ParseResult {
  const id = data['id'];
  if (typeof id !== 'string' || id.length === 0 || id.length > 256) return bad('"id" must be a non-empty string', 'slide');
  const value = data['value'];
  if (typeof value !== 'number' || !Number.isFinite(value)) return bad('"value" must be a finite number', 'slide');
  return { ok: true, message: { type: 'slide', id, value: Math.min(1, Math.max(0, value)) } };
}

/** pressResult.message is capped at 200 chars by the spec. */
export function clampResultMessage(message: string): string {
  return message.length <= MAX_RESULT_MESSAGE_LENGTH ? message : `${message.slice(0, MAX_RESULT_MESSAGE_LENGTH - 1)}…`;
}
