// v1.6 sending side of one transfer: offer → (accept) → stream chunks from the resume offsets
// within the 4 MiB window → xferEnd with SHA-256 → done / cancel. Survives a dropped phone
// connection for RESUME_WINDOW_MS: the phone re-offers to the receiver, whose xferAccept (with the
// offsets it holds) arrives here again, possibly on a new connection.
//
// State machine only; the file system, clock and link are injected.

import { encodeChunk } from './codec.ts';
import type { RelayFileHandle, RelayFs, SetTimer, Timer } from './deps.ts';
import type { ClipKind, ResumeOffset, XferOfferOut, XferPurpose, XferReason } from './wire.ts';
import { MAX_CHUNK_BYTES, RESUME_WINDOW_MS, SEND_WINDOW_BYTES, describeReason } from './wire.ts';
import { createHash } from 'node:crypto';

/** One file to send: where its bytes come from. */
export interface SendSource {
  /** Wire path (relative, checked). */
  path: string;
  size: number;
  /** Absolute local path, for "Show in Finder" (absent for clipboard data). */
  localPath?: string;
  open(): Promise<SourceReader>;
  sha256(): Promise<string>;
}

export interface SourceReader {
  read(length: number, position: number): Promise<Buffer>;
  close(): Promise<void>;
}

export function fileSource(fs: RelayFs, localPath: string, wirePath: string, size: number): SendSource {
  let hash: Promise<string> | undefined;
  return {
    path: wirePath,
    size,
    localPath,
    async open() {
      const handle: RelayFileHandle = await fs.open(localPath, 'r');
      return { read: (length, position) => handle.read(length, position), close: () => handle.close() };
    },
    sha256: () => (hash ??= fs.hashFile(localPath)),
  };
}

export function bufferSource(wirePath: string, data: Buffer): SendSource {
  const digest = createHash('sha256').update(data).digest('hex');
  return {
    path: wirePath,
    size: data.length,
    async open() {
      return { read: async (length, position) => data.subarray(position, position + length), close: async () => {} };
    },
    sha256: async () => digest,
  };
}

/** What a sender needs from the connection the transfer currently runs on. */
export interface SendLink {
  send(message: unknown): void;
  /** false when the link is closed (the chunk was not sent). */
  sendBinary(frame: Buffer): boolean;
}

export type SenderState = 'offered' | 'sending' | 'finishing' | 'paused' | 'done' | 'failed' | 'cancelled';

export interface SenderOptions {
  id: string;
  to: { id: string; name: string };
  purpose: XferPurpose;
  sources: SendSource[];
  clip?: { kind: ClipKind };
  requestId?: string;
  link: SendLink;
  setTimer: SetTimer;
  onChange(): void;
  logger?: { warn(message: string): void };
  windowBytes?: number;
  chunkBytes?: number;
  resumeWindowMs?: number;
}

export interface Sender {
  readonly id: string;
  readonly to: { id: string; name: string };
  readonly purpose: XferPurpose;
  readonly sources: readonly SendSource[];
  readonly total: number;
  state(): SenderState;
  /** Bytes the receiver confirmed (its latest xferProgress). */
  received(): number;
  reason(): string | undefined;
  saved(): string | undefined;
  /** Is this transfer currently bound to `link`? */
  boundTo(link: SendLink): boolean;
  start(): void;
  onAccept(link: SendLink, resume: readonly ResumeOffset[]): void;
  onProgress(link: SendLink, received: number): void;
  onDone(ok: boolean, savedOrReason: string): void;
  onCancel(reason: string): void;
  /** The connection this transfer ran on went away: pause and wait for a resume. */
  linkLost(link: SendLink): void;
  /** The user cancelled here. */
  cancel(): void;
  /** Stops timers and reading (service shutdown). */
  dispose(): void;
}

export function createSender(options: SenderOptions): Sender {
  const { id, to, purpose, sources } = options;
  const windowBytes = options.windowBytes ?? SEND_WINDOW_BYTES;
  const chunkBytes = Math.min(options.chunkBytes ?? MAX_CHUNK_BYTES, MAX_CHUNK_BYTES);
  const resumeWindowMs = options.resumeWindowMs ?? RESUME_WINDOW_MS;
  const total = sources.reduce((sum, s) => sum + s.size, 0);

  let link: SendLink | undefined = options.link;
  let state: SenderState = 'offered';
  let reason: string | undefined;
  let saved: string | undefined;
  /** Next byte to send, per file. */
  let positions: number[] = sources.map(() => 0);
  let acked = 0;
  /** Bumped on every (re-)accept, so a pump from an older accept stops. */
  let epoch = 0;
  let pumping = false;
  /** Something (progress, a re-accept) happened while a pump was running: run it again. */
  let again = false;
  let reader: { index: number; reader: SourceReader } | undefined;
  let timer: Timer | undefined;

  const sentTotal = (): number => positions.reduce((a, b) => a + b, 0);

  const armTimer = (onExpire: () => void): void => {
    timer?.cancel();
    timer = options.setTimer(onExpire, resumeWindowMs);
  };
  const clearTimer = (): void => {
    timer?.cancel();
    timer = undefined;
  };

  const closeReader = (): void => {
    const r = reader;
    reader = undefined;
    void r?.reader.close().catch(() => undefined);
  };

  const finish = (next: 'done' | 'failed' | 'cancelled', why?: string): void => {
    if (state === 'done' || state === 'failed' || state === 'cancelled') return;
    state = next;
    if (why !== undefined) reason = why;
    clearTimer();
    closeReader();
    epoch++;
    options.onChange();
  };

  const fail = (why: XferReason, tell: boolean): void => {
    if (tell) link?.send({ type: 'xferCancel', id, reason: why });
    finish(why === 'CANCELLED' ? 'cancelled' : 'failed', why);
  };

  const readerFor = async (index: number): Promise<SourceReader> => {
    if (reader?.index === index) return reader.reader;
    closeReader();
    const opened = await sources[index]!.open();
    reader = { index, reader: opened };
    return opened;
  };

  const pump = (): void => {
    if (pumping) {
      again = true;
      return;
    }
    pumping = true;
    again = false;
    void runPump().finally(() => {
      pumping = false;
      if (again && state === 'sending') pump();
    });
  };

  const runPump = async (): Promise<void> => {
    const myEpoch = epoch;
    try {
      while (state === 'sending' && epoch === myEpoch) {
        const index = positions.findIndex((p, i) => p < sources[i]!.size);
        if (index < 0) {
          await sendEnd(myEpoch);
          return;
        }
        const source = sources[index]!;
        const position = positions[index]!;
        const length = Math.min(chunkBytes, source.size - position);
        if (sentTotal() - acked + length > windowBytes) return; // wait for xferProgress
        const r = await readerFor(index);
        const data = await r.read(length, position);
        if (state !== 'sending' || epoch !== myEpoch) return;
        if (data.length !== length) {
          options.logger?.warn(`Transfer ${id}: a file changed or shrank while it was being sent.`);
          return fail('ERROR', true);
        }
        if (!link || !link.sendBinary(encodeChunk(id, index, position, data))) {
          // The connection is gone; linkLost() pauses us.
          return;
        }
        positions[index] = position + length;
        if (positions[index] === source.size) closeReader();
        options.onChange();
      }
    } catch (error) {
      if (state === 'sending' && epoch === myEpoch) {
        options.logger?.warn(`Transfer ${id}: cannot read a file (${(error as Error).message}).`);
        fail('ERROR', true);
      }
    }
  };

  const sendEnd = async (myEpoch: number): Promise<void> => {
    const hashes: string[] = [];
    for (const source of sources) hashes.push(await source.sha256());
    if (state !== 'sending' || epoch !== myEpoch) return;
    state = 'finishing';
    link?.send({ type: 'xferEnd', id, sha256: hashes });
    options.onChange();
  };

  return {
    id,
    to,
    purpose,
    sources,
    total,
    state: () => state,
    received: () => acked,
    reason: () => reason,
    saved: () => saved,
    boundTo: (l) => link === l,

    start() {
      const offer: XferOfferOut = {
        type: 'xferOffer',
        id,
        to: to.id,
        purpose,
        files: sources.map((s) => ({ path: s.path, size: s.size })),
        total,
        ...(options.clip ? { clip: options.clip } : {}),
        ...(options.requestId ? { requestId: options.requestId } : {}),
      };
      link?.send(offer);
      // Nobody accepted within the resume window: give up.
      armTimer(() => fail('TIMEOUT', true));
      options.onChange();
    },

    onAccept(from, resume) {
      if (state === 'done' || state === 'failed' || state === 'cancelled') return;
      const next = sources.map(() => 0);
      for (const entry of resume) {
        const source = sources[entry.index];
        if (!source || entry.offset > source.size) return fail('ERROR', true);
        next[entry.index] = entry.offset;
      }
      link = from;
      clearTimer();
      closeReader();
      positions = next;
      acked = next.reduce((a, b) => a + b, 0);
      epoch++;
      state = 'sending';
      options.onChange();
      pump();
    },

    onProgress(from, value) {
      if (state !== 'sending' && state !== 'finishing') return;
      link = from;
      acked = Math.min(value, total);
      options.onChange();
      if (state === 'sending') pump();
    },

    onDone(ok, savedOrReason) {
      if (ok) {
        saved = savedOrReason;
        acked = total;
        finish('done');
      } else finish('failed', savedOrReason);
    },

    onCancel(why) {
      finish(why === 'CANCELLED' ? 'cancelled' : 'failed', why);
    },

    linkLost(lost) {
      if (link !== lost) return;
      link = undefined;
      if (state === 'done' || state === 'failed' || state === 'cancelled') return;
      state = 'paused';
      epoch++;
      closeReader();
      // The offer is kept for the resume window; after that nobody will resume it.
      armTimer(() => finish('failed', 'PEER_GONE'));
      options.onChange();
    },

    cancel() {
      fail('CANCELLED', true);
    },

    dispose() {
      clearTimer();
      closeReader();
      epoch++;
    },
  };
}

/** Short status text for a sender (window, logs). */
export function senderStatus(sender: Sender): string {
  switch (sender.state()) {
    case 'offered':
      return 'Waiting for the other computer';
    case 'sending':
      return 'Sending';
    case 'finishing':
      return 'Checking';
    case 'paused':
      return 'Paused: waiting for the phone';
    case 'done':
      return 'Sent';
    case 'cancelled':
      return 'Cancelled';
    case 'failed':
      return describeReason(sender.reason() ?? 'ERROR');
  }
}
