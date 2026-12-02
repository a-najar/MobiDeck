// v1.6 relay wire format: message types, limits and validators for the `relay` feature
// (clipboard and files between computers, routed by the phone). Normative source:
// ../../protocol/PROTOCOL.md "v1.6". PURE: no I/O.

export const RELAY_FEATURE = 'relay';

// ---- Limits ----
export const MAX_CHUNK_BYTES = 256 * 1024;
export const CHUNK_HEADER_BYTES = 32;
/** The largest binary relay frame: header + one full chunk. */
export const MAX_RELAY_FRAME_BYTES = CHUNK_HEADER_BYTES + MAX_CHUNK_BYTES;
/** The sender keeps at most this much sent beyond the receiver's last `xferProgress.received`. */
export const SEND_WINDOW_BYTES = 4 * 1024 * 1024;
/** The receiver reports progress at least this often (and at the end). */
export const PROGRESS_EVERY_BYTES = 1024 * 1024;
export const MAX_TRANSFER_BYTES = 2 * 1024 * 1024 * 1024;
export const MAX_TRANSFER_FILES = 1000;
export const MAX_PATH_COMPONENT_BYTES = 255;
export const MAX_PATH_BYTES = 1024;
export const DISK_HEADROOM_BYTES = 64 * 1024 * 1024;
export const MAX_CLIP_TEXT_BYTES = 16 * 1024 * 1024;
export const MAX_CLIP_IMAGE_BYTES = 64 * 1024 * 1024;
/** Sender and phone keep a dropped transfer this long; receiver partial data survives 24 h. */
export const RESUME_WINDOW_MS = 10 * 60 * 1000;
export const PARTIAL_MAX_AGE_MS = 24 * 60 * 60 * 1000;
/** The phone connects to at most 3 computers; a little slack for future phones. */
export const MAX_PEERS = 8;
export const MAX_PEER_NAME = 128;
export const MAX_RELAY_REQUEST_ID = 128;

export const CLIP_TEXT_NAME = 'clipboard.txt';
export const CLIP_IMAGE_NAME = 'clipboard.png';

export const XFER_REASONS = [
  'CANCELLED',
  'PEER_GONE',
  'TOO_LARGE',
  'NO_SPACE',
  'BAD_PATH',
  'HASH_MISMATCH',
  'DISABLED',
  'EMPTY_CLIPBOARD',
  'UNSUPPORTED',
  'TIMEOUT',
  'ERROR',
] as const;
export type XferReason = (typeof XFER_REASONS)[number];

export type XferPurpose = 'files' | 'clipboard';
export type ClipKind = 'text' | 'image';

export interface WirePeer {
  id: string;
  name: string;
}

export interface XferFile {
  path: string;
  size: number;
}

export interface ResumeOffset {
  index: number;
  offset: number;
}

// ---- phone → computer ----

export interface PeersMessage {
  type: 'peers';
  peers: WirePeer[];
}

export interface ClipRequestMessage {
  type: 'clipRequest';
  requestId: string;
  to: string;
}

/** An offer as the RECEIVING computer gets it (the phone replaced `to` with `from`). */
export interface XferOfferIn {
  type: 'xferOffer';
  id: string;
  from: WirePeer;
  purpose: XferPurpose;
  files: XferFile[];
  total: number;
  clip?: { kind: ClipKind };
  requestId?: string;
}

export interface XferAcceptMessage {
  type: 'xferAccept';
  id: string;
  resume: ResumeOffset[];
}

export interface XferProgressMessage {
  type: 'xferProgress';
  id: string;
  received: number;
}

export interface XferEndMessage {
  type: 'xferEnd';
  id: string;
  sha256: string[];
}

export type XferDoneMessage =
  | { type: 'xferDone'; id: string; ok: true; saved: string }
  | { type: 'xferDone'; id: string; ok: false; reason: string };

export interface XferCancelMessage {
  type: 'xferCancel';
  id: string;
  reason: string;
  /** v1.6 addition: present when the cancel answers a `clipRequest` (no transfer was started). */
  requestId?: string;
}

export type RelayInMessage =
  | PeersMessage
  | ClipRequestMessage
  | XferOfferIn
  | XferAcceptMessage
  | XferProgressMessage
  | XferEndMessage
  | XferDoneMessage
  | XferCancelMessage;

// ---- computer → phone ----

/** An offer as the SENDING computer sends it. */
export interface XferOfferOut {
  type: 'xferOffer';
  id: string;
  to: string;
  purpose: XferPurpose;
  files: XferFile[];
  total: number;
  clip?: { kind: ClipKind };
  requestId?: string;
}

export type RelayOutMessage =
  | XferOfferOut
  | XferAcceptMessage
  | XferProgressMessage
  | XferEndMessage
  | XferDoneMessage
  | XferCancelMessage;

export const RELAY_MESSAGE_TYPES = ['peers', 'clipRequest', 'xferOffer', 'xferAccept', 'xferProgress', 'xferEnd', 'xferDone', 'xferCancel'] as const;
export type RelayMessageType = (typeof RELAY_MESSAGE_TYPES)[number];

export function isRelayMessageType(type: string): type is RelayMessageType {
  return (RELAY_MESSAGE_TYPES as readonly string[]).includes(type);
}

// ---- Validation ----

export type RelayParseResult = { ok: true; message: RelayInMessage } | { ok: false; reason: string; id?: string };

/** A transfer id: a lowercase UUID, exactly 36 chars. */
export const TRANSFER_ID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
/** A serverId: a UUID (any case, as `welcome` may send it). */
export const SERVER_ID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SHA256_RE = /^[0-9a-f]{64}$/;
const REASON_RE = /^[A-Z_]{1,32}$/;
// eslint-disable-next-line no-control-regex
const CONTROL = /[\u0000-\u001f\u007f]/;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isCount(value: unknown, max: number): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value <= max;
}

function peer(value: unknown): WirePeer | undefined {
  if (!isRecord(value)) return undefined;
  const id = value['id'];
  const name = value['name'];
  if (typeof id !== 'string' || !SERVER_ID_RE.test(id)) return undefined;
  if (typeof name !== 'string' || name.length === 0 || name.length > MAX_PEER_NAME || CONTROL.test(name)) return undefined;
  return { id: id.toLowerCase(), name };
}

function requestIdOf(value: unknown): string | undefined | false {
  if (value === undefined) return undefined;
  if (typeof value !== 'string' || value.length === 0 || value.length > MAX_RELAY_REQUEST_ID || CONTROL.test(value)) return false;
  return value;
}

/**
 * Validates a relay message (shape and types). Semantic limits (sizes, paths, totals) are the
 * receiver's job and are answered with `xferCancel`, not BAD_MESSAGE. `id` is reported when it
 * could be read, so the caller can still cancel that transfer.
 */
export function parseRelayMessage(type: RelayMessageType, data: Record<string, unknown>): RelayParseResult {
  if (type === 'peers') {
    const list = data['peers'];
    if (!Array.isArray(list) || list.length > MAX_PEERS) return { ok: false, reason: `"peers" must be an array of at most ${MAX_PEERS} computers` };
    const peers: WirePeer[] = [];
    for (const item of list) {
      const p = peer(item);
      if (!p) return { ok: false, reason: 'each peer needs a UUID "id" and a "name"' };
      if (!peers.some((q) => q.id === p.id)) peers.push(p);
    }
    return { ok: true, message: { type, peers } };
  }
  if (type === 'clipRequest') {
    const requestId = requestIdOf(data['requestId']);
    if (requestId === undefined || requestId === false) return { ok: false, reason: `"requestId" must be a string of 1..${MAX_RELAY_REQUEST_ID} chars` };
    const to = data['to'];
    if (typeof to !== 'string' || !SERVER_ID_RE.test(to)) return { ok: false, reason: '"to" must be a serverId' };
    return { ok: true, message: { type, requestId, to: to.toLowerCase() } };
  }

  const rawId = data['id'];
  if (typeof rawId !== 'string' || !TRANSFER_ID_RE.test(rawId)) return { ok: false, reason: '"id" must be a lowercase UUID' };
  const id = rawId;
  const bad = (reason: string): RelayParseResult => ({ ok: false, reason, id });

  switch (type) {
    case 'xferOffer': {
      const from = peer(data['from']);
      if (!from) return bad('"from" must be {"id": serverId, "name": string}');
      const purpose = data['purpose'];
      if (purpose !== 'files' && purpose !== 'clipboard') return bad('"purpose" must be "files" or "clipboard"');
      const list = data['files'];
      if (!Array.isArray(list) || list.length === 0) return bad('"files" must be a non-empty array');
      const files: XferFile[] = [];
      for (const item of list) {
        if (!isRecord(item) || typeof item['path'] !== 'string' || !isCount(item['size'], Number.MAX_SAFE_INTEGER)) {
          return bad('each file needs a string "path" and a non-negative integer "size"');
        }
        files.push({ path: item['path'], size: item['size'] });
      }
      const total = data['total'];
      if (!isCount(total, Number.MAX_SAFE_INTEGER)) return bad('"total" must be a non-negative integer');
      const offer: XferOfferIn = { type, id, from, purpose, files, total };
      const clip = data['clip'];
      if (clip !== undefined) {
        if (!isRecord(clip) || (clip['kind'] !== 'text' && clip['kind'] !== 'image')) return bad('"clip.kind" must be "text" or "image"');
        offer.clip = { kind: clip['kind'] };
      }
      if (purpose === 'clipboard' && !offer.clip) return bad('a clipboard offer needs "clip"');
      const requestId = requestIdOf(data['requestId']);
      if (requestId === false) return bad('"requestId" must be a short string');
      if (requestId !== undefined) offer.requestId = requestId;
      return { ok: true, message: offer };
    }
    case 'xferAccept': {
      const list = data['resume'];
      if (!Array.isArray(list) || list.length > MAX_TRANSFER_FILES) return bad('"resume" must be an array');
      const resume: ResumeOffset[] = [];
      for (const item of list) {
        if (!isRecord(item) || !isCount(item['index'], MAX_TRANSFER_FILES) || !isCount(item['offset'], Number.MAX_SAFE_INTEGER)) {
          return bad('each resume entry needs integer "index" and "offset"');
        }
        resume.push({ index: item['index'], offset: item['offset'] });
      }
      return { ok: true, message: { type, id, resume } };
    }
    case 'xferProgress': {
      const received = data['received'];
      if (!isCount(received, Number.MAX_SAFE_INTEGER)) return bad('"received" must be a non-negative integer');
      return { ok: true, message: { type, id, received } };
    }
    case 'xferEnd': {
      const list = data['sha256'];
      if (!Array.isArray(list) || list.length > MAX_TRANSFER_FILES || !list.every((h): h is string => typeof h === 'string' && SHA256_RE.test(h))) {
        return bad('"sha256" must be an array of 64-char lowercase hex hashes');
      }
      return { ok: true, message: { type, id, sha256: list } };
    }
    case 'xferDone': {
      const ok = data['ok'];
      if (ok === true) {
        const saved = data['saved'];
        if (typeof saved !== 'string' || saved.length > 1024 || CONTROL.test(saved)) return bad('"saved" must be a string');
        return { ok: true, message: { type, id, ok: true, saved } };
      }
      if (ok === false) {
        const reason = data['reason'];
        if (typeof reason !== 'string' || !REASON_RE.test(reason)) return bad('"reason" must be a reason code');
        return { ok: true, message: { type, id, ok: false, reason } };
      }
      return bad('"ok" must be true or false');
    }
    case 'xferCancel': {
      const reason = data['reason'];
      if (typeof reason !== 'string' || !REASON_RE.test(reason)) return bad('"reason" must be a reason code');
      const requestId = requestIdOf(data['requestId']);
      if (requestId === false) return bad('"requestId" must be a short string');
      return { ok: true, message: requestId === undefined ? { type, id, reason } : { type, id, reason, requestId } };
    }
  }
}

/** Reason codes this version knows; anything else is shown as a generic error. */
export function knownReason(reason: string): XferReason {
  return (XFER_REASONS as readonly string[]).includes(reason) ? (reason as XferReason) : 'ERROR';
}

/** Human text for a reason code (window, notifications, press results). Never contains user data. */
export function describeReason(reason: string): string {
  switch (knownReason(reason)) {
    case 'CANCELLED':
      return 'Cancelled';
    case 'PEER_GONE':
      return 'The other computer went away';
    case 'TOO_LARGE':
      return 'Too large';
    case 'NO_SPACE':
      return 'Not enough disk space on the receiving computer';
    case 'BAD_PATH':
      return 'A file name was not allowed';
    case 'HASH_MISMATCH':
      return 'The data arrived damaged';
    case 'DISABLED':
      return 'Receiving is turned off on the other computer';
    case 'EMPTY_CLIPBOARD':
      return 'The clipboard is empty';
    case 'UNSUPPORTED':
      return 'Not supported on that computer';
    case 'TIMEOUT':
      return 'Timed out';
    case 'ERROR':
      return 'Transfer failed';
  }
}
