// v1.6 relay service: everything one computer does for "clipboard and files between computers".
// The phone is the router; this computer only ever talks to phones (links). It keeps:
//   - the peers each relay-capable phone reported (`peers`),
//   - the transfers it sends (sender.ts) and receives (receiver.ts), by transfer id, so a
//     transfer survives its phone connection dropping and resumes on a new one.
// The server feeds it relay messages and MDX1 frames; key presses, the window and `clipRequest`
// start transfers. All OS access (files, clipboard, notifications, picker, clock) is injected.

import { randomUUID } from 'node:crypto';
import type { Platform } from '../actions/types.ts';
import { decodeChunk } from './codec.ts';
import { collectFiles } from './collect.ts';
import { nodeRelayFs, realSetTimer } from './deps.ts';
import type { Notify, RelayClipboard, RelayFs, SetTimer } from './deps.ts';
import { checkIncomingOffer, cleanupPartials, createReceiver, receiverStatus } from './receiver.ts';
import type { ReceiveSettings, Receiver } from './receiver.ts';
import { bufferSource, createSender, fileSource, senderStatus } from './sender.ts';
import type { SendLink, Sender } from './sender.ts';
import type { RelayInMessage, RelayOutMessage, WirePeer, XferOfferIn, XferReason } from './wire.ts';
import { CLIP_IMAGE_NAME, CLIP_TEXT_NAME, MAX_CLIP_IMAGE_BYTES, MAX_CLIP_TEXT_BYTES, describeReason } from './wire.ts';

/** One phone connection that negotiated `relay` (both sides). */
export interface RelayLink extends SendLink {
  /** The phone's name (window only). */
  readonly deviceName: string;
  send(message: RelayOutMessage): void;
}

export interface RelayLogger {
  info(message: string): void;
  warn(message: string): void;
  error(message: string): void;
}

export interface RelayServiceOptions {
  /** This computer's serverId (a transfer to itself is refused). */
  selfId: string;
  platform: Platform;
  logger: RelayLogger;
  /** Current receive settings (read at each offer). */
  settings(): ReceiveSettings;
  fs?: RelayFs;
  /** The OS clipboard. Absent: clipboard transfers answer UNSUPPORTED. Tests inject a fake. */
  clipboard?: RelayClipboard;
  /** "3 files from MacBook Pro". Absent: logged only. */
  notify?: Notify;
  /** Desktop app: native file/folder picker. Absent (CLI): sendFiles needs the MobiDeck app. */
  pickFiles?: () => Promise<string[] | undefined>;
  now?: () => Date;
  setTimer?: SetTimer;
  randomId?: () => string;
  // Test knobs (defaults are the protocol's values).
  windowBytes?: number;
  chunkBytes?: number;
  progressEveryBytes?: number;
  resumeWindowMs?: number;
}

export type RelayTarget = 'other' | string;

export interface RelaySendClipboardAction {
  type: 'sendClipboard';
  to: RelayTarget;
  toName?: string;
}
export interface RelaySendFilesAction {
  type: 'sendFiles';
  to: RelayTarget;
  toName?: string;
}
export type RelayAction = RelaySendClipboardAction | RelaySendFilesAction;

export type RelayOutcome = { ok: true; message?: string; id?: string } | { ok: false; message: string; reason?: XferReason };

export interface PeerView {
  id: string;
  name: string;
}

export type TransferState = 'waiting' | 'active' | 'paused' | 'checking' | 'done' | 'failed' | 'cancelled';

export interface TransferView {
  id: string;
  direction: 'send' | 'receive';
  purpose: 'files' | 'clipboard';
  peer: PeerView;
  /** "report.pdf", "Photos (3 files)", "Clipboard (text)". Never clipboard contents. */
  name: string;
  files: number;
  total: number;
  /** Bytes the receiver holds. */
  done: number;
  state: TransferState;
  status: string;
  /** "Show in Finder/Explorer" is possible. */
  canReveal: boolean;
  startedAt: string;
}

export interface RelayService {
  attach(link: RelayLink): void;
  detach(link: RelayLink): void;
  onMessage(link: RelayLink, message: RelayInMessage): void;
  /** A binary MDX1 frame from a relay link. Anything not for an active incoming transfer is dropped. */
  onBinary(link: RelayLink, frame: Buffer): void;
  /** A key press (`link`: the phone that pressed it). */
  runAction(action: RelayAction, link?: RelayLink): Promise<RelayOutcome>;
  /** The window: send these local files/folders. */
  sendPaths(paths: readonly string[], to: RelayTarget): Promise<RelayOutcome>;
  /** Send this computer's clipboard (`requestId`: answering a phone's clipRequest). */
  sendClipboard(to: RelayTarget, link?: RelayLink, requestId?: string): Promise<RelayOutcome>;
  /** The other computers reachable through connected phones right now. */
  peers(): PeerView[];
  transfers(): TransferView[];
  cancel(id: string): boolean;
  /** The local path to show in Finder/Explorer for a transfer, if any. */
  revealPath(id: string): string | undefined;
  subscribe(listener: () => void): () => void;
  /** Startup: deletes partial data older than 24 h in the download folder. */
  cleanup(): Promise<number>;
  close(): void;
}

const MAX_KEPT_FINISHED = 50;
const NO_PEERS = 'No other computer is connected to your phone. Connect the phone to both computers first.';
const SEVERAL_PEERS = 'Your phone is connected to several computers: choose which one in the key’s settings.';

export function createRelayService(options: RelayServiceOptions): RelayService {
  const fs = options.fs ?? nodeRelayFs;
  const setTimer = options.setTimer ?? realSetTimer;
  const now = options.now ?? (() => new Date());
  const randomId = options.randomId ?? (() => randomUUID());
  const { logger, platform } = options;

  const links = new Set<RelayLink>();
  const peersByLink = new Map<RelayLink, WirePeer[]>();
  const senders = new Map<string, { sender: Sender; startedAt: Date }>();
  const receivers = new Map<string, { receiver: Receiver; startedAt: Date }>();
  /** Offers being checked (async), so a duplicate offer can't start a second receiver. */
  const pendingOffers = new Set<string>();
  const listeners = new Set<() => void>();
  let closed = false;

  const changed = (): void => {
    for (const listener of [...listeners]) {
      try {
        listener();
      } catch (error) {
        logger.warn(`Relay listener failed: ${(error as Error).message}`);
      }
    }
  };

  const terminalSender = (s: Sender): boolean => ['done', 'failed', 'cancelled'].includes(s.state());
  const terminalReceiver = (r: Receiver): boolean => ['done', 'failed', 'cancelled'].includes(r.state());

  /** Keeps the newest finished transfers only. */
  const prune = (): void => {
    const finished = [
      ...[...senders].filter(([, e]) => terminalSender(e.sender)).map(([id, e]) => ({ id, at: e.startedAt, map: senders as Map<string, unknown> })),
      ...[...receivers].filter(([, e]) => terminalReceiver(e.receiver)).map(([id, e]) => ({ id, at: e.startedAt, map: receivers as Map<string, unknown> })),
    ].sort((a, b) => b.at.getTime() - a.at.getTime());
    for (const entry of finished.slice(MAX_KEPT_FINISHED)) entry.map.delete(entry.id);
  };

  // ---- peers ----

  const allPeers = (): Array<{ peer: WirePeer; link: RelayLink }> => {
    const out = new Map<string, { peer: WirePeer; link: RelayLink }>();
    for (const [link, peers] of peersByLink) for (const peer of peers) if (peer.id !== options.selfId.toLowerCase()) out.set(peer.id, { peer, link });
    return [...out.values()];
  };

  type Resolved = { ok: true; peer: WirePeer; link: RelayLink } | { ok: false; message: string };

  const resolveTarget = (to: RelayTarget, via?: RelayLink, allowUnlisted = false): Resolved => {
    const candidates = via ? (peersByLink.get(via) ?? []).filter((p) => p.id !== options.selfId.toLowerCase()).map((peer) => ({ peer, link: via })) : allPeers();
    if (to === 'other') {
      if (candidates.length === 1) return { ok: true, ...candidates[0]! };
      return { ok: false, message: candidates.length === 0 ? NO_PEERS : SEVERAL_PEERS };
    }
    const id = to.toLowerCase();
    if (id === options.selfId.toLowerCase()) return { ok: false, message: 'That is this computer.' };
    const found = candidates.find((c) => c.peer.id === id);
    if (found) return { ok: true, ...found };
    // A phone's own clipRequest names a computer it is connected to, even if its peers list lags.
    if (allowUnlisted && via) return { ok: true, peer: { id, name: 'Other computer' }, link: via };
    return { ok: false, message: 'That computer is not connected to your phone right now.' };
  };

  // ---- sending ----

  const startSender = (sender: Sender): void => {
    senders.set(sender.id, { sender, startedAt: now() });
    prune();
    sender.start();
  };

  const senderOptions = { setTimer, onChange: changed, logger, ...(options.windowBytes ? { windowBytes: options.windowBytes } : {}), ...(options.chunkBytes ? { chunkBytes: options.chunkBytes } : {}), ...(options.resumeWindowMs ? { resumeWindowMs: options.resumeWindowMs } : {}) };

  const sendClipboard = async (to: RelayTarget, via?: RelayLink, requestId?: string): Promise<RelayOutcome> => {
    const no = (reason: XferReason, message: string): RelayOutcome => {
      // A phone's clipRequest gets a cancel it can match by requestId.
      if (requestId !== undefined && via) via.send({ type: 'xferCancel', id: randomId(), reason, requestId });
      return { ok: false, message, reason };
    };
    const target = resolveTarget(to, via, requestId !== undefined);
    if (!target.ok) return no('PEER_GONE', target.message);
    if (!options.clipboard) return no('UNSUPPORTED', 'This computer cannot read its clipboard.');
    let content;
    try {
      content = await options.clipboard.read();
    } catch (error) {
      logger.warn(`Could not read the clipboard: ${(error as Error).message}`);
      return no('ERROR', 'Could not read the clipboard.');
    }
    if (content.kind === 'empty') return no('EMPTY_CLIPBOARD', 'The clipboard is empty.');
    if (content.kind === 'unsupported') return no('UNSUPPORTED', 'Only text can be sent from the clipboard here; images need the MobiDeck app.');
    const data = content.kind === 'text' ? Buffer.from(content.text, 'utf8') : content.png;
    if (data.length > (content.kind === 'text' ? MAX_CLIP_TEXT_BYTES : MAX_CLIP_IMAGE_BYTES)) {
      return no('TOO_LARGE', content.kind === 'text' ? 'The copied text is larger than 16 MB.' : 'The copied image is larger than 64 MB.');
    }
    const sender = createSender({
      ...senderOptions,
      id: randomId(),
      to: target.peer,
      purpose: 'clipboard',
      sources: [bufferSource(content.kind === 'text' ? CLIP_TEXT_NAME : CLIP_IMAGE_NAME, data)],
      clip: { kind: content.kind },
      ...(requestId !== undefined ? { requestId } : {}),
      link: target.link,
    });
    startSender(sender);
    logger.info(`Sending the clipboard (${content.kind}) to ${target.peer.name}.`);
    return { ok: true, message: `Sending the clipboard to ${target.peer.name}`, id: sender.id };
  };

  const sendPaths = async (paths: readonly string[], to: RelayTarget, via?: RelayLink): Promise<RelayOutcome> => {
    const target = resolveTarget(to, via);
    if (!target.ok) return { ok: false, message: target.message };
    const collected = await collectFiles(fs, paths);
    for (const warning of collected.warnings) logger.warn(warning);
    if (!collected.ok) return { ok: false, message: collected.message };
    // The target may have gone while we were reading folders.
    const still = resolveTarget(target.peer.id, via ?? target.link);
    if (!still.ok) return { ok: false, message: still.message };
    const sender = createSender({
      ...senderOptions,
      id: randomId(),
      to: still.peer,
      purpose: 'files',
      sources: collected.files.map((f) => fileSource(fs, f.localPath, f.path, f.size)),
      link: still.link,
    });
    startSender(sender);
    logger.info(`Sending ${collected.files.length === 1 ? '1 file' : `${collected.files.length} files`} to ${still.peer.name}.`);
    const skipped = collected.warnings.length;
    return { ok: true, message: `Sending to ${still.peer.name}${skipped > 0 ? ` (${skipped} skipped)` : ''}`, id: sender.id };
  };

  // ---- receiving ----

  const handleOffer = async (link: RelayLink, offer: XferOfferIn): Promise<void> => {
    const existing = receivers.get(offer.id);
    if (existing) {
      const r = existing.receiver;
      if (!r.sameOffer(offer)) return link.send({ type: 'xferCancel', id: offer.id, reason: 'ERROR' });
      // A resume, or a re-offer after we already finished: answer with the outcome again.
      if (r.state() === 'done') return link.send({ type: 'xferDone', id: offer.id, ok: true, saved: r.saved() ?? '' });
      if (r.state() === 'failed' || r.state() === 'cancelled') return link.send({ type: 'xferCancel', id: offer.id, reason: r.reason() ?? 'ERROR' });
      r.reoffer(link);
      return;
    }
    if (pendingOffers.has(offer.id)) return;
    if (senders.has(offer.id)) return link.send({ type: 'xferCancel', id: offer.id, reason: 'ERROR' });
    pendingOffers.add(offer.id);
    try {
      const settings = options.settings();
      const verdict = await checkIncomingOffer(offer, { settings, fs, ...(options.clipboard ? { clipboard: options.clipboard } : {}) });
      if (closed) return;
      if (!verdict.ok) {
        logger.warn(`Refused a transfer from ${offer.from.name}: ${verdict.message}.`);
        link.send({ type: 'xferCancel', id: offer.id, reason: verdict.reason });
        return;
      }
      const receiver = createReceiver({
        offer,
        link,
        fs,
        downloadDir: settings.downloadDir,
        platform,
        ...(options.clipboard ? { clipboard: options.clipboard } : {}),
        ...(options.notify ? { notify: options.notify } : {}),
        now,
        setTimer,
        onChange: changed,
        logger,
        ...(options.progressEveryBytes ? { progressEveryBytes: options.progressEveryBytes } : {}),
        ...(options.resumeWindowMs ? { resumeWindowMs: options.resumeWindowMs } : {}),
      });
      receivers.set(offer.id, { receiver, startedAt: now() });
      prune();
      try {
        await receiver.begin();
      } catch (error) {
        logger.warn(`Cannot start receiving from ${offer.from.name}: ${(error as Error).message}`);
        receiver.cancel();
        link.send({ type: 'xferCancel', id: offer.id, reason: 'ERROR' });
      }
    } finally {
      pendingOffers.delete(offer.id);
      changed();
    }
  };

  // ---- views ----

  const displayName = (purpose: 'files' | 'clipboard', paths: readonly string[], clipKind?: string): string => {
    if (purpose === 'clipboard') return clipKind === 'image' ? 'Clipboard (image)' : 'Clipboard (text)';
    if (paths.length === 1) return paths[0]!.split('/').pop() ?? paths[0]!;
    const tops = new Set(paths.map((p) => p.split('/')[0]));
    const top = tops.size === 1 && paths.every((p) => p.includes('/')) ? [...tops][0] : undefined;
    return top ? `${top} (${paths.length} files)` : `${paths.length} files`;
  };

  const senderView = (sender: Sender, startedAt: Date): TransferView => {
    const s = sender.state();
    const state: TransferState = s === 'offered' ? 'waiting' : s === 'sending' ? 'active' : s === 'finishing' ? 'checking' : s;
    return {
      id: sender.id,
      direction: 'send',
      purpose: sender.purpose,
      peer: { id: sender.to.id, name: sender.to.name },
      name: displayName(sender.purpose, sender.sources.map((x) => x.path), sender.sources[0]?.path === CLIP_IMAGE_NAME ? 'image' : 'text'),
      files: sender.sources.length,
      total: sender.total,
      done: sender.received(),
      state,
      status: senderStatus(sender),
      canReveal: sender.sources[0]?.localPath !== undefined,
      startedAt: startedAt.toISOString(),
    };
  };

  const receiverView = (receiver: Receiver, startedAt: Date): TransferView => {
    const s = receiver.state();
    const state: TransferState = s === 'preparing' ? 'waiting' : s === 'receiving' ? 'active' : s === 'verifying' ? 'checking' : s;
    return {
      id: receiver.id,
      direction: 'receive',
      purpose: receiver.purpose,
      peer: { id: receiver.from.id, name: receiver.from.name },
      name: s === 'done' && receiver.purpose === 'files' ? (receiver.saved() ?? '') : displayName(receiver.purpose, receiver.files.map((f) => f.path), receiver.files[0]?.path === CLIP_IMAGE_NAME ? 'image' : 'text'),
      files: receiver.files.length,
      total: receiver.total,
      done: receiver.received(),
      state,
      status: receiverStatus(receiver),
      canReveal: receiver.savedPath() !== undefined,
      startedAt: startedAt.toISOString(),
    };
  };

  return {
    attach(link) {
      links.add(link);
    },

    detach(link) {
      links.delete(link);
      const hadPeers = peersByLink.delete(link);
      for (const { sender } of senders.values()) sender.linkLost(link);
      for (const { receiver } of receivers.values()) receiver.linkLost(link);
      if (hadPeers) changed();
    },

    onMessage(link, message) {
      if (closed || !links.has(link)) return;
      switch (message.type) {
        case 'peers':
          peersByLink.set(link, message.peers);
          changed();
          return;
        case 'clipRequest':
          void sendClipboard(message.to, link, message.requestId).then((outcome) => {
            if (!outcome.ok) logger.warn(`Clipboard request from the phone: ${outcome.message}`);
          });
          return;
        case 'xferOffer':
          void handleOffer(link, message).catch((error: unknown) => logger.error(`Relay offer failed: ${(error as Error).message}`));
          return;
        case 'xferAccept': {
          const entry = senders.get(message.id);
          if (!entry) return link.send({ type: 'xferCancel', id: message.id, reason: 'ERROR' });
          entry.sender.onAccept(link, message.resume);
          return;
        }
        case 'xferProgress':
          senders.get(message.id)?.sender.onProgress(link, message.received);
          return;
        case 'xferEnd':
          receivers.get(message.id)?.receiver.onEnd(link, message.sha256);
          return;
        case 'xferDone': {
          const sender = senders.get(message.id)?.sender;
          if (!sender) return;
          sender.onDone(message.ok, message.ok ? message.saved : message.reason);
          if (message.ok) logger.info(`${sender.purpose === 'clipboard' ? 'The clipboard' : 'Files'} arrived on ${sender.to.name}.`);
          else logger.warn(`Sending to ${sender.to.name} failed: ${describeReason(message.reason)}.`);
          return;
        }
        case 'xferCancel':
          senders.get(message.id)?.sender.onCancel(message.reason);
          receivers.get(message.id)?.receiver.onCancel(message.reason);
          return;
      }
    },

    onBinary(link, frame) {
      if (closed || !links.has(link)) return;
      const decoded = decodeChunk(frame);
      if (!decoded.ok) {
        const receiver = decoded.id ? receivers.get(decoded.id)?.receiver : undefined;
        if (receiver && !terminalReceiver(receiver)) {
          logger.warn(`Transfer ${decoded.id}: ${decoded.reason}.`);
          receiver.cancel(); // tells the sender (ERROR is implied by a broken frame)
        }
        return;
      }
      const receiver = receivers.get(decoded.chunk.id)?.receiver;
      if (!receiver || terminalReceiver(receiver)) return; // not an active transfer: dropped
      receiver.onChunk(link, decoded.chunk);
    },

    async runAction(action, link) {
      if (action.type === 'sendClipboard') return sendClipboard(action.to, link);
      if (!options.pickFiles) return { ok: false, message: 'Sending files needs the MobiDeck app on this computer.' };
      const target = resolveTarget(action.to, link);
      if (!target.ok) return { ok: false, message: target.message };
      const pick = options.pickFiles;
      // The press answers right away; the picker stays open as long as the user needs.
      void (async () => {
        try {
          const paths = await pick();
          if (!paths || paths.length === 0) return;
          const outcome = await sendPaths(paths, target.peer.id, link && links.has(link) ? link : undefined);
          if (!outcome.ok) {
            logger.warn(`Send files: ${outcome.message}`);
            options.notify?.({ title: 'MobiDeck', body: `Could not send: ${outcome.message}` });
          }
        } catch (error) {
          logger.error(`Send files failed: ${(error as Error).message}`);
        }
      })();
      return { ok: true, message: `Choose what to send to ${target.peer.name} on the computer` };
    },

    sendPaths: (paths, to) => sendPaths(paths, to),
    sendClipboard: (to, link, requestId) => sendClipboard(to, link, requestId),

    peers: () => allPeers().map(({ peer }) => ({ id: peer.id, name: peer.name })),

    transfers() {
      const list = [
        ...[...senders.values()].map((e) => ({ at: e.startedAt, view: senderView(e.sender, e.startedAt) })),
        ...[...receivers.values()].map((e) => ({ at: e.startedAt, view: receiverView(e.receiver, e.startedAt) })),
      ];
      return list.sort((a, b) => b.at.getTime() - a.at.getTime()).map((e) => e.view);
    },

    cancel(id) {
      const sender = senders.get(id)?.sender;
      if (sender && !terminalSender(sender)) {
        sender.cancel();
        return true;
      }
      const receiver = receivers.get(id)?.receiver;
      if (receiver && !terminalReceiver(receiver)) {
        receiver.cancel();
        return true;
      }
      return false;
    },

    revealPath(id) {
      const sender = senders.get(id)?.sender;
      if (sender) return sender.sources[0]?.localPath;
      return receivers.get(id)?.receiver.savedPath();
    },

    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },

    async cleanup() {
      try {
        const removed = await cleanupPartials(fs, options.settings().downloadDir, now().getTime());
        if (removed > 0) logger.info(`Deleted ${removed} unfinished transfer${removed === 1 ? '' : 's'} older than 24 hours.`);
        return removed;
      } catch (error) {
        logger.warn(`Could not clean up unfinished transfers: ${(error as Error).message}`);
        return 0;
      }
    },

    close() {
      closed = true;
      for (const { sender } of senders.values()) sender.dispose();
      for (const { receiver } of receivers.values()) receiver.dispose();
      listeners.clear();
      links.clear();
      peersByLink.clear();
    },
  };
}
