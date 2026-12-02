// Wire types and client-message validation for MobiDeck protocol v1 (through v1.6).
// Normative source: ../protocol/PROTOCOL.md. Pure module: no I/O.

import { KEY_NAMES, MODIFIER_NAMES, isModifier } from './actions/keys.ts';
import type { Modifier } from './actions/keys.ts';
import { MAX_RELAY_FRAME_BYTES, isRelayMessageType, parseRelayMessage } from './relay/wire.ts';
import type { RelayInMessage, RelayOutMessage } from './relay/wire.ts';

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

// ---- v1.4 limits (PROTOCOL.md "v1.4") ----
export const MAX_FEATURES = 32;
export const MAX_KEY_STATES_PER_MESSAGE = 128;
export const MAX_KEY_STATE_MESSAGES_PER_SECOND = 10;
export const MAX_KEY_STATE_TEXT = 24;
export const MAX_BADGE = 99_999;
export const MAX_PROFILES = 50;
export const MAX_PROFILE_NAME = 64;
export const MAX_APP_NAME = 64;
/** pointer + scroll together. */
export const MAX_MOTION_PER_SECOND = 120;
/** click + typeText + typeKey together. */
export const MAX_INPUT_PER_SECOND = 30;
export const MAX_POINTER_DELTA = 1000;
export const MAX_TYPE_TEXT = 256;
export const MAX_TYPE_KEY_MODIFIERS = 4;
/** A button left `down` is released after this long without its `up`. */
export const STUCK_BUTTON_RELEASE_MS = 10_000;
/** Client gesture timing (normative for clients; here for docs/tests). */
export const HOLD_MS = 500;
export const DOUBLE_TAP_MS = 300;
export const MAX_FOLDER_DEPTH = 8;

// ---- v1.5 camera (PROTOCOL.md "v1.5") ----
/** A binary frame from the streaming phone is one JPEG of at most this many bytes (larger: dropped + error). */
export const MAX_CAMERA_FRAME_BYTES = 1024 * 1024;
/** Frames above this rate are dropped silently. */
export const MAX_CAMERA_FPS = 30;
/**
 * Hard WebSocket payload cap while the camera feature is on (ws closes 1009 above it). Text frames
 * stay bound by MAX_FRAME_BYTES; binary frames between 1 and 2 MiB are dropped with an error.
 */
export const MAX_BINARY_FRAME_BYTES = 2 * 1024 * 1024;
/** cameraStatus messages per second (connection stays open; excess dropped). */
export const MAX_CAMERA_STATUS_PER_SECOND = 10;
export const CAMERA_FACINGS = ['front', 'back'] as const;

// ---- v1.6 relay (PROTOCOL.md "v1.6"; limits live in relay/wire.ts) ----
/** ws maxPayload: what the advertised binary features need, never less than the text limit. */
export function maxPayloadFor(features: { camera: boolean; relay: boolean }): number {
  return Math.max(MAX_FRAME_BYTES, features.camera ? MAX_BINARY_FRAME_BYTES : 0, features.relay ? MAX_RELAY_FRAME_BYTES : 0);
}
export type CameraFacing = (typeof CAMERA_FACINGS)[number];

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
  /** v1.4: a client message whose feature the server doesn't currently advertise. */
  FEATURE_DISABLED: 'FEATURE_DISABLED',
  /** v1.4: selectProfile with an unknown id. */
  UNKNOWN_PROFILE: 'UNKNOWN_PROFILE',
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
  /** v1.4: the key has on/off state (render off until keyState says on). */
  toggle?: true;
  /** v1.4: extra gestures the key reacts to (tap is implied). */
  gestures?: Gesture[];
  /** v1.4: opens this (hidden) page on the phone; never pressed by v1.4 clients. */
  folder?: string;
  /** v1.4: returns from the current folder on the phone; never pressed by v1.4 clients. */
  back?: true;
}

export interface WirePage {
  id: string;
  name: string;
  keys: WireKey[];
  /** v1.4: a folder page, outside the normal page swipe. */
  hidden?: true;
}

export interface WireProfile {
  /** v1.4: the active profile's id (when the desktop has profiles). */
  id?: string;
  name: string;
  columns: number;
  rows: number;
  pages: WirePage[];
}

// ---- Client -> server ----

// ---- v1.4 vocabularies ----

export const GESTURES = ['tap', 'hold', 'double'] as const;
export type Gesture = (typeof GESTURES)[number];
/** Gestures a key can advertise (tap is implied). */
export type ExtraGesture = Exclude<Gesture, 'tap'>;

/** What a server may advertise; gates the client→server messages of v1.4. */
export const SERVER_FEATURES = ['gestures', 'profiles', 'pointer', 'keyboard', 'camera', 'relay'] as const;
export type ServerFeature = (typeof SERVER_FEATURES)[number];
/** What a v1.4 client may list on hello/pair (informational). Unknown names are kept but ignored. */
export const CLIENT_FEATURES = ['keyState', 'gestures', 'folders', 'followApp', 'profiles', 'pointer', 'keyboard', 'camera', 'relay'] as const;

export const POINTER_BUTTONS = ['left', 'right', 'middle'] as const;
export type PointerButton = (typeof POINTER_BUTTONS)[number];
export const CLICK_STATES = ['click', 'down', 'up'] as const;
export type ClickState = (typeof CLICK_STATES)[number];

export interface HelloMessage {
  type: 'hello';
  v: 1;
  deviceId: string;
  deviceName: string;
  token: string;
  /** v1.4: client capabilities (informational); [] when absent. */
  features: string[];
}

export interface PairMessage {
  type: 'pair';
  v: 1;
  deviceId: string;
  deviceName: string;
  code: string;
  /** v1.4: client capabilities (informational); [] when absent. */
  features: string[];
}

export interface PressMessage {
  type: 'press';
  keyId: string;
  requestId: string;
  /** v1.4: "tap" when absent. */
  gesture: Gesture;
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

/** v1.4 (feature `profiles`). */
export interface SelectProfileMessage {
  type: 'selectProfile';
  id: string;
}

/** v1.4 (feature `pointer`): relative move; dx/dy clamped to ±MAX_POINTER_DELTA. */
export interface PointerMessage {
  type: 'pointer';
  dx: number;
  dy: number;
}

/** v1.4 (feature `pointer`): dy > 0 scrolls towards the end of the document. */
export interface ScrollMessage {
  type: 'scroll';
  dx: number;
  dy: number;
}

/** v1.4 (feature `pointer`). */
export interface ClickMessage {
  type: 'click';
  button: PointerButton;
  state: ClickState;
}

/** v1.4 (feature `keyboard`). */
export interface TypeTextMessage {
  type: 'typeText';
  text: string;
}

/** v1.4 (feature `keyboard`): one hotkey key name + unique modifiers. */
export interface TypeKeyMessage {
  type: 'typeKey';
  key: string;
  modifiers: Modifier[];
}

/** v1.5 (feature `camera`): the phone started / stopped streaming JPEG frames as binary messages. */
export interface CameraStatusMessage {
  type: 'cameraStatus';
  streaming: boolean;
  facing: CameraFacing;
}

export type ClientMessage =
  | HelloMessage
  | PairMessage
  | PressMessage
  | GetImageMessage
  | SlideMessage
  | SelectProfileMessage
  | PointerMessage
  | ScrollMessage
  | ClickMessage
  | TypeTextMessage
  | TypeKeyMessage
  | CameraStatusMessage
  // v1.6 (feature `relay`)
  | RelayInMessage;

/** Client message types that are only valid after authentication. */
export type AuthenticatedClientMessage = Exclude<ClientMessage, HelloMessage | PairMessage>;

/** Every client message type that is only valid after authentication (→ NOT_AUTHENTICATED before). */
export const AUTHENTICATED_TYPES: ReadonlySet<string> = new Set<AuthenticatedClientMessage['type']>([
  'press',
  'getImage',
  'slide',
  'selectProfile',
  'pointer',
  'scroll',
  'click',
  'typeText',
  'typeKey',
  'cameraStatus',
  'peers',
  'clipRequest',
  'xferOffer',
  'xferAccept',
  'xferProgress',
  'xferEnd',
  'xferDone',
  'xferCancel',
]);

/** v1.4: which server feature each client message type needs (absent = always allowed). */
export const FEATURE_FOR_MESSAGE: Readonly<Partial<Record<ClientMessage['type'], ServerFeature>>> = {
  selectProfile: 'profiles',
  pointer: 'pointer',
  scroll: 'pointer',
  click: 'pointer',
  typeText: 'keyboard',
  typeKey: 'keyboard',
  cameraStatus: 'camera',
  peers: 'relay',
  clipRequest: 'relay',
  xferOffer: 'relay',
  xferAccept: 'relay',
  xferProgress: 'relay',
  xferEnd: 'relay',
  xferDone: 'relay',
  xferCancel: 'relay',
};

// ---- Server -> client ----

export interface WelcomeMessage {
  type: 'welcome';
  v: 1;
  serverId: string;
  serverName: string;
  token?: string;
  /** v1.4: what the client may use (see FEATURE_FOR_MESSAGE). */
  features?: ServerFeature[];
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

// ---- v1.4 ----

/** Replaces the advertised feature set. */
export interface FeaturesMessage {
  type: 'features';
  features: ServerFeature[];
}

/** One key's override; absent fields mean "the layout's value". Only `id` = clear. */
export interface WireKeyState {
  id: string;
  on?: boolean;
  label?: string;
  caption?: string;
  icon?: string;
  image?: string;
  value?: number;
  badge?: number;
}

export interface KeyStateMessage {
  type: 'keyState';
  /** true → the complete override set (clear everything not listed). */
  replace?: true;
  keys: WireKeyState[];
}

export interface ShowPageMessage {
  type: 'showPage';
  pageId: string;
  reason: 'app';
  app?: string;
}

export interface WireProfileSummary {
  id: string;
  name: string;
}

export interface ProfilesMessage {
  type: 'profiles';
  active: string;
  profiles: WireProfileSummary[];
}

// ---- v1.5 camera ----

/** What the Mac's camera consumers want; `want: false` means "don't stream". */
export interface CameraDemand {
  want: boolean;
  width: number;
  height: number;
  fps: number;
}

/** Nobody is using the camera; the size is the default preference (1280×720 @ 30). */
export const NO_CAMERA_DEMAND: Readonly<CameraDemand> = Object.freeze({ want: false, width: 1280, height: 720, fps: 30 });

export interface CameraDemandMessage extends CameraDemand {
  type: 'cameraDemand';
}

export type ServerMessage =
  | WelcomeMessage
  | LayoutMessage
  | PressResultMessage
  | ErrorMessage
  | ImageMessage
  | StripMessage
  | SliderValueMessage
  | FeaturesMessage
  | KeyStateMessage
  | ShowPageMessage
  | ProfilesMessage
  | CameraDemandMessage
  // v1.6 (feature `relay`)
  | RelayOutMessage;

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
    case 'selectProfile':
      return parseSelectProfile(data);
    case 'pointer':
    case 'scroll':
      return parseMotion(type, data);
    case 'click':
      return parseClick(data);
    case 'typeText':
      return parseTypeText(data);
    case 'typeKey':
      return parseTypeKey(data);
    case 'cameraStatus':
      return parseCameraStatus(data);
    default:
      if (isRelayMessageType(type)) {
        const relay = parseRelayMessage(type, data);
        return relay.ok ? relay : bad(relay.reason, type);
      }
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

  const features = parseFeatureList(data['features']);
  if (features === undefined) return bad(`"features" must be an array of at most ${MAX_FEATURES} names`, type);

  if (type === 'hello') {
    const token = data['token'];
    if (typeof token !== 'string' || !BASE64URL_RE.test(token)) return bad('"token" must be a base64url string', type);
    return { ok: true, message: { type, v: 1, deviceId, deviceName, token, features } };
  }

  // Any string is accepted here: a wrong-format code is still a wrong code and must count
  // as a failed attempt, not slip past the attempt counter as a BAD_MESSAGE.
  const code = data['code'];
  if (typeof code !== 'string' || code.length > 32) return bad('"code" must be a string', type);
  return { ok: true, message: { type, v: 1, deviceId, deviceName, code, features } };
}

const FEATURE_NAME_RE = /^[a-zA-Z]{1,32}$/;

/**
 * v1.4 feature list: absent → []. Malformed entries are dropped (unknown names are ignored by
 * the spec, so a garbled one is no worse); only a non-array or an oversized list is an error.
 */
export function parseFeatureList(value: unknown): string[] | undefined {
  if (value === undefined) return [];
  if (!Array.isArray(value) || value.length > MAX_FEATURES) return undefined;
  return [...new Set(value.filter((f): f is string => typeof f === 'string' && FEATURE_NAME_RE.test(f)))];
}

function parsePress(data: Record<string, unknown>): ParseResult {
  const keyId = data['keyId'];
  if (typeof keyId !== 'string' || keyId.length === 0 || keyId.length > 256) return bad('"keyId" must be a non-empty string', 'press');
  const requestId = data['requestId'];
  if (typeof requestId !== 'string' || requestId.length === 0 || requestId.length > MAX_REQUEST_ID_LENGTH) {
    return bad(`"requestId" must be a string of 1..${MAX_REQUEST_ID_LENGTH} chars`, 'press');
  }
  const gesture = data['gesture'] ?? 'tap';
  if (!(GESTURES as readonly unknown[]).includes(gesture)) return bad(`"gesture" must be one of ${GESTURES.join(', ')}`, 'press');
  return { ok: true, message: { type: 'press', keyId, requestId, gesture: gesture as Gesture } };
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

// ---- v1.4 client messages ----

const PROFILE_ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
// eslint-disable-next-line no-control-regex
const TYPE_TEXT_FORBIDDEN = /[\u0000-\u0008\u000b-\u001f\u007f]/;

function parseSelectProfile(data: Record<string, unknown>): ParseResult {
  const id = data['id'];
  if (typeof id !== 'string' || !PROFILE_ID_RE.test(id)) return bad('"id" must match [A-Za-z0-9_-]{1,64}', 'selectProfile');
  return { ok: true, message: { type: 'selectProfile', id } };
}

function clampDelta(value: number): number {
  return Math.min(MAX_POINTER_DELTA, Math.max(-MAX_POINTER_DELTA, value));
}

function parseMotion(type: 'pointer' | 'scroll', data: Record<string, unknown>): ParseResult {
  const dx = data['dx'];
  const dy = data['dy'];
  if (typeof dx !== 'number' || !Number.isFinite(dx) || typeof dy !== 'number' || !Number.isFinite(dy)) {
    return bad('"dx" and "dy" must be finite numbers', type);
  }
  return { ok: true, message: { type, dx: clampDelta(dx), dy: clampDelta(dy) } };
}

function parseClick(data: Record<string, unknown>): ParseResult {
  const button = data['button'];
  if (!(POINTER_BUTTONS as readonly unknown[]).includes(button)) return bad(`"button" must be one of ${POINTER_BUTTONS.join(', ')}`, 'click');
  const state = data['state'] ?? 'click';
  if (!(CLICK_STATES as readonly unknown[]).includes(state)) return bad(`"state" must be one of ${CLICK_STATES.join(', ')}`, 'click');
  return { ok: true, message: { type: 'click', button: button as PointerButton, state: state as ClickState } };
}

function parseTypeText(data: Record<string, unknown>): ParseResult {
  const text = data['text'];
  if (typeof text !== 'string' || text.length === 0 || text.length > MAX_TYPE_TEXT) {
    return bad(`"text" must be a string of 1..${MAX_TYPE_TEXT} chars`, 'typeText');
  }
  if (TYPE_TEXT_FORBIDDEN.test(text)) return bad('"text" must not contain control characters other than \\n and \\t', 'typeText');
  return { ok: true, message: { type: 'typeText', text } };
}

function parseTypeKey(data: Record<string, unknown>): ParseResult {
  const key = data['key'];
  if (typeof key !== 'string' || !KEY_NAMES.has(key) || MODIFIER_NAMES.has(key)) return bad('"key" must be a hotkey key name (not a modifier)', 'typeKey');
  const modifiers = data['modifiers'] ?? [];
  if (
    !Array.isArray(modifiers) ||
    modifiers.length > MAX_TYPE_KEY_MODIFIERS ||
    !modifiers.every((m): m is Modifier => typeof m === 'string' && isModifier(m)) ||
    new Set(modifiers).size !== modifiers.length
  ) {
    return bad('"modifiers" must be unique names from cmd, ctrl, alt, shift, win', 'typeKey');
  }
  return { ok: true, message: { type: 'typeKey', key, modifiers } };
}

// ---- v1.5 client messages ----

function parseCameraStatus(data: Record<string, unknown>): ParseResult {
  const streaming = data['streaming'];
  if (typeof streaming !== 'boolean') return bad('"streaming" must be a boolean', 'cameraStatus');
  const facing = data['facing'];
  if (!(CAMERA_FACINGS as readonly unknown[]).includes(facing)) return bad(`"facing" must be one of ${CAMERA_FACINGS.join(', ')}`, 'cameraStatus');
  return { ok: true, message: { type: 'cameraStatus', streaming, facing: facing as CameraFacing } };
}

/** JPEG frames start with the SOI marker FF D8. */
export function isJpeg(frame: Uint8Array): boolean {
  return frame.length >= 2 && frame[0] === 0xff && frame[1] === 0xd8;
}

// ---- v1.4 server message helpers ----

function clip(text: string): string {
  return text.length <= MAX_KEY_STATE_TEXT ? text : `${text.slice(0, MAX_KEY_STATE_TEXT - 1)}…`;
}

/**
 * Normalises one key-state override before it goes on the wire: truncates texts, clamps
 * `value`/`badge`, and drops fields that are malformed (so a buggy provider can't send them).
 */
export function normaliseKeyState(state: WireKeyState): WireKeyState {
  const out: WireKeyState = { id: state.id };
  if (typeof state.on === 'boolean') out.on = state.on;
  if (typeof state.label === 'string') out.label = clip(state.label);
  if (typeof state.caption === 'string') out.caption = clip(state.caption);
  if (typeof state.icon === 'string' && /^[a-z0-9-]{1,32}$/.test(state.icon)) out.icon = state.icon;
  if (typeof state.image === 'string' && IMAGE_HASH_RE.test(state.image)) out.image = state.image;
  if (typeof state.value === 'number' && Number.isFinite(state.value)) out.value = Math.min(1, Math.max(0, state.value));
  if (typeof state.badge === 'number' && Number.isFinite(state.badge)) out.badge = Math.min(MAX_BADGE, Math.max(0, Math.round(state.badge)));
  return out;
}
