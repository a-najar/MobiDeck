// v1.6 receiving side of one transfer. Validates the offer, writes chunks into
// `<downloadDir>/.partial/<id>/<index>` (clipboard data stays in memory), reports progress at
// least every 1 MiB, verifies every SHA-256 on xferEnd, then moves the files into place (never
// overwriting) or writes the clipboard. A transfer offered again with the same id resumes from
// what is held — in memory, or on disk after a restart (the offer is kept next to the data).
//
// State machine only; the file system, clipboard, notifier and clock are injected.

import { createHash } from 'node:crypto';
import { dirname, join } from 'node:path';
import type { Chunk } from './codec.ts';
import type { Notify, RelayClipboard, RelayFileHandle, RelayFs, SetTimer, Timer } from './deps.ts';
import { checkOfferFiles, firstFreeName, isSingleFile, localComponent, receivedFolderName, safeJoin } from './paths.ts';
import type { SendLink } from './sender.ts';
import type { ResumeOffset, WirePeer, XferFile, XferOfferIn, XferPurpose, XferReason } from './wire.ts';
import {
  CLIP_IMAGE_NAME,
  CLIP_TEXT_NAME,
  DISK_HEADROOM_BYTES,
  MAX_CLIP_IMAGE_BYTES,
  MAX_CLIP_TEXT_BYTES,
  PARTIAL_MAX_AGE_MS,
  PROGRESS_EVERY_BYTES,
  RESUME_WINDOW_MS,
  SEND_WINDOW_BYTES,
  describeReason,
} from './wire.ts';

export const PARTIAL_DIR = '.partial';
const MANIFEST = 'offer.json';
const PNG_SIGNATURE = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
/** A misbehaving router can't make us queue unbounded data. */
const MAX_QUEUED_BYTES = 2 * SEND_WINDOW_BYTES;

export interface ReceiveSettings {
  receiveFiles: boolean;
  receiveClipboard: boolean;
  downloadDir: string;
}

export type OfferVerdict = { ok: true } | { ok: false; reason: XferReason; message: string };

/** Everything the receiver checks before it accepts (settings, limits, paths, disk space). */
export async function checkIncomingOffer(
  offer: XferOfferIn,
  ctx: { settings: ReceiveSettings; fs: RelayFs; clipboard?: RelayClipboard },
): Promise<OfferVerdict> {
  const no = (reason: XferReason, message: string): OfferVerdict => ({ ok: false, reason, message });
  if (offer.purpose === 'clipboard') {
    if (!ctx.settings.receiveClipboard) return no('DISABLED', 'receiving the clipboard is off');
    const file = offer.files[0];
    const kind = offer.clip?.kind;
    if (offer.files.length !== 1 || !file || file.size !== offer.total) return no('ERROR', 'a clipboard offer has exactly one file');
    if (file.path !== (kind === 'image' ? CLIP_IMAGE_NAME : CLIP_TEXT_NAME)) return no('BAD_PATH', 'unexpected clipboard file name');
    if (file.size > (kind === 'image' ? MAX_CLIP_IMAGE_BYTES : MAX_CLIP_TEXT_BYTES)) return no('TOO_LARGE', 'clipboard data too large');
    if (!ctx.clipboard || (kind === 'image' && !ctx.clipboard.writeImage)) return no('UNSUPPORTED', `this computer can't put ${kind === 'image' ? 'images' : 'text'} on its clipboard`);
    return { ok: true };
  }
  if (!ctx.settings.receiveFiles) return no('DISABLED', 'receiving files is off');
  const files = checkOfferFiles(offer.files, offer.total);
  if (!files.ok) return files;
  try {
    await ctx.fs.mkdir(ctx.settings.downloadDir);
    const free = await ctx.fs.freeBytes(ctx.settings.downloadDir);
    if (free < offer.total + DISK_HEADROOM_BYTES) return no('NO_SPACE', 'not enough free disk space');
  } catch (error) {
    return no('ERROR', `cannot use the download folder: ${(error as Error).message}`);
  }
  return { ok: true };
}

export type ReceiverState = 'preparing' | 'receiving' | 'verifying' | 'paused' | 'done' | 'failed' | 'cancelled';

export interface ReceiverOptions {
  offer: XferOfferIn;
  link: SendLink;
  fs: RelayFs;
  downloadDir: string;
  platform: 'mac' | 'windows' | 'unsupported';
  clipboard?: RelayClipboard;
  notify?: Notify;
  now: () => Date;
  setTimer: SetTimer;
  onChange(): void;
  logger?: { info(message: string): void; warn(message: string): void };
  progressEveryBytes?: number;
  resumeWindowMs?: number;
}

export interface Receiver {
  readonly id: string;
  readonly from: WirePeer;
  readonly purpose: XferPurpose;
  readonly files: readonly XferFile[];
  readonly total: number;
  state(): ReceiverState;
  received(): number;
  reason(): string | undefined;
  /** File or folder name it was saved as (files), or "clipboard". */
  saved(): string | undefined;
  /** Absolute path of what was saved (for "Show in Finder"); files only. */
  savedPath(): string | undefined;
  boundTo(link: SendLink): boolean;
  /** Same id, same files: an offer for this very transfer (a resume). */
  sameOffer(offer: XferOfferIn): boolean;
  /** Prepares storage (resuming what is on disk) and answers xferAccept. */
  begin(): Promise<void>;
  /** The phone offered it again (a resume): answer xferAccept with what is held now. */
  reoffer(link: SendLink): void;
  onChunk(link: SendLink, chunk: Chunk): void;
  onEnd(link: SendLink, sha256: readonly string[]): void;
  onCancel(reason: string): void;
  linkLost(link: SendLink): void;
  cancel(): void;
  dispose(): void;
}

export function partialDirOf(downloadDir: string, id: string): string {
  return join(downloadDir, PARTIAL_DIR, id);
}

function manifestOf(offer: XferOfferIn): string {
  return JSON.stringify({ from: offer.from.id, purpose: offer.purpose, total: offer.total, files: offer.files.map((f) => [f.path, f.size]) });
}

export function createReceiver(options: ReceiverOptions): Receiver {
  const { offer, fs, downloadDir, platform } = options;
  const { id, from, purpose, files, total } = offer;
  const progressEvery = options.progressEveryBytes ?? PROGRESS_EVERY_BYTES;
  const resumeWindowMs = options.resumeWindowMs ?? RESUME_WINDOW_MS;
  const partialDir = partialDirOf(downloadDir, id);
  const partialPath = (index: number): string => join(partialDir, String(index));
  /** Clipboard data never touches the disk. */
  const memory: Buffer | undefined = purpose === 'clipboard' ? Buffer.alloc(total) : undefined;

  let link: SendLink | undefined = options.link;
  let state: ReceiverState = 'preparing';
  let reason: string | undefined;
  let saved: string | undefined;
  let savedPath: string | undefined;
  const held: number[] = files.map(() => 0);
  let reported = 0;
  let queue: Promise<void> = Promise.resolve();
  let queuedBytes = 0;
  let handle: { index: number; handle: RelayFileHandle } | undefined;
  let timer: Timer | undefined;

  const receivedTotal = (): number => held.reduce((a, b) => a + b, 0);
  const terminal = (): boolean => state === 'done' || state === 'failed' || state === 'cancelled';

  const closeHandle = async (): Promise<void> => {
    const h = handle;
    handle = undefined;
    await h?.handle.close().catch(() => undefined);
  };

  const removePartial = async (): Promise<void> => {
    if (memory) memory.fill(0);
    else await fs.rm(partialDir).catch(() => undefined);
  };

  const enqueue = (work: () => Promise<void>): void => {
    queue = queue.then(async () => {
      if (terminal()) return;
      try {
        await work();
      } catch (error) {
        options.logger?.warn(`Transfer ${id}: ${(error as Error).message}`);
        await abort('ERROR', true);
      }
    });
  };

  const finish = (next: 'done' | 'failed' | 'cancelled', why?: string): void => {
    if (terminal()) return;
    state = next;
    if (why !== undefined) reason = why;
    timer?.cancel();
    timer = undefined;
    options.onChange();
  };

  /** Stops the transfer, deletes partial data; tells the other side with xferCancel if asked. */
  const abort = async (why: XferReason | string, tell: boolean): Promise<void> => {
    if (terminal()) return;
    if (tell) link?.send({ type: 'xferCancel', id, reason: why });
    finish(why === 'CANCELLED' ? 'cancelled' : 'failed', why);
    await closeHandle();
    await removePartial();
  };

  const sendAccept = (): void => {
    const resume: ResumeOffset[] = held.map((offset, index) => ({ index, offset }));
    reported = receivedTotal();
    link?.send({ type: 'xferAccept', id, resume });
  };

  const handleFor = async (index: number): Promise<RelayFileHandle> => {
    if (handle?.index === index) return handle.handle;
    await closeHandle();
    const opened = await fs.open(partialPath(index), 'a');
    handle = { index, handle: opened };
    return opened;
  };

  const write = async (chunk: Chunk): Promise<void> => {
    const file = files[chunk.index];
    if (!file) return abort('ERROR', true);
    const end = chunk.offset + chunk.payload.length;
    if (end > file.size) return abort('ERROR', true);
    const have = held[chunk.index]!;
    if (chunk.offset > have) return abort('ERROR', true); // a gap
    // At or below what is held: a chunk resent after a resume (the same bytes). Skip the held part.
    if (end <= have) return;
    const skip = have - chunk.offset;
    const data = skip > 0 ? chunk.payload.subarray(skip) : chunk.payload;
    if (memory) memory.set(data, have);
    else await (await handleFor(chunk.index)).write(data, have);
    held[chunk.index] = end;
    const now = receivedTotal();
    if (now - reported >= progressEvery || now === total) {
      reported = now;
      link?.send({ type: 'xferProgress', id, received: now });
    }
    options.onChange();
    if (end === file.size) await closeHandle();
  };

  const verify = async (hashes: readonly string[]): Promise<boolean> => {
    if (memory) return hashes[0] === createHash('sha256').update(memory).digest('hex');
    for (let i = 0; i < files.length; i++) {
      const path = partialPath(i);
      if (!(await fs.stat(path))) await fs.writeFile(path, ''); // empty files never got a chunk
      if ((await fs.hashFile(path)) !== hashes[i]) return false;
    }
    return true;
  };

  const exists = async (path: string): Promise<boolean> => (await fs.stat(path)) !== undefined;

  const placeFiles = async (): Promise<void> => {
    await fs.mkdir(downloadDir);
    if (isSingleFile(files)) {
      const name = await firstFreeName(localComponent(files[0]!.path, platform), (c) => exists(join(downloadDir, c)));
      await fs.rename(partialPath(0), join(downloadDir, name));
      saved = name;
      savedPath = join(downloadDir, name);
    } else {
      const folder = await firstFreeName(receivedFolderName(from.name, options.now()), (c) => exists(join(downloadDir, c)), true);
      const root = join(downloadDir, folder);
      await fs.mkdir(root);
      for (let i = 0; i < files.length; i++) {
        const target = safeJoin(root, files[i]!.path, platform);
        if (!target) throw new Error('a path escaped the download folder');
        await fs.mkdir(dirname(target));
        // Windows-only renames (`?` → `_`) can make two names equal: number them.
        const parent = dirname(target);
        const name = await firstFreeName(target.slice(parent.length + 1), (c) => exists(join(parent, c)));
        await fs.rename(partialPath(i), join(parent, name));
      }
      saved = folder;
      savedPath = root;
    }
    await fs.rm(partialDir);
    const count = files.length;
    options.notify?.({ title: 'MobiDeck', body: count === 1 ? `${saved} from ${from.name}` : `${count} files from ${from.name}` });
  };

  const placeClipboard = async (): Promise<boolean> => {
    const clipboard = options.clipboard;
    if (!clipboard || !memory) return false;
    if (offer.clip?.kind === 'image') {
      if (!clipboard.writeImage || memory.length < 8 || !memory.subarray(0, 8).equals(PNG_SIGNATURE)) return false;
      await clipboard.writeImage(Buffer.from(memory));
    } else {
      let text: string;
      try {
        text = new TextDecoder('utf-8', { fatal: true }).decode(memory);
      } catch {
        return false;
      }
      await clipboard.writeText(text);
    }
    memory.fill(0);
    saved = 'clipboard';
    const paste = platform === 'windows' ? 'Ctrl+V' : '⌘V';
    options.notify?.({ title: 'MobiDeck', body: `Clipboard from ${from.name}: paste with ${paste}` });
    return true;
  };

  const end = async (hashes: readonly string[]): Promise<void> => {
    if (state !== 'receiving') return;
    const doneFail = async (why: XferReason): Promise<void> => {
      link?.send({ type: 'xferDone', id, ok: false, reason: why });
      finish('failed', why);
      await closeHandle();
      await removePartial();
    };
    if (hashes.length !== files.length || held.some((h, i) => h !== files[i]!.size)) return doneFail('ERROR');
    state = 'verifying';
    options.onChange();
    await closeHandle();
    if (!(await verify(hashes))) return doneFail('HASH_MISMATCH');
    try {
      if (memory) {
        if (!(await placeClipboard())) return doneFail(offer.clip?.kind === 'image' ? 'UNSUPPORTED' : 'ERROR');
      } else await placeFiles();
    } catch (error) {
      options.logger?.warn(`Transfer ${id}: could not save (${(error as Error).message}).`);
      return doneFail('ERROR');
    }
    link?.send({ type: 'xferDone', id, ok: true, saved: saved! });
    finish('done');
    options.logger?.info(`Received ${files.length === 1 ? '1 file' : `${files.length} files`} from ${from.name}.`);
  };

  return {
    id,
    from,
    purpose,
    files,
    total,
    state: () => state,
    received: receivedTotal,
    reason: () => reason,
    saved: () => saved,
    savedPath: () => savedPath,
    boundTo: (l) => link === l,
    sameOffer: (other) => other.id === id && manifestOf(other) === manifestOf(offer),

    async begin() {
      if (!memory) {
        await fs.mkdir(partialDir);
        const manifestPath = join(partialDir, MANIFEST);
        const previous = await fs.readFile(manifestPath).then((b) => b.toString('utf8'), () => undefined);
        if (previous !== manifestOf(offer)) {
          // Different (or no) data under this id: start clean.
          await fs.rm(partialDir);
          await fs.mkdir(partialDir);
          await fs.writeFile(manifestPath, manifestOf(offer));
        }
        for (let i = 0; i < files.length; i++) {
          const info = await fs.stat(partialPath(i));
          if (!info || !info.isFile) continue;
          if (info.size > files[i]!.size) await fs.truncate(partialPath(i), 0);
          else held[i] = info.size;
        }
      }
      state = 'receiving';
      sendAccept();
      options.onChange();
    },

    reoffer(next) {
      if (terminal()) return;
      link = next;
      timer?.cancel();
      timer = undefined;
      // After the queued writes, so the offsets are what is really held.
      enqueue(async () => {
        await closeHandle();
        state = 'receiving';
        sendAccept();
        options.onChange();
      });
    },

    onChunk(from, chunk) {
      if (state !== 'receiving' && state !== 'preparing') return;
      link = from;
      queuedBytes += chunk.payload.length;
      if (queuedBytes > MAX_QUEUED_BYTES) {
        void abort('ERROR', true);
        return;
      }
      enqueue(async () => {
        queuedBytes -= chunk.payload.length;
        await write(chunk);
      });
    },

    onEnd(from, sha256) {
      link = from;
      enqueue(() => end(sha256));
    },

    onCancel(why) {
      if (terminal()) return;
      // The state flips right away (queued writes are skipped); the cleanup runs after them.
      finish(why === 'CANCELLED' ? 'cancelled' : 'failed', why);
      void queue.then(async () => {
        await closeHandle();
        await removePartial();
      });
    },

    linkLost(lost) {
      if (link !== lost || terminal()) return;
      link = undefined;
      state = 'paused';
      timer?.cancel();
      // The phone gives up after the same window; then nobody will resume this.
      timer = options.setTimer(() => void abort('PEER_GONE', false), resumeWindowMs);
      options.onChange();
    },

    cancel() {
      void abort('CANCELLED', true);
    },

    dispose() {
      timer?.cancel();
      timer = undefined;
      void closeHandle();
    },
  };
}

/** Deletes partial transfers whose newest file is older than 24 h (run on startup). */
export async function cleanupPartials(fs: RelayFs, downloadDir: string, now: number, maxAgeMs = PARTIAL_MAX_AGE_MS): Promise<number> {
  const root = join(downloadDir, PARTIAL_DIR);
  let entries: string[];
  try {
    entries = await fs.readdir(root);
  } catch {
    return 0;
  }
  let removed = 0;
  for (const entry of entries) {
    const dir = join(root, entry);
    const info = await fs.stat(dir).catch(() => undefined);
    if (!info) continue;
    let newest = info.mtimeMs;
    if (info.isDirectory) {
      for (const name of await fs.readdir(dir).catch(() => [] as string[])) {
        const child = await fs.stat(join(dir, name)).catch(() => undefined);
        if (child) newest = Math.max(newest, child.mtimeMs);
      }
    }
    if (now - newest > maxAgeMs) {
      await fs.rm(dir).catch(() => undefined);
      removed++;
    }
  }
  return removed;
}

/** Short status text for a receiver (window, logs). */
export function receiverStatus(receiver: Receiver): string {
  switch (receiver.state()) {
    case 'preparing':
      return 'Starting';
    case 'receiving':
      return 'Receiving';
    case 'verifying':
      return 'Checking';
    case 'paused':
      return 'Paused: waiting for the phone';
    case 'done':
      return 'Received';
    case 'cancelled':
      return 'Cancelled';
    case 'failed':
      return describeReason(receiver.reason() ?? 'ERROR');
  }
}
