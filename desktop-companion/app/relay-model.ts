// v1.6 relay in the desktop window: the "Send to another computer" card and the "Receive"
// section. PURE (no Electron or DOM imports) so it is unit-tested; its types are shared with the
// sandboxed renderer (type-only imports are erased). Every IPC argument is checked here.

import { isAbsolute } from 'node:path';
import type { PeerView, TransferView } from '../src/relay/service.ts';
import type { MachineSettings } from '../src/settings.ts';
import { DEFAULT_RELAY_SETTINGS, isValidDownloadDir } from '../src/settings.ts';

export type { PeerView, TransferView } from '../src/relay/service.ts';

export interface RelayReceiveView {
  receiveFiles: boolean;
  receiveClipboard: boolean;
  downloadDir: string;
}

export interface RelayView {
  peers: PeerView[];
  transfers: TransferRow[];
  receive: RelayReceiveView;
  /** Why sending is not possible right now (no peers), or undefined. */
  sendBlocked?: string;
}

/** One line of the transfers list, ready to show. */
export interface TransferRow {
  id: string;
  direction: 'send' | 'receive';
  /** "To Gaming PC" / "From MacBook". */
  peer: string;
  name: string;
  size: string;
  /** 0..100 */
  percent: number;
  status: string;
  active: boolean;
  canCancel: boolean;
  canReveal: boolean;
  tone: 'ok' | 'idle' | 'error';
}

export type RelayResult = { ok: true; message?: string } | { ok: false; message: string };

/** What the renderer gets as `window.mobideckRelay` (preload.cts). */
export interface RelayApi {
  get(): Promise<RelayView | undefined>;
  onChange(listener: (view: RelayView | undefined) => void): () => void;
  /** Sends dropped files/folders (paths from the preload's webUtils) to a peer id or "other". */
  sendPaths(paths: string[], to: string): Promise<RelayResult>;
  /** Opens the native picker in main, then sends. */
  pickAndSend(to: string): Promise<RelayResult>;
  sendClipboard(to: string): Promise<RelayResult>;
  cancel(id: string): Promise<boolean>;
  reveal(id: string): Promise<boolean>;
  setReceive(next: { receiveFiles: boolean; receiveClipboard: boolean }): Promise<RelayView | undefined>;
  /** Opens a folder picker in main and stores the choice. */
  changeDownloadDir(): Promise<RelayView | undefined>;
  /** The local path of a dropped File (Electron's webUtils; empty when it has none). */
  pathForFile(file: File): string;
}

export const MAX_DROPPED_PATHS = 200;
export const MAX_DROPPED_PATH_LENGTH = 4096;
const TARGET_RE = /^(other|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$/;
const TRANSFER_ID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
// eslint-disable-next-line no-control-regex
const CONTROL = /[\u0000-\u001f\u007f]/;

export function isRelayTarget(value: unknown): value is string {
  return typeof value === 'string' && TARGET_RE.test(value);
}

export function isTransferId(value: unknown): value is string {
  return typeof value === 'string' && TRANSFER_ID_RE.test(value);
}

/** Dropped paths from the window: absolute, no control characters, a bounded list. */
export function parseDroppedPaths(value: unknown): string[] | undefined {
  if (!Array.isArray(value) || value.length === 0 || value.length > MAX_DROPPED_PATHS) return undefined;
  const out: string[] = [];
  for (const item of value) {
    if (typeof item !== 'string' || item.length === 0 || item.length > MAX_DROPPED_PATH_LENGTH || CONTROL.test(item) || !isAbsolute(item)) return undefined;
    if (!out.includes(item)) out.push(item);
  }
  return out;
}

export function parseReceiveInput(value: unknown): { receiveFiles: boolean; receiveClipboard: boolean } | undefined {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return undefined;
  const raw = value as Record<string, unknown>;
  if (typeof raw['receiveFiles'] !== 'boolean' || typeof raw['receiveClipboard'] !== 'boolean') return undefined;
  return { receiveFiles: raw['receiveFiles'], receiveClipboard: raw['receiveClipboard'] };
}

/** Machine settings with new receive switches and/or download folder (other fields kept). */
export function withRelaySettings(current: MachineSettings, next: { receiveFiles?: boolean; receiveClipboard?: boolean; downloadDir?: string }): MachineSettings {
  const relay = { ...DEFAULT_RELAY_SETTINGS, ...current.relay };
  if (next.receiveFiles !== undefined) relay.receiveFiles = next.receiveFiles;
  if (next.receiveClipboard !== undefined) relay.receiveClipboard = next.receiveClipboard;
  if (next.downloadDir !== undefined) {
    if (!isValidDownloadDir(next.downloadDir)) throw new Error('not a valid download folder');
    relay.downloadDir = next.downloadDir;
  }
  return { ...structuredClone(current), relay };
}

export function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB'];
  let value = bytes / 1024;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit++;
  }
  return `${value >= 100 ? Math.round(value) : value.toFixed(1)} ${units[unit]}`;
}

export function transferRow(view: TransferView): TransferRow {
  const active = view.state === 'waiting' || view.state === 'active' || view.state === 'paused' || view.state === 'checking';
  const percent = view.total === 0 ? (view.state === 'done' ? 100 : 0) : Math.min(100, Math.floor((view.done / view.total) * 100));
  return {
    id: view.id,
    direction: view.direction,
    peer: `${view.direction === 'send' ? 'To' : 'From'} ${view.peer.name}`,
    name: view.name,
    size: view.files > 1 ? `${formatBytes(view.total)} · ${view.files} files` : formatBytes(view.total),
    percent,
    status: active && view.state === 'active' ? `${view.status} · ${percent}%` : view.status,
    active,
    canCancel: active,
    canReveal: view.canReveal && view.purpose === 'files',
    tone: view.state === 'done' ? 'ok' : view.state === 'failed' ? 'error' : 'idle',
  };
}

export function relayView(peers: PeerView[], transfers: TransferView[], receive: RelayReceiveView): RelayView {
  return {
    peers,
    transfers: transfers.map(transferRow),
    receive,
    ...(peers.length === 0 ? { sendBlocked: 'Connect your phone to this computer and another one first: open MobiDeck on the phone and add the other computer with “+”.' } : {}),
  };
}
