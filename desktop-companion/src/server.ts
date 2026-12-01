// WebSocket server: wires protocol parsing, pairing, the current profile and the executor.
// All OS side effects go through the injected CommandExecutor, so tests never touch the OS.

import { WebSocketServer, WebSocket } from 'ws';
import type { RawData } from 'ws';
import type { AddressInfo } from 'node:net';
import {
  CloseCodes,
  ErrorCodes,
  HANDSHAKE_TIMEOUT_MS,
  MAX_FRAME_BYTES,
  MAX_IMAGE_REQUESTS_PER_SECOND,
  MAX_PRESSES_PER_SECOND,
  MAX_SLIDES_PER_SECOND,
  PROTOCOL_VERSION,
  clampResultMessage,
  parseClientMessage,
} from './protocol.ts';
import type { ErrorCode, GetImageMessage, HelloMessage, PairMessage, PressMessage, ServerMessage, SlideMessage, WireProfile } from './protocol.ts';
import { findKey, toWireProfile } from './config.ts';
import type { ProfileConfig } from './config.ts';
import type { PairingService } from './pairing.ts';
import type { ServerIdentity } from './server-identity.ts';
import type { Platform } from './actions/types.ts';
import { buildCommands } from './actions/build-commands.ts';
import type { CommandExecutor } from './actions/executor.ts';
import { NO_IMAGES } from './images/resolver.ts';
import type { ProfileImages } from './images/resolver.ts';
import { IMAGE_MIME } from './images/png.ts';
import { createSlidingWindowLimiter } from './rate-limit.ts';
import type { RateLimiter } from './rate-limit.ts';
import type { Action } from './actions/types.ts';
import type { StripService } from './strip/service.ts';
import { FN_PREFIX, STRIP_PREFIX } from './strip/builtins.ts';

export interface Logger {
  info(message: string): void;
  warn(message: string): void;
  error(message: string): void;
}

export interface ServerOptions {
  port: number;
  host?: string;
  identity: ServerIdentity;
  pairing: PairingService;
  config: ProfileConfig;
  platform: Platform;
  executor: CommandExecutor;
  logger: Logger;
  /** Images for `config` (v1.1); defaults to none. */
  images?: ProfileImages;
  handshakeTimeoutMs?: number;
  events?: ServerEvents;
  /** v1.2 Touch strip. Without it the server never sends `strip` (and so never gets `slide`). */
  strip?: StripService;
}

export interface ConnectedDevice {
  deviceId: string;
  deviceName: string;
}

/** Optional observers, e.g. for the desktop app's window. Never called with secrets. */
export interface ServerEvents {
  devicePaired?(device: ConnectedDevice): void;
  /** The set of authenticated connections changed. */
  connectionsChanged?(devices: ConnectedDevice[]): void;
  keyFailed?(failure: { keyId: string; message: string; accessibilityBlocked: boolean }): void;
}

export interface CompanionServer {
  readonly port: number;
  /** Swaps the profile (and its images) and pushes the layout (then the strip) if what phones see changed. */
  updateConfig(config: ProfileConfig, images?: ProfileImages): void;
  connectedDevices(): ConnectedDevice[];
  /** Closes the device's connections with PAIRING_REQUIRED (used right after revoking it). */
  disconnectDevice(deviceId: string): void;
  close(): Promise<void>;
}

interface Session {
  ws: WebSocket;
  device?: { deviceId: string; deviceName: string; tokenHash: string };
  limiter: RateLimiter;
  imageLimiter: RateLimiter;
  slideLimiter: RateLimiter;
  closing: boolean;
}

export function startServer(options: ServerOptions): Promise<CompanionServer> {
  const { identity, pairing, executor, logger, platform, strip } = options;
  const events = options.events ?? {};
  let config = options.config;
  let images = options.images ?? NO_IMAGES;
  let wireProfile: WireProfile = toWireProfile(config, images.byKey, platform);
  let wireJson = JSON.stringify(wireProfile);
  const sessions = new Set<Session>();
  strip?.setProfile(config.touchStrip, images);

  const connectedDevices = (): ConnectedDevice[] =>
    [...sessions].filter((s) => s.device && !s.closing).map((s) => ({ deviceId: s.device!.deviceId, deviceName: s.device!.deviceName }));
  const notifyConnections = (): void => {
    const devices = connectedDevices();
    // The strip's watchers (frontmost app, volume) only run while a phone is connected.
    strip?.hold('phones', devices.length > 0);
    events.connectionsChanged?.(devices);
  };

  const wss = new WebSocketServer({
    port: options.port,
    host: options.host,
    path: '/',
    // ws closes the connection with 1009 when a frame exceeds this, as the spec requires.
    maxPayload: MAX_FRAME_BYTES,
  });

  const send = (session: Session, message: ServerMessage): void => {
    if (session.ws.readyState === WebSocket.OPEN) session.ws.send(JSON.stringify(message));
  };

  const sendError = (session: Session, code: ErrorCode, message: string): void => {
    send(session, { type: 'error', code, message });
  };

  const fail = (session: Session, code: ErrorCode, message: string, closeCode: number): void => {
    sendError(session, code, message);
    const wasAuthenticated = session.device !== undefined && !session.closing;
    session.closing = true;
    session.ws.close(closeCode, code);
    if (wasAuthenticated) notifyConnections();
  };

  const sendLayout = (session: Session): void => {
    send(session, { type: 'layout', profile: wireProfile });
  };

  const authenticatedSessions = (): Session[] => [...sessions].filter((s) => s.device && !s.closing);

  /** layout, then (v1.2) the current strip. */
  const sendInitialState = (session: Session): void => {
    sendLayout(session);
    if (strip) send(session, strip.current());
  };

  const unsubscribeStrip = strip?.subscribe({
    strip: (message) => {
      for (const session of authenticatedSessions()) send(session, message);
    },
    sliderValue: (id, value) => {
      for (const session of authenticatedSessions()) send(session, { type: 'sliderValue', id, value });
    },
  });

  const handleHello = (session: Session, msg: HelloMessage): void => {
    const device = pairing.authenticate(msg.deviceId, msg.deviceName, msg.token);
    if (!device) {
      logger.warn(`Rejected hello from unpaired or revoked device ${msg.deviceId}`);
      return fail(session, ErrorCodes.PAIRING_REQUIRED, 'This phone is not paired with this computer. Pair again with the code.', CloseCodes.PAIRING_REQUIRED);
    }
    authenticate(session, device.deviceId, device.deviceName, device.tokenHash);
    send(session, { type: 'welcome', v: PROTOCOL_VERSION, serverId: identity.serverId, serverName: identity.serverName });
    sendInitialState(session);
    logger.info(`"${device.deviceName}" connected`);
  };

  const handlePair = (session: Session, msg: PairMessage): void => {
    const outcome = pairing.pair(msg.deviceId, msg.deviceName, msg.code);
    if (outcome.result === 'badCode') {
      logger.warn(`Wrong pairing code from "${msg.deviceName}" (${outcome.attemptsLeft} attempts left before the code rotates)`);
      return fail(session, ErrorCodes.BAD_CODE, 'Wrong pairing code', CloseCodes.BAD_CODE);
    }
    if (outcome.result === 'tooManyAttempts') {
      logger.warn('Too many wrong pairing codes; issued a new code');
      return fail(session, ErrorCodes.TOO_MANY_ATTEMPTS, 'Too many wrong codes. A new code is shown on the computer.', CloseCodes.TOO_MANY_ATTEMPTS);
    }
    authenticate(session, outcome.device.deviceId, outcome.device.deviceName, outcome.device.tokenHash);
    send(session, {
      type: 'welcome',
      v: PROTOCOL_VERSION,
      serverId: identity.serverId,
      serverName: identity.serverName,
      token: outcome.token,
    });
    sendInitialState(session);
    logger.info(`Paired "${outcome.device.deviceName}" (${outcome.device.deviceId})`);
    events.devicePaired?.({ deviceId: outcome.device.deviceId, deviceName: outcome.device.deviceName });
  };

  const authenticate = (session: Session, deviceId: string, deviceName: string, tokenHash: string): void => {
    session.device = { deviceId, deviceName, tokenHash };
    notifyConnections();
  };

  const handlePress = async (session: Session, msg: PressMessage): Promise<void> => {
    const device = session.device;
    if (!device) return;
    const reply = (ok: boolean, message?: string): void => {
      send(session, message === undefined
        ? { type: 'pressResult', requestId: msg.requestId, keyId: msg.keyId, ok }
        : { type: 'pressResult', requestId: msg.requestId, keyId: msg.keyId, ok, message: clampResultMessage(message) });
    };

    // Re-checked per press so `mobideck revoke` cuts off a phone that is already connected.
    if (!pairing.isStillPaired(device.deviceId, device.tokenHash)) {
      return fail(session, ErrorCodes.PAIRING_REQUIRED, 'This phone was unpaired on the computer.', CloseCodes.PAIRING_REQUIRED);
    }
    if (!session.limiter.tryAcquire()) {
      sendError(session, ErrorCodes.RATE_LIMITED, `More than ${MAX_PRESSES_PER_SECOND} presses per second`);
      return reply(false, 'Too many presses, slow down');
    }
    // Strip ids (v1.2) resolve against the *current* strip only; anything else is a profile key.
    const isStripId = msg.keyId.startsWith(STRIP_PREFIX) || msg.keyId.startsWith(FN_PREFIX);
    let action: Action | undefined;
    if (isStripId) {
      const target = strip?.resolve(msg.keyId);
      if (target?.kind === 'action') action = target.action;
    } else {
      action = findKey(config, msg.keyId)?.action;
    }
    if (!action) {
      sendError(session, ErrorCodes.UNKNOWN_KEY, `No key "${msg.keyId.slice(0, 64)}" in the current ${isStripId ? 'strip' : 'profile'}`);
      return reply(false, 'This key no longer exists');
    }
    const keyId = msg.keyId;
    const built = buildCommands(action, platform);
    if (!built.ok) return reply(false, built.message);
    try {
      const result = await executor.run(built.commands);
      if (!result.ok) {
        logger.warn(`Key "${keyId}" failed: ${result.message ?? 'unknown error'}`);
        events.keyFailed?.({ keyId, message: result.message ?? 'Action failed', accessibilityBlocked: result.accessibilityBlocked === true });
      }
      reply(result.ok, result.message);
    } catch (error) {
      logger.error(`Key "${keyId}" threw: ${(error as Error).message}`);
      events.keyFailed?.({ keyId, message: 'Action failed', accessibilityBlocked: false });
      reply(false, 'Action failed');
    }
  };

  const handleSlide = (session: Session, msg: SlideMessage): void => {
    const device = session.device;
    if (!device) return;
    if (!pairing.isStillPaired(device.deviceId, device.tokenHash)) {
      return fail(session, ErrorCodes.PAIRING_REQUIRED, 'This phone was unpaired on the computer.', CloseCodes.PAIRING_REQUIRED);
    }
    if (!session.slideLimiter.tryAcquire()) {
      return sendError(session, ErrorCodes.RATE_LIMITED, `More than ${MAX_SLIDES_PER_SECOND} slides per second`);
    }
    if (!strip?.slide(msg.id, msg.value)) {
      sendError(session, ErrorCodes.UNKNOWN_KEY, `No slider "${msg.id.slice(0, 64)}" in the current strip`);
    }
  };

  const handleGetImage = (session: Session, msg: GetImageMessage): void => {
    const device = session.device;
    if (!device) return;
    if (!pairing.isStillPaired(device.deviceId, device.tokenHash)) {
      return fail(session, ErrorCodes.PAIRING_REQUIRED, 'This phone was unpaired on the computer.', CloseCodes.PAIRING_REQUIRED);
    }
    if (!session.imageLimiter.tryAcquire()) {
      return sendError(session, ErrorCodes.RATE_LIMITED, `More than ${MAX_IMAGE_REQUESTS_PER_SECOND} image requests per second`);
    }
    // Only images of the *current* profile are served (the store is replaced on every reload).
    const bytes = images.byHash.get(msg.hash) ?? strip?.imageBytes(msg.hash);
    if (!bytes) return sendError(session, ErrorCodes.UNKNOWN_IMAGE, `No image ${msg.hash} in the current profile`);
    send(session, { type: 'image', hash: msg.hash, mime: IMAGE_MIME, data: bytes.toString('base64') });
  };

  const onMessage = (session: Session, data: RawData, isBinary: boolean): void => {
    if (session.closing) return;
    if (isBinary) {
      if (!session.device) return fail(session, ErrorCodes.BAD_MESSAGE, 'Binary frames are not supported', CloseCodes.NOT_AUTHENTICATED);
      return sendError(session, ErrorCodes.BAD_MESSAGE, 'Binary frames are not supported');
    }
    const text = Array.isArray(data) ? Buffer.concat(data).toString('utf8') : Buffer.from(data as ArrayBuffer).toString('utf8');
    const parsed = parseClientMessage(text);

    if (!session.device) {
      const type = parsed.ok ? parsed.message.type : parsed.type;
      if (type === 'press' || type === 'getImage' || type === 'slide') {
        return fail(session, ErrorCodes.NOT_AUTHENTICATED, 'Send hello or pair first', CloseCodes.NOT_AUTHENTICATED);
      }
      if (!parsed.ok) {
        return parsed.code === 'UNSUPPORTED_VERSION'
          ? fail(session, ErrorCodes.UNSUPPORTED_VERSION, parsed.reason, CloseCodes.UNSUPPORTED_VERSION)
          : fail(session, ErrorCodes.BAD_MESSAGE, parsed.reason, CloseCodes.NOT_AUTHENTICATED);
      }
      if (parsed.message.type === 'hello') return handleHello(session, parsed.message);
      if (parsed.message.type === 'pair') return handlePair(session, parsed.message);
      return;
    }

    if (!parsed.ok) return sendError(session, parsed.code, parsed.reason);
    if (parsed.message.type === 'press') return void handlePress(session, parsed.message);
    if (parsed.message.type === 'getImage') return handleGetImage(session, parsed.message);
    if (parsed.message.type === 'slide') return handleSlide(session, parsed.message);
    sendError(session, ErrorCodes.BAD_MESSAGE, 'Already authenticated');
  };

  wss.on('connection', (ws) => {
    const session: Session = {
      ws,
      limiter: createSlidingWindowLimiter(MAX_PRESSES_PER_SECOND),
      imageLimiter: createSlidingWindowLimiter(MAX_IMAGE_REQUESTS_PER_SECOND),
      slideLimiter: createSlidingWindowLimiter(MAX_SLIDES_PER_SECOND),
      closing: false,
    };
    sessions.add(session);
    const handshakeTimer = setTimeout(() => {
      if (!session.device && !session.closing) {
        fail(session, ErrorCodes.NOT_AUTHENTICATED, 'Handshake timed out', CloseCodes.NOT_AUTHENTICATED);
      }
    }, options.handshakeTimeoutMs ?? HANDSHAKE_TIMEOUT_MS);

    ws.on('message', (data, isBinary) => onMessage(session, data, isBinary));
    ws.on('close', () => {
      clearTimeout(handshakeTimer);
      const wasCounted = session.device !== undefined && !session.closing;
      sessions.delete(session);
      if (wasCounted) notifyConnections();
    });
    // Oversized frames and protocol errors surface here; ws then closes the socket itself.
    ws.on('error', (error) => logger.warn(`Connection error: ${error.message}`));
  });

  return new Promise((resolve, reject) => {
    wss.once('error', reject);
    wss.once('listening', () => {
      wss.off('error', reject);
      wss.on('error', (error) => logger.error(`Server error: ${error.message}`));
      resolve({
        port: (wss.address() as AddressInfo).port,
        updateConfig(next, nextImages = NO_IMAGES) {
          config = next;
          images = nextImages;
          wireProfile = toWireProfile(config, images.byKey, platform);
          const json = JSON.stringify(wireProfile);
          // Re-publishing the same thing (e.g. images resolved to what was already shown) is a no-op.
          if (json !== wireJson) {
            wireJson = json;
            for (const session of authenticatedSessions()) sendLayout(session);
          }
          // After the layout: the strip re-sends itself only if what phones see changed.
          strip?.setProfile(config.touchStrip, images);
        },
        connectedDevices,
        disconnectDevice(deviceId) {
          for (const session of sessions) {
            if (session.device?.deviceId === deviceId && !session.closing) {
              fail(session, ErrorCodes.PAIRING_REQUIRED, 'This phone was unpaired on the computer.', CloseCodes.PAIRING_REQUIRED);
            }
          }
        },
        close: () =>
          new Promise<void>((done) => {
            unsubscribeStrip?.();
            strip?.hold('phones', false);
            for (const session of sessions) session.ws.close(1001, 'Server shutting down');
            wss.close(() => done());
            // Don't let a client that never acknowledges the close keep the process alive.
            setTimeout(() => {
              for (const session of sessions) session.ws.terminate();
            }, 1000).unref();
          }),
      });
    });
  });
}

