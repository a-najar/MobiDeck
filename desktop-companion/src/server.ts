// WebSocket server: wires protocol parsing, pairing, the current profile and the executor.
// All OS side effects go through the injected CommandExecutor, so tests never touch the OS.

import { WebSocketServer, WebSocket } from 'ws';
import type { RawData } from 'ws';
import type { AddressInfo } from 'node:net';
import {
  AUTHENTICATED_TYPES,
  CloseCodes,
  ErrorCodes,
  FEATURE_FOR_MESSAGE,
  HANDSHAKE_TIMEOUT_MS,
  MAX_FRAME_BYTES,
  MAX_IMAGE_REQUESTS_PER_SECOND,
  MAX_INPUT_PER_SECOND,
  MAX_MOTION_PER_SECOND,
  MAX_PRESSES_PER_SECOND,
  MAX_SLIDES_PER_SECOND,
  MAX_CAMERA_FPS,
  MAX_CAMERA_FRAME_BYTES,
  MAX_CAMERA_STATUS_PER_SECOND,
  PROTOCOL_VERSION,
  clampResultMessage,
  isJpeg,
  maxPayloadFor,
  parseClientMessage,
} from './protocol.ts';
import type {
  AuthenticatedClientMessage,
  CameraStatusMessage,
  ErrorCode,
  GetImageMessage,
  HelloMessage,
  PairMessage,
  PressMessage,
  ServerFeature,
  ServerMessage,
  SlideMessage,
  WireProfile,
} from './protocol.ts';
import { findKey, toWireProfile } from './config.ts';
import type { ConfigKey } from './config.ts';
import type { KeyStateHub } from './keystate/hub.ts';
import type { LiveKeyService } from './live/service.ts';
import type { FollowAppService } from './follow/service.ts';
import type { ProfileSwitcher } from './profiles/switcher.ts';
import type { RemoteInput, InputOutcome } from './remote-input/service.ts';
import { prepareAction } from './actions/prepare.ts';
import type { PrepareContext } from './actions/prepare.ts';
import type { ClipboardHistory } from './clipboard/history.ts';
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
import type { CameraService } from './camera/service.ts';
import type { RelayAction, RelayLink, RelayService } from './relay/service.ts';
import { isRelayFrame } from './relay/codec.ts';
import { RELAY_FEATURE, isRelayMessageType } from './relay/wire.ts';
import type { RelayInMessage, RelayOutMessage } from './relay/wire.ts';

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
  // ---- v1.4 (each optional: without it the feature is simply absent) ----
  /** Key overrides (live keys, toggles, clipboard previews) pushed as `keyState`. */
  keyStates?: KeyStateHub;
  /** Toggle presses (track T1). */
  live?: LiveKeyService;
  /** `showPage` hints (track T3). */
  follow?: FollowAppService;
  /** Profiles + selectProfile (track T6); also advertises `profiles`. */
  profiles?: ProfileSwitcher;
  /** Pointer / keyboard (track T5); used only while `pointer` / `keyboard` are advertised. */
  remoteInput?: RemoteInput;
  /** Clipboard history for pasteClip / {clipboard} (track T4). */
  clipboard?: ClipboardHistory;
  /** v1.5 phone-as-webcam relay (macOS); also advertises `camera` by default. */
  camera?: CameraService;
  /** v1.6 clipboard/files between computers through the phone; also advertises `relay` by default. */
  relay?: RelayService;
  /** Initial advertised features (default: what the injected services support, minus remote input). */
  features?: ServerFeature[];
  now?: () => Date;
}

/** Features a server with these services advertises by default (remote input needs the user's opt-in). */
/**
 * D1: browsers always send `Origin` on a WebSocket upgrade and native clients (the phone apps:
 * OkHttp, URLSession) never do, so any Origin means a web page is trying to reach the companion
 * (e.g. guessing pairing codes from a tab the user opened). Refused with 403 before the upgrade.
 */
export function isAllowedUpgradeOrigin(origin: string | undefined): boolean {
  return origin === undefined || origin === '';
}

export function defaultFeatures(options: Pick<ServerOptions, 'profiles' | 'camera' | 'relay'>): ServerFeature[] {
  return [
    'gestures',
    ...(options.profiles ? (['profiles'] as const) : []),
    ...(options.camera ? (['camera'] as const) : []),
    ...(options.relay ? (['relay'] as const) : []),
  ];
}

/** v1.6: the relay action a (prepared) key action runs on this platform, if it is one. */
export function relayActionFor(action: Action, platform: Platform): RelayAction | undefined {
  const chosen = action.type === undefined ? (platform === 'mac' ? action.mac : platform === 'windows' ? action.windows : undefined) : action;
  if (!chosen || (chosen.type !== 'sendClipboard' && chosen.type !== 'sendFiles')) return undefined;
  return chosen.toName === undefined ? { type: chosen.type, to: chosen.to } : { type: chosen.type, to: chosen.to, toName: chosen.toName };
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
  /** v1.4: replaces the advertised features and tells every phone (no-op if unchanged). */
  setFeatures(features: readonly ServerFeature[]): void;
  features(): ServerFeature[];
  close(): Promise<void>;
}

interface Session {
  ws: WebSocket;
  device?: { deviceId: string; deviceName: string; tokenHash: string };
  limiter: RateLimiter;
  imageLimiter: RateLimiter;
  slideLimiter: RateLimiter;
  /** v1.4: pointer + scroll; click + typeText + typeKey. */
  motionLimiter: RateLimiter;
  inputLimiter: RateLimiter;
  lastRateLimitedErrorAt: number;
  usedRemoteInput: boolean;
  /** v1.4: what the client said it can render (hello/pair `features`). */
  clientFeatures: ReadonlySet<string>;
  closing: boolean;
  // ---- v1.5 camera ----
  cameraFrameLimiter: RateLimiter;
  cameraStatusLimiter: RateLimiter;
  lastCameraErrorAt: number;
  /** The last cameraDemand sent (serialised), so unchanged demands aren't re-sent. */
  lastCameraDemand?: string;
  /** v1.6: set while both sides have `relay` (this session is a route to other computers). */
  relayLink?: RelayLink;
}

export function startServer(options: ServerOptions): Promise<CompanionServer> {
  const { identity, pairing, executor, logger, platform, strip } = options;
  const events = options.events ?? {};
  let config = options.config;
  let images = options.images ?? NO_IMAGES;
  let wireProfile: WireProfile = toWireProfile(config, images.byKey, platform);
  let wireJson = JSON.stringify(options.profiles ? { id: options.profiles.activeId(), ...wireProfile } : wireProfile);
  const sessions = new Set<Session>();
  strip?.setProfile(config.touchStrip, images);
  const { keyStates, live, follow, profiles, remoteInput, clipboard, camera, relay } = options;
  const now = options.now ?? (() => new Date());
  let features: ServerFeature[] = [...(options.features ?? defaultFeatures(options))];
  live?.setProfile(config);
  follow?.setProfile(config);
  clipboard?.setProfile(config);

  const connectedDevices = (): ConnectedDevice[] =>
    [...sessions].filter((s) => s.device && !s.closing).map((s) => ({ deviceId: s.device!.deviceId, deviceName: s.device!.deviceName }));
  const notifyConnections = (): void => {
    const devices = connectedDevices();
    // The strip's watchers (frontmost app, volume) only run while a phone is connected.
    strip?.hold('phones', devices.length > 0);
    live?.hold('phones', devices.length > 0);
    follow?.hold('phones', devices.length > 0);
    clipboard?.hold('phones', devices.length > 0);
    events.connectionsChanged?.(devices);
  };

  const wss = new WebSocketServer({
    port: options.port,
    host: options.host,
    path: '/',
    // ws closes the connection with 1009 when a frame exceeds this, as the spec requires. With the
    // v1.5 camera on, binary JPEG frames may be bigger; text frames are still held to 64 KiB below.
    // v1.6: relay chunks need 256 KiB + header; text frames are still held to 64 KiB below.
    maxPayload: maxPayloadFor({ camera: camera !== undefined, relay: relay !== undefined }),
    verifyClient: ({ req }, done) => {
      if (isAllowedUpgradeOrigin(req.headers.origin)) return done(true);
      logger.warn(`Refused a WebSocket upgrade from a browser page (Origin ${JSON.stringify(req.headers.origin)})`);
      done(false, 403, 'Forbidden');
    },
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
    send(session, { type: 'layout', profile: withProfileId(wireProfile) });
    sendKeyStateSnapshot(session);
  };

  // ---- v1.4 server → client ----

  /** profile.id is the active profile's id when the desktop has profiles. */
  const withProfileId = (profile: WireProfile): WireProfile => (profiles ? { id: profiles.activeId(), ...profile } : profile);

  const layoutKeyIds = (): Set<string> => new Set(config.pages.flatMap((page) => page.keys.map((key) => key.id)));

  /** keyState only to clients that render it (it may carry clipboard previews). */
  const wantsKeyState = (session: Session): boolean => session.clientFeatures.has('keyState');

  const sendKeyStateSnapshot = (session: Session): void => {
    if (!keyStates || !wantsKeyState(session)) return;
    for (const message of keyStates.snapshotMessages(layoutKeyIds())) send(session, message);
  };

  const sendProfiles = (session: Session): void => {
    if (profiles) send(session, { type: 'profiles', active: profiles.activeId(), profiles: profiles.list() });
  };

  const authenticatedSessions = (): Session[] => [...sessions].filter((s) => s.device && !s.closing);

  /** layout, then (v1.2) the current strip. */
  const sendInitialState = (session: Session): void => {
    sendLayout(session);
    if (strip) send(session, strip.current());
    sendProfiles(session);
    sendCameraDemand(session);
  };

  const unsubscribeKeyStates = keyStates?.subscribe((message) => {
    const ids = layoutKeyIds();
    const keys = message.keys.filter((k) => ids.has(k.id));
    if (keys.length === 0) return;
    for (const session of authenticatedSessions()) if (wantsKeyState(session)) send(session, { ...message, keys });
  });
  const unsubscribeFollow = follow?.subscribe((message) => {
    for (const session of authenticatedSessions()) send(session, message);
  });
  const unsubscribeProfiles = profiles?.subscribe(() => {
    for (const session of authenticatedSessions()) sendProfiles(session);
  });

  const unsubscribeStrip = strip?.subscribe({
    strip: (message) => {
      for (const session of authenticatedSessions()) send(session, message);
    },
    sliderValue: (id, value) => {
      for (const session of authenticatedSessions()) send(session, { type: 'sliderValue', id, value });
    },
  });

  // ---- v1.5 camera ----

  /** The one phone whose frames go to the extension (the latest `cameraStatus streaming:true`). */
  let cameraStreamer: Session | undefined;

  const cameraEnabled = (): boolean => camera !== undefined && features.includes('camera');

  /** Every other phone is told `want: false` while one streams, so only one camera is ever on. */
  const sendCameraDemand = (session: Session): void => {
    if (!camera || !cameraEnabled() || !session.clientFeatures.has('camera') || !session.device || session.closing) return;
    const demand = camera.demand();
    const effective = cameraStreamer && cameraStreamer !== session ? { ...demand, want: false } : demand;
    const key = JSON.stringify(effective);
    if (session.lastCameraDemand === key) return;
    session.lastCameraDemand = key;
    send(session, { type: 'cameraDemand', want: effective.want, width: effective.width, height: effective.height, fps: effective.fps });
  };

  const broadcastCameraDemand = (): void => {
    for (const session of authenticatedSessions()) sendCameraDemand(session);
  };

  const stopCameraStream = (): void => {
    if (!cameraStreamer) return;
    cameraStreamer = undefined;
    camera?.streamStopped();
    broadcastCameraDemand();
  };

  const unsubscribeCamera = camera?.subscribeDemand(() => broadcastCameraDemand());

  const handleCameraStatus = (session: Session, msg: CameraStatusMessage): void => {
    if (!stillPaired(session) || !camera) return;
    if (!session.cameraStatusLimiter.tryAcquire()) return rateLimitedQuietly(session, 'cameraStatus');
    if (!msg.streaming) {
      if (session === cameraStreamer) stopCameraStream();
      return;
    }
    const previous = cameraStreamer;
    cameraStreamer = session;
    camera.streamStarted({ deviceName: session.device!.deviceName, facing: msg.facing });
    if (previous !== session) broadcastCameraDemand();
  };

  /** Sends at most one camera-frame error per second, so a misbehaving stream can't flood the phone. */
  const cameraFrameError = (session: Session, message: string): void => {
    const t = Date.now();
    if (t - session.lastCameraErrorAt < 1000) return;
    session.lastCameraErrorAt = t;
    sendError(session, ErrorCodes.BAD_MESSAGE, message);
  };

  /** A binary message starting FF D8: one JPEG frame, accepted only from the streaming phone while a Mac app wants it. */
  const handleCameraFrame = (session: Session, frame: Buffer): void => {
    if (!camera || session !== cameraStreamer || !cameraEnabled() || !camera.demand().want) return; // dropped silently
    if (frame.length > MAX_CAMERA_FRAME_BYTES) return cameraFrameError(session, `Camera frames must be at most ${MAX_CAMERA_FRAME_BYTES} bytes`);
    if (!session.cameraFrameLimiter.tryAcquire()) return; // over 30 fps: dropped silently
    camera.frame(frame);
  };

  // ---- v1.6 relay ----

  const relayEnabled = (): boolean => relay !== undefined && features.includes(RELAY_FEATURE);

  /** Makes the session a relay route when both sides have `relay` (after welcome). */
  const attachRelay = (session: Session): void => {
    if (!relay || session.relayLink || !relayEnabled() || !session.device || session.closing || !session.clientFeatures.has(RELAY_FEATURE)) return;
    const link: RelayLink = {
      deviceName: session.device.deviceName,
      send: (message: RelayOutMessage) => send(session, message),
      sendBinary: (frame: Buffer) => {
        if (session.closing || session.ws.readyState !== WebSocket.OPEN) return false;
        session.ws.send(frame, { binary: true });
        return true;
      },
    };
    session.relayLink = link;
    relay.attach(link);
  };

  const detachRelay = (session: Session): void => {
    const link = session.relayLink;
    if (!link) return;
    delete session.relayLink;
    relay?.detach(link);
  };

  const handleRelayMessage = (session: Session, msg: RelayInMessage): void => {
    if (!stillPaired(session)) return;
    const link = session.relayLink;
    if (!relay || !link) return sendError(session, ErrorCodes.FEATURE_DISABLED, `"${msg.type}" needs "relay" in the phone's hello features`);
    // Each clipRequest reads the clipboard: rate-limited like presses.
    if (msg.type === 'clipRequest' && !session.limiter.tryAcquire()) return rateLimitedQuietly(session, 'clipRequest');
    relay.onMessage(link, msg);
  };

  const handleHello = (session: Session, msg: HelloMessage): void => {
    const device = pairing.authenticate(msg.deviceId, msg.deviceName, msg.token);
    if (!device) {
      logger.warn(`Rejected hello from unpaired or revoked device ${msg.deviceId}`);
      return fail(session, ErrorCodes.PAIRING_REQUIRED, 'This phone is not paired with this computer. Pair again with the code.', CloseCodes.PAIRING_REQUIRED);
    }
    authenticate(session, device.deviceId, device.deviceName, device.tokenHash, msg.features);
    send(session, { type: 'welcome', v: PROTOCOL_VERSION, serverId: identity.serverId, serverName: identity.serverName, features: [...features] });
    sendInitialState(session);
    attachRelay(session);
    logger.info(`"${device.deviceName}" connected`);
  };

  const handlePair = (session: Session, msg: PairMessage): void => {
    const outcome = pairing.pair(msg.deviceId, msg.deviceName, msg.code);
    if (outcome.result === 'badCode') {
      logger.warn(`Wrong pairing code from "${msg.deviceName}" (${outcome.attemptsLeft} attempts left before the code rotates)`);
      return fail(session, ErrorCodes.BAD_CODE, 'Wrong pairing code', CloseCodes.BAD_CODE);
    }
    if (outcome.result === 'paused') {
      const seconds = Math.ceil(outcome.retryAfterMs / 1000);
      logger.warn(`Pairing attempt from "${msg.deviceName}" refused: pairing is paused for ${seconds} s after repeated wrong codes`);
      return fail(session, ErrorCodes.TOO_MANY_ATTEMPTS, `Too many wrong codes. Try again in ${seconds} seconds.`, CloseCodes.TOO_MANY_ATTEMPTS);
    }
    if (outcome.result === 'tooManyAttempts') {
      logger.warn('Too many wrong pairing codes; issued a new code');
      return fail(session, ErrorCodes.TOO_MANY_ATTEMPTS, 'Too many wrong codes. A new code is shown on the computer.', CloseCodes.TOO_MANY_ATTEMPTS);
    }
    authenticate(session, outcome.device.deviceId, outcome.device.deviceName, outcome.device.tokenHash, msg.features);
    send(session, {
      type: 'welcome',
      v: PROTOCOL_VERSION,
      serverId: identity.serverId,
      serverName: identity.serverName,
      token: outcome.token,
      features: [...features],
    });
    sendInitialState(session);
    attachRelay(session);
    logger.info(`Paired "${outcome.device.deviceName}" (${outcome.device.deviceId})`);
    events.devicePaired?.({ deviceId: outcome.device.deviceId, deviceName: outcome.device.deviceName });
  };

  const authenticate = (session: Session, deviceId: string, deviceName: string, tokenHash: string, clientFeatures: readonly string[]): void => {
    session.device = { deviceId, deviceName, tokenHash };
    session.clientFeatures = new Set(clientFeatures);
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
      if (action && msg.gesture !== 'tap') return reply(false, 'Strip items only react to a tap');
    } else {
      const key = findKey(config, msg.keyId);
      if (key) {
        const routed = await routeKeyPress(key, msg);
        if (routed.kind === 'done') return reply(routed.ok, routed.message);
        action = routed.action;
      }
    }
    if (!action) {
      sendError(session, ErrorCodes.UNKNOWN_KEY, `No key "${msg.keyId.slice(0, 64)}" in the current ${isStripId ? 'strip' : 'profile'}`);
      return reply(false, 'This key no longer exists');
    }
    const keyId = msg.keyId;
    // v1.4: snippet / pasteClip become plain actions here (track T4; identity until then).
    const prepareContext: PrepareContext = { config, now, platform, ...(clipboard ? { clipboard } : {}) };
    const prepared = await prepareAction(action, prepareContext);
    if (!prepared.ok) return reply(false, prepared.message);
    // v1.6: "send clipboard / files to another computer" runs in the relay service, not as a process.
    const relayAction = relayActionFor(prepared.action, platform);
    if (relayAction) {
      if (!relay || !relayEnabled()) return reply(false, 'Sending to other computers is not available here');
      const outcome = await relay.runAction(relayAction, session.relayLink);
      if (!outcome.ok) events.keyFailed?.({ keyId, message: outcome.message, accessibilityBlocked: false });
      return reply(outcome.ok, outcome.message);
    }
    const built = buildCommands(prepared.action, platform);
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

  /**
   * v1.4: what a press on a profile key does — run an action, or answer directly (folder/back keys
   * from old clients, toggles, gestures the key doesn't have, display-only live keys).
   */
  const routeKeyPress = async (
    key: ConfigKey,
    msg: PressMessage,
  ): Promise<{ kind: 'done'; ok: boolean; message?: string } | { kind: 'action'; action: Action }> => {
    if (key.folder !== undefined || key.back) {
      // v1.4 clients open folders themselves; only an older app sends this.
      return { kind: 'done', ok: false, message: 'Update MobiDeck on your phone to open folders' };
    }
    if (msg.gesture === 'hold' || msg.gesture === 'double') {
      const gestureAction = msg.gesture === 'hold' ? key.holdAction : key.doubleAction;
      return gestureAction
        ? { kind: 'action', action: gestureAction }
        : { kind: 'done', ok: false, message: msg.gesture === 'hold' ? 'This key has no hold action' : 'This key has no double-tap action' };
    }
    if (key.toggle) {
      if (!live) return { kind: 'done', ok: false, message: 'Toggle keys are not available' };
      const outcome = await live.pressToggle(key);
      return outcome.message === undefined ? { kind: 'done', ok: outcome.ok } : { kind: 'done', ok: outcome.ok, message: outcome.message };
    }
    if (!key.action) return { kind: 'done', ok: true }; // a display-only live key
    return { kind: 'action', action: key.action };
  };

  // ---- v1.4 client → server ----

  const stillPaired = (session: Session): boolean => {
    const device = session.device;
    if (!device) return false;
    if (pairing.isStillPaired(device.deviceId, device.tokenHash)) return true;
    fail(session, ErrorCodes.PAIRING_REQUIRED, 'This phone was unpaired on the computer.', CloseCodes.PAIRING_REQUIRED);
    return false;
  };

  /** Excess remote input is dropped; RATE_LIMITED is sent at most once per second. */
  const rateLimitedQuietly = (session: Session, what: string): void => {
    const t = Date.now();
    if (t - session.lastRateLimitedErrorAt < 1000) return;
    session.lastRateLimitedErrorAt = t;
    sendError(session, ErrorCodes.RATE_LIMITED, `Too many ${what} messages per second`);
  };

  const inputFailed = (session: Session, outcome: InputOutcome): void => {
    if (!outcome.ok) sendError(session, ErrorCodes.FEATURE_DISABLED, outcome.message ?? 'Remote input failed');
  };

  const handleSelectProfile = async (session: Session, id: string): Promise<void> => {
    if (!stillPaired(session)) return;
    if (!session.limiter.tryAcquire()) return sendError(session, ErrorCodes.RATE_LIMITED, `More than ${MAX_PRESSES_PER_SECOND} presses per second`);
    if (!profiles) return sendError(session, ErrorCodes.FEATURE_DISABLED, 'Profiles are not available');
    const outcome = await profiles.select(id);
    if (outcome.ok) return;
    sendError(session, outcome.code === 'UNKNOWN_PROFILE' ? ErrorCodes.UNKNOWN_PROFILE : ErrorCodes.FEATURE_DISABLED, outcome.message);
  };

  const handleRemoteInput = async (session: Session, msg: AuthenticatedClientMessage): Promise<void> => {
    if (!stillPaired(session)) return;
    if (!remoteInput) return sendError(session, ErrorCodes.FEATURE_DISABLED, 'Remote input is not available');
    const motion = msg.type === 'pointer' || msg.type === 'scroll';
    if (!(motion ? session.motionLimiter : session.inputLimiter).tryAcquire()) {
      return rateLimitedQuietly(session, motion ? 'pointer/scroll' : 'click/typing');
    }
    session.usedRemoteInput = true;
    switch (msg.type) {
      case 'pointer':
        return inputFailed(session, await remoteInput.pointer(msg.dx, msg.dy));
      case 'scroll':
        return inputFailed(session, await remoteInput.scroll(msg.dx, msg.dy));
      case 'click':
        return inputFailed(session, await remoteInput.click(msg.button, msg.state));
      case 'typeText':
        return inputFailed(session, await remoteInput.typeText(msg.text));
      case 'typeKey':
        return inputFailed(session, await remoteInput.typeKey(msg.key, msg.modifiers));
      default:
        return undefined;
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
    const bytes = images.byHash.get(msg.hash) ?? strip?.imageBytes(msg.hash) ?? keyStates?.imageBytes(msg.hash);
    if (!bytes) return sendError(session, ErrorCodes.UNKNOWN_IMAGE, `No image ${msg.hash} in the current profile`);
    send(session, { type: 'image', hash: msg.hash, mime: IMAGE_MIME, data: bytes.toString('base64') });
  };

  const closeTooLarge = (session: Session): void => {
    const wasAuthenticated = session.device !== undefined && !session.closing;
    session.closing = true;
    session.ws.close(CloseCodes.FRAME_TOO_LARGE, 'Frame too large');
    if (wasAuthenticated) notifyConnections();
  };

  const onMessage = (session: Session, data: RawData, isBinary: boolean): void => {
    if (session.closing) return;
    if (isBinary) {
      if (!session.device) return fail(session, ErrorCodes.BAD_MESSAGE, 'Binary frames are not supported', CloseCodes.NOT_AUTHENTICATED);
      const frame = Array.isArray(data) ? Buffer.concat(data) : Buffer.isBuffer(data) ? data : Buffer.from(data);
      // v1.6 dispatch: "MDX1" → transfers, FF D8 → camera (v1.5), anything else is dropped.
      if (isRelayFrame(frame)) {
        if (relay && session.relayLink && relayEnabled()) relay.onBinary(session.relayLink, frame);
        return;
      }
      if (camera && isJpeg(frame)) return handleCameraFrame(session, frame);
      return;
    }
    const bytes = Array.isArray(data) ? Buffer.concat(data) : Buffer.from(data as ArrayBuffer);
    // maxPayload is raised for camera frames; text frames keep the 64 KiB limit (close 1009).
    if (bytes.length > MAX_FRAME_BYTES) return closeTooLarge(session);
    const text = bytes.toString('utf8');
    const parsed = parseClientMessage(text);

    if (!session.device) {
      const type = parsed.ok ? parsed.message.type : parsed.type;
      if (type !== undefined && AUTHENTICATED_TYPES.has(type)) {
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
    const message = parsed.message;
    if (message.type === 'hello' || message.type === 'pair') return sendError(session, ErrorCodes.BAD_MESSAGE, 'Already authenticated');
    // v1.4: a message whose feature isn't advertised right now.
    const needed = FEATURE_FOR_MESSAGE[message.type];
    if (needed !== undefined && !features.includes(needed)) {
      return sendError(session, ErrorCodes.FEATURE_DISABLED, `"${message.type}" needs the "${needed}" feature, which this computer has not enabled`);
    }
    if (message.type === 'press') {
      if (message.gesture !== 'tap' && !features.includes('gestures')) {
        return sendError(session, ErrorCodes.FEATURE_DISABLED, 'Hold and double-tap are not enabled on this computer');
      }
      return void handlePress(session, message);
    }
    if (message.type === 'getImage') return handleGetImage(session, message);
    if (message.type === 'slide') return handleSlide(session, message);
    if (message.type === 'selectProfile') return void handleSelectProfile(session, message.id);
    if (message.type === 'cameraStatus') return handleCameraStatus(session, message);
    if (isRelayMessageType(message.type)) return handleRelayMessage(session, message as RelayInMessage);
    return void handleRemoteInput(session, message);
  };

  wss.on('connection', (ws) => {
    const session: Session = {
      ws,
      limiter: createSlidingWindowLimiter(MAX_PRESSES_PER_SECOND),
      imageLimiter: createSlidingWindowLimiter(MAX_IMAGE_REQUESTS_PER_SECOND),
      slideLimiter: createSlidingWindowLimiter(MAX_SLIDES_PER_SECOND),
      motionLimiter: createSlidingWindowLimiter(MAX_MOTION_PER_SECOND),
      inputLimiter: createSlidingWindowLimiter(MAX_INPUT_PER_SECOND),
      lastRateLimitedErrorAt: Number.NEGATIVE_INFINITY,
      usedRemoteInput: false,
      clientFeatures: new Set(),
      closing: false,
      cameraFrameLimiter: createSlidingWindowLimiter(MAX_CAMERA_FPS),
      cameraStatusLimiter: createSlidingWindowLimiter(MAX_CAMERA_STATUS_PER_SECOND),
      lastCameraErrorAt: Number.NEGATIVE_INFINITY,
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
      // v1.4: never leave a mouse button held down by a phone that went away.
      if (session.usedRemoteInput) remoteInput?.releaseAll();
      if (session === cameraStreamer) stopCameraStream();
      detachRelay(session);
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
          const json = JSON.stringify(withProfileId(wireProfile));
          // Re-publishing the same thing (e.g. images resolved to what was already shown) is a no-op.
          if (json !== wireJson) {
            wireJson = json;
            for (const session of authenticatedSessions()) sendLayout(session);
          }
          // After the layout: the strip re-sends itself only if what phones see changed.
          strip?.setProfile(config.touchStrip, images);
          live?.setProfile(config);
          follow?.setProfile(config);
          clipboard?.setProfile(config);
        },
        setFeatures(next) {
          const unique = [...new Set(next)];
          if (unique.length === features.length && unique.every((f) => features.includes(f))) return;
          features = unique;
          for (const session of authenticatedSessions()) send(session, { type: 'features', features: [...features] });
          // v1.6: relay routes follow the feature.
          for (const session of authenticatedSessions()) {
            if (relayEnabled()) attachRelay(session);
            else detachRelay(session);
          }
          // v1.5: switching the camera off ends any stream; switching it on tells phones the demand.
          if (cameraEnabled()) broadcastCameraDemand();
          else {
            if (cameraStreamer) {
              cameraStreamer = undefined;
              camera?.streamStopped();
            }
            for (const session of sessions) delete session.lastCameraDemand;
          }
        },
        features: () => [...features],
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
            unsubscribeKeyStates?.();
            unsubscribeFollow?.();
            unsubscribeProfiles?.();
            unsubscribeCamera?.();
            strip?.hold('phones', false);
            live?.hold('phones', false);
            follow?.hold('phones', false);
            clipboard?.hold('phones', false);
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

