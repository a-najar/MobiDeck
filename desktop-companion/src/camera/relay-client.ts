// v1.5 camera: the companion's side of the loopback link to the macOS Camera Extension.
//
// The EXTENSION is the server (127.0.0.1:7719); the companion only ever connects as a client and
// never listens on that port. While running it reconnects forever with back-off 1 s → 10 s, so the
// extension can be installed, enabled or restarted at any time. Frames are forwarded byte-for-byte
// (never re-encoded) and dropped when the socket is backed up, so a slow consumer costs frames,
// not memory.

import { createConnection } from 'node:net';
import type { Socket } from 'node:net';
import type { Logger } from '../server.ts';
import { NO_CAMERA_DEMAND } from '../protocol.ts';
import type { CameraDemand } from '../protocol.ts';
import {
  RELAY_PROTOCOL_VERSION,
  RelayFrameType,
  RelayFramingError,
  createRelayDecoder,
  encodeControl,
  parseDemand,
  relayHeader,
} from './relay-framing.ts';

export const DEFAULT_CAMERA_RELAY_PORT = 7719;
export const CAMERA_RELAY_HOST = '127.0.0.1';
export const MIN_RECONNECT_MS = 1_000;
export const MAX_RECONNECT_MS = 10_000;
/** Bytes allowed to sit in the socket's write queue before frames are dropped (~2 large frames). */
export const MAX_QUEUED_RELAY_BYTES = 2 * 1024 * 1024;

/** The timer functions the relay uses; tests inject a fake clock. */
export interface RelayTimers {
  setTimeout(callback: () => void, ms: number): unknown;
  clearTimeout(handle: unknown): void;
}

const realTimers: RelayTimers = {
  setTimeout: (callback, ms) => {
    const handle = setTimeout(callback, ms);
    handle.unref(); // a pending reconnect must never keep the process alive
    return handle;
  },
  clearTimeout: (handle) => clearTimeout(handle as NodeJS.Timeout),
};

export interface CameraRelayOptions {
  logger: Logger;
  /** Default 7719. Tests use a fake extension on an ephemeral port. */
  port?: number;
  /** Who to connect to; defaults to a TCP connection to 127.0.0.1:port. */
  connect?: (port: number, host: string) => Socket;
  timers?: RelayTimers;
  minReconnectMs?: number;
  maxReconnectMs?: number;
}

export interface CameraRelayClient {
  /** True while a connection to the extension is open (after the hello was written). */
  readonly connected: boolean;
  /** The extension's latest demand; `want: false` while disconnected. */
  demand(): CameraDemand;
  /** Fires when `connected` or `demand()` changes. */
  subscribe(listener: () => void): () => void;
  /** Tells the extension which phone is streaming (null: none). Re-sent after every reconnect. */
  setSource(name: string | null): void;
  /** Forwards one JPEG as-is. False when not connected or the socket is backed up (frame dropped). */
  sendFrame(jpeg: Buffer): boolean;
  /** Starts connecting (idempotent). */
  start(): void;
  /** Disconnects and stops reconnecting. */
  close(): void;
}

/** MOBIDECK_CAMERA_PORT overrides 7719 (development runs point it at a fake extension). */
export function cameraRelayPortFromEnv(env: NodeJS.ProcessEnv = process.env): number {
  const raw = env['MOBIDECK_CAMERA_PORT'];
  const port = raw === undefined ? DEFAULT_CAMERA_RELAY_PORT : Number(raw);
  return Number.isInteger(port) && port >= 1 && port <= 65535 ? port : DEFAULT_CAMERA_RELAY_PORT;
}

/** 1 s, 2 s, 4 s, 8 s, 10 s, 10 s … */
export function reconnectDelayMs(failures: number, minMs = MIN_RECONNECT_MS, maxMs = MAX_RECONNECT_MS): number {
  return Math.min(maxMs, minMs * 2 ** Math.min(failures, 16));
}

const sameDemand = (a: CameraDemand, b: CameraDemand): boolean =>
  a.want === b.want && a.width === b.width && a.height === b.height && a.fps === b.fps;

export function createCameraRelay(options: CameraRelayOptions): CameraRelayClient {
  const { logger } = options;
  const port = options.port ?? DEFAULT_CAMERA_RELAY_PORT;
  const connect = options.connect ?? ((p: number, host: string) => createConnection({ port: p, host }));
  const timers = options.timers ?? realTimers;
  const minMs = options.minReconnectMs ?? MIN_RECONNECT_MS;
  const maxMs = options.maxReconnectMs ?? MAX_RECONNECT_MS;
  const listeners = new Set<() => void>();

  let socket: Socket | undefined;
  let connected = false;
  let demand: CameraDemand = { ...NO_CAMERA_DEMAND };
  let source: string | null = null;
  let failures = 0;
  let retryTimer: unknown;
  let running = false;
  let everConnected = false;

  const emit = (): void => {
    for (const listener of [...listeners]) listener();
  };

  const setState = (nextConnected: boolean, nextDemand: CameraDemand): void => {
    if (nextConnected === connected && sameDemand(nextDemand, demand)) return;
    connected = nextConnected;
    demand = nextDemand;
    emit();
  };

  const write = (target: Socket, data: Buffer): void => {
    if (!target.destroyed) target.write(data);
  };

  const scheduleReconnect = (): void => {
    if (!running || retryTimer !== undefined) return;
    const delay = reconnectDelayMs(failures, minMs, maxMs);
    failures++;
    retryTimer = timers.setTimeout(() => {
      retryTimer = undefined;
      attempt();
    }, delay);
  };

  const attempt = (): void => {
    if (!running || socket) return;
    const current = connect(port, CAMERA_RELAY_HOST);
    socket = current;
    const decoder = createRelayDecoder();
    current.setNoDelay?.(true);

    current.on('connect', () => {
      if (socket !== current) return;
      failures = 0;
      write(current, encodeControl({ hello: 'mobideck', v: RELAY_PROTOCOL_VERSION }));
      write(current, encodeControl({ source }));
      everConnected = true;
      logger.info(`Webcam: connected to the MobiDeck camera extension (127.0.0.1:${port}).`);
      setState(true, demand);
    });
    current.on('data', (chunk: Buffer) => {
      if (socket !== current) return;
      let frames;
      try {
        frames = decoder.push(chunk);
      } catch (error) {
        if (!(error instanceof RelayFramingError)) throw error;
        logger.warn(`Webcam: ${error.message}; closing the extension connection.`);
        current.destroy();
        return;
      }
      for (const frame of frames) {
        if (frame.type !== RelayFrameType.DEMAND) continue; // unknown types are ignored (forward-compatible)
        const next = parseDemand(frame.payload, NO_CAMERA_DEMAND);
        if (next) setState(connected, next);
        else logger.warn('Webcam: ignored a malformed demand message from the camera extension.');
      }
    });
    // 'error' is always followed by 'close'; failures to connect are routine (extension not running).
    current.on('error', () => undefined);
    current.on('close', () => {
      if (socket !== current) return;
      socket = undefined;
      if (connected) logger.info('Webcam: the camera extension disconnected; retrying in the background.');
      setState(false, { ...NO_CAMERA_DEMAND });
      scheduleReconnect();
    });
  };

  return {
    get connected() {
      return connected;
    },
    demand: () => ({ ...demand }),
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    setSource(name) {
      if (name === source) return;
      source = name;
      if (connected && socket) write(socket, encodeControl({ source }));
    },
    sendFrame(jpeg) {
      const target = socket;
      if (!connected || !target || target.destroyed) return false;
      if (target.writableLength + jpeg.length > MAX_QUEUED_RELAY_BYTES) return false;
      target.cork();
      target.write(relayHeader(RelayFrameType.JPEG, jpeg.length));
      target.write(jpeg);
      target.uncork();
      return true;
    },
    start() {
      if (running) return;
      running = true;
      attempt();
    },
    close() {
      running = false;
      if (retryTimer !== undefined) timers.clearTimeout(retryTimer);
      retryTimer = undefined;
      const current = socket;
      socket = undefined;
      current?.destroy();
      if (everConnected && connected) logger.info('Webcam: closed the camera extension connection.');
      setState(false, { ...NO_CAMERA_DEMAND });
      listeners.clear();
    },
  };
}
