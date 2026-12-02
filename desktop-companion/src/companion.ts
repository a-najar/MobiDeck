// The companion as a library: everything `mobideck start` does, minus the terminal output.
// Used by the CLI (src/main.ts) and by the desktop app (app/main.ts), which share ~/.mobideck.

import { chmodSync, copyFileSync, existsSync, readFileSync } from 'node:fs';
import { homedir, networkInterfaces } from 'node:os';
import { join } from 'node:path';
import { formatErrors, loadConfigFile, watchConfigFile } from './config.ts';
import type { ProfileConfig } from './config.ts';
import { createFileDeviceStore } from './device-store.ts';
import { PairingService } from './pairing.ts';
import { loadServerIdentity } from './server-identity.ts';
import { startServer } from './server.ts';
import type { CompanionServer, ConnectedDevice, Logger } from './server.ts';
import { advertise } from './discovery.ts';
import { createProcessExecutor } from './actions/executor.ts';
import type { CommandExecutor } from './actions/executor.ts';
import { platformFromNode } from './actions/types.ts';
import type { Platform } from './actions/types.ts';
import { createImageResolver, createProcessImageLoader, NO_IMAGES } from './images/resolver.ts';
import type { ImageLoader, ProfileImages } from './images/resolver.ts';
import { createLayoutPublisher } from './images/publisher.ts';
import { detectResponsibleApp } from './responsible-app.ts';
import { FILE_MODE, ensureDataDir } from './storage.ts';
import { checkKeyImage, sha256Hex } from './images/png.ts';
import { createStripService } from './strip/service.ts';
import type { StripDeps, StripPreview } from './strip/service.ts';
import { createFrontmostSource } from './strip/frontmost.ts';
import { createLevelsSource, systemSliderBackends } from './strip/levels.ts';
import { createKeyStateHub } from './keystate/hub.ts';
import { createLiveKeyService } from './live/service.ts';
import type { LiveDeps } from './live/service.ts';
import { systemLiveDeps } from './live/system.ts';
import { createFollowAppService } from './follow/service.ts';
import { createFrontmostHub } from './follow/shared-frontmost.ts';
import { createClipboardHistory } from './clipboard/history.ts';
import type { ClipboardReader } from './clipboard/history.ts';
import { createOsClipboardReader } from './clipboard/os-reader.ts';
import { createRemoteInput } from './remote-input/service.ts';
import type { RemoteInput } from './remote-input/service.ts';
import { loadSettings, saveSettings } from './settings.ts';
import type { MachineSettings } from './settings.ts';
import { defaultFeatures } from './server.ts';
import type { ServerFeature } from './protocol.ts';
import { DEFAULT_PROFILE_ID, createProfileStore } from './profiles/store.ts';
import { createProfileSwitcher } from './profiles/switcher.ts';
import { createProfileManager } from './profiles/manager.ts';
import type { ProfileManager } from './profiles/manager.ts';
import { buildPairingUri } from './profiles/pairing-uri.ts';
import { resolveUserPath } from './images/source.ts';
import { createCameraRelay } from './camera/relay-client.ts';
import type { CameraRelayOptions } from './camera/relay-client.ts';
import { createCameraService } from './camera/service.ts';
import type { CameraService, CameraStatus } from './camera/service.ts';
import { startWebcamHttpServer } from './camera/mjpeg-server.ts';
import type { WebcamHttpServer } from './camera/mjpeg-server.ts';
import { createRelayService } from './relay/service.ts';
import type { RelayService, RelayServiceOptions } from './relay/service.ts';
import type { Notify, RelayClipboard, RelayFs } from './relay/deps.ts';
import { resolveRelaySettings } from './settings.ts';

export type { ConnectedDevice, Logger } from './server.ts';
export type { StripPreview } from './strip/service.ts';
export type { CameraStatus } from './camera/service.ts';
export type { RelayService, TransferView, PeerView } from './relay/service.ts';

export interface KeyFailure {
  keyId: string;
  message: string;
  at: Date;
}

export interface PairedDevice {
  deviceId: string;
  deviceName: string;
  pairedAt: string;
  lastSeenAt: string;
  connected: boolean;
}

/** Observers for a UI. All optional; none of them receive secrets (tokens, hashes). */
export interface CompanionEvents {
  /** A new code after a pairing or 5 failures (the first code is `handle.pairingCode`). */
  pairingCodeChanged?(code: string): void;
  devicePaired?(device: ConnectedDevice): void;
  deviceRevoked?(deviceId: string): void;
  connectionsChanged?(devices: ConnectedDevice[]): void;
  keyFailed?(failure: KeyFailure): void;
  /** macOS refused a keystroke; `responsibleApp` is the app that needs the permission. */
  accessibilityBlocked?(responsibleApp: string | undefined): void;
  /** An edit to profile.json was invalid; the last good profile stays active. */
  configError?(message: string): void;
  configReloaded?(): void;
  /** A profile (and/or its images) was just applied — what phones now get. */
  layoutApplied?(): void;
  /** The Touch strip phones get changed (frontmost app, profile, sliders, slider levels). */
  stripChanged?(): void;
  /** v1.4: settings.json was invalid; defaults (privacy features off) are in effect. */
  settingsError?(message: string): void;
  /** v1.4 profiles: the deck list or the active deck changed (window, phone or a file edit). */
  profilesChanged?(): void;
  /** v1.5 webcam: extension link, demand, streaming phone or frame rate changed (≈1/s while streaming). */
  cameraChanged?(): void;
  /** v1.6 relay: peers or transfers changed (often while a transfer runs; throttle in the UI). */
  relayChanged?(): void;
}

/** v1.6 relay OS access. Each missing piece defaults to the real one; tests inject fakes. */
export interface CompanionRelayOptions {
  /**
   * The clipboard to send from / write to. Default: none (clipboard transfers answer UNSUPPORTED);
   * the CLI passes createCliRelayClipboard, the app Electron's clipboard, tests a fake.
   */
  clipboard?: RelayClipboard;
  /** Finished-transfer notifications. Default: log only. */
  notify?: Notify;
  /** Native picker for `sendFiles` keys (desktop app). Absent: those keys need the app. */
  pickFiles?: () => Promise<string[] | undefined>;
  fs?: RelayFs;
  /**
   * Home folder for the default download folder (<home>/Downloads/MobiDeck). The entry points pass
   * the real home; without it the default is <dataDir>/downloads, so tests never touch ~/Downloads.
   */
  home?: string;
  /** Protocol knobs for tests only. */
  tuning?: Pick<RelayServiceOptions, 'windowBytes' | 'chunkBytes' | 'progressEveryBytes' | 'resumeWindowMs' | 'now' | 'setTimer'>;
}

export interface CompanionOptions {
  dataDir: string;
  port: number;
  /** Copied to <dataDir>/profile.json on first run. */
  exampleProfilePath: string;
  logger: Logger;
  events?: CompanionEvents;
  host?: string;
  platform?: Platform;
  /** Defaults to the real process executor. Tests inject a fake. */
  executor?: CommandExecutor;
  /** Defaults to detection via the parent-process chain (macOS). */
  responsibleApp?: string;
  /** Defaults to sips/osascript (mac) or PowerShell (windows). Tests inject a fake. */
  imageLoader?: ImageLoader;
  /** mDNS advertising; default true. */
  advertise?: boolean;
  imageWaitMs?: number;
  /**
   * Touch strip OS access (frontmost app, volume/brightness, app icons). Each missing piece
   * defaults to the real one for this platform; tests inject fakes.
   */
  strip?: StripDeps;
  // ---- v1.4 OS access, injected by tests (fakes) — real ones are created by each track ----
  live?: LiveDeps;
  /** Clipboard reader for clipboard history / {clipboard}. Tests MUST inject a fake. */
  clipboardReader?: ClipboardReader;
  /** Remote input (pointer/keyboard). Tests inject a fake that records calls. */
  remoteInput?: RemoteInput;
  /**
   * v1.5 phone-as-webcam relay to the macOS Camera Extension (loopback TCP, default port 7719).
   * Off unless given: the entry points enable it on macOS; tests point it at a fake extension.
   */
  camera?: Omit<CameraRelayOptions, 'logger'>;
  /**
   * v1.5 "OBS route": the loopback MJPEG stream + page (127.0.0.1 only, default port 7720).
   * Needs `camera`; off unless given. A port that is taken only logs a warning.
   */
  webcamHttp?: { port: number; placeholderJpegPath: string };
  /** v1.6 clipboard/files between computers (always on; see CompanionRelayOptions). */
  relay?: CompanionRelayOptions;
}

export interface CompanionHandle {
  readonly serverId: string;
  readonly serverName: string;
  readonly port: number;
  /** The ACTIVE deck's file (profile.json for the default deck, else profiles/<id>.json). */
  readonly profilePath: string;
  readonly platform: Platform;
  readonly responsibleApp: string | undefined;
  readonly pairingCode: string;
  /** LAN IPv4 addresses for manual entry on the phone. */
  addresses(): string[];
  devices(): PairedDevice[];
  connectedDevices(): ConnectedDevice[];
  /** The profile and images currently served to phones. */
  layout(): { config: ProfileConfig; images: ProfileImages };
  /** The Touch strip as phones currently get it, for the window's preview. */
  stripPreview(): StripPreview;
  /** Keeps the strip's watchers running while the window shows the preview. */
  holdStripPreview(active: boolean): void;
  /** PNG bytes for a key or strip image hash currently served to phones. */
  imageBytes(hash: string): Buffer | undefined;
  /** Unpairs a phone and disconnects it right away. */
  revoke(deviceId: string): boolean;
  /** v1.4 machine settings (privacy switches); never part of a deck. */
  settings(): MachineSettings;
  /** Saves settings.json and applies it (clipboard history, remote input → advertised features). */
  setSettings(next: MachineSettings): void;
  /** v1.4 decks: list / create / rename / duplicate / delete / switch / export / import. */
  readonly profiles: ProfileManager;
  /** v1.4 QR pairing link for the current code (undefined without a LAN address). */
  pairingUri(): string | undefined;
  /** v1.5 webcam status for the window; undefined when the relay is off (not macOS). */
  cameraStatus(): CameraStatus | undefined;
  /** v1.5: the desktop's Webcam window opened/closed (an open window is camera demand). */
  setWebcamWindowOpen(open: boolean): void;
  /** v1.6: clipboard and files between computers (peers, transfers, send, cancel). */
  readonly relay: RelayService;
  /** v1.6: the receive switches and download folder in effect (defaults filled in). */
  relaySettings(): { receiveFiles: boolean; receiveClipboard: boolean; downloadDir: string };
  stop(): Promise<void>;
}

export type CompanionStartErrorCode = 'PORT_IN_USE' | 'CONFIG_INVALID';

export class CompanionStartError extends Error {
  readonly code: CompanionStartErrorCode;
  constructor(code: CompanionStartErrorCode, message: string) {
    super(message);
    this.name = 'CompanionStartError';
    this.code = code;
  }
}

export function lanIPv4Addresses(): string[] {
  return Object.values(networkInterfaces())
    .flat()
    .filter((iface) => iface !== undefined && iface.family === 'IPv4' && !iface.internal)
    .map((iface) => iface!.address);
}

export async function startCompanion(options: CompanionOptions): Promise<CompanionHandle> {
  const { dataDir, logger } = options;
  const events = options.events ?? {};
  const platform = options.platform ?? platformFromNode(process.platform);

  ensureDataDir(dataDir);
  const profilePath = join(dataDir, 'profile.json');
  if (!existsSync(profilePath)) {
    copyFileSync(options.exampleProfilePath, profilePath);
    chmodSync(profilePath, FILE_MODE);
    logger.info(`Created ${profilePath} from the example profile. Edit it to change your keys; changes reload live.`);
  }
  const loaded = loadConfigFile(profilePath);
  if (!loaded.ok) {
    throw new CompanionStartError('CONFIG_INVALID', `${profilePath} is invalid:\n${formatErrors(loaded.errors)}`);
  }

  const identity = loadServerIdentity(dataDir);
  let started = false;
  const store = createFileDeviceStore(dataDir);
  const pairing = new PairingService({
    store,
    onCodeChange: (code) => {
      if (started) events.pairingCodeChanged?.(code);
    },
  });

  const responsibleApp = options.responsibleApp ?? detectResponsibleApp();
  const executor = options.executor ?? createProcessExecutor({ responsibleApp });

  const imageLoader = options.imageLoader ?? createProcessImageLoader(platform);
  // Images: resolved after each (re)load; the layout waits at most imageWaitMs for them.
  const resolver = createImageResolver({
    loader: imageLoader,
    platform,
    profileDir: dataDir,
    homeDir: homedir(),
    logger,
  });
  const stripDeps = options.strip ?? {};
  // One frontmost-app watcher feeds both the strip and follow-the-frontmost-app (v1.4 T3).
  const frontmostHub = createFrontmostHub('frontmost' in stripDeps ? stripDeps.frontmost : createFrontmostSource({ platform, logger }));
  const strip = createStripService({
    platform,
    logger,
    deps: {
      frontmost: frontmostHub.subscriber(),
      levels: 'levels' in stripDeps ? stripDeps.levels : createLevelsSource(platform, logger),
      sliders: stripDeps.sliders ?? systemSliderBackends(platform, executor),
      loadAppIcon:
        stripDeps.loadAppIcon ??
        (async (path) => {
          const bytes = await imageLoader.load({ kind: 'app', app: path });
          return checkKeyImage(bytes) ? undefined : { hash: sha256Hex(bytes), bytes };
        }),
    },
  });
  // The window's preview also shows slider levels, so a level change counts as a strip change for it.
  const stripChanged = (): void => {
    if (started) events.stripChanged?.();
  };
  strip.subscribe({ strip: stripChanged, sliderValue: stripChanged });

  // v1.4: machine settings + per-feature services (stubs until each track lands; see protocol/v1.4-plan.md).
  const loadedSettings = loadSettings(dataDir);
  let settings = loadedSettings.settings;
  if (loadedSettings.errors.length > 0) {
    const message = `${join(dataDir, 'settings.json')} is invalid; using defaults (clipboard history and remote input off):\n${formatErrors(loadedSettings.errors)}`;
    logger.error(message);
    events.settingsError?.(message);
  }
  const keyStates = createKeyStateHub();
  const live = createLiveKeyService({ hub: keyStates, platform, deps: { ...systemLiveDeps({ platform, executor, imageLoader, logger }), ...options.live } });
  const follow = createFollowAppService({ frontmost: frontmostHub.subscriber() });
  // Real reader (pbpaste-like JXA / PowerShell): only polled while history is on and a phone is connected.
  const clipboardReader = options.clipboardReader ?? createOsClipboardReader(platform);
  const clipboard = createClipboardHistory({
    hub: keyStates,
    settings: settings.clipboardHistory,
    ...(clipboardReader ? { reader: clipboardReader } : {}),
  });
  const remoteInput = options.remoteInput ?? createRemoteInput({ platform, settings: settings.remoteInput, ...(responsibleApp ? { responsibleApp } : {}), onAccessibilityBlocked: () => events.accessibilityBlocked?.(responsibleApp) });
  const featuresFor = (s: MachineSettings): ServerFeature[] => [
    ...defaultFeatures({ profiles, relay, ...(camera ? { camera } : {}) }),
    ...(s.remoteInput.enabled ? (['pointer', 'keyboard'] as const) : []),
  ];
  // v1.4 decks (track T6): profile.json is the "default" deck; settings.activeProfile picks one.
  const profileStore = createProfileStore(dataDir);
  let watcher: { close(): void } | undefined;
  const profiles = createProfileSwitcher({
    store: profileStore,
    getActive: () => settings.activeProfile,
    setActive(id) {
      const next: MachineSettings = structuredClone(settings);
      if (id === undefined) delete next.activeProfile;
      else next.activeProfile = id;
      saveSettings(dataDir, next);
      settings = next;
    },
    async activate(id, config) {
      logger.info(`Switched to deck "${config.name}" (${id}).`);
      watchActiveProfile();
      await publisher.publish(config);
    },
  });
  let startConfig = loaded.config;
  if (profiles.activeId() !== DEFAULT_PROFILE_ID) {
    const active = profileStore.load(profiles.activeId());
    if (active?.ok) startConfig = active.config;
    else {
      logger.error(`The active deck "${profiles.activeId()}" is invalid; showing profile.json instead.`);
      delete settings.activeProfile;
    }
  } else if (settings.activeProfile !== undefined && settings.activeProfile !== DEFAULT_PROFILE_ID) {
    logger.warn(`The active deck "${settings.activeProfile}" no longer exists; showing profile.json.`);
  }
  profiles.subscribe(() => {
    if (started) events.profilesChanged?.();
  });
  const profileManager = createProfileManager({
    store: profileStore,
    switcher: profiles,
    loadImage: async (spec) => imageLoader.load({ kind: 'file', path: resolveUserPath(spec, dataDir, homedir()) }),
  });

  // v1.5: the relay connects (and keeps reconnecting) to the extension in the background.
  // It only starts connecting once the server is up (see startCameraRelay below).
  const cameraRelay = options.camera ? createCameraRelay({ ...options.camera, logger }) : undefined;
  const camera: CameraService | undefined = cameraRelay ? createCameraService(cameraRelay) : undefined;
  const startCameraRelay = (): void => cameraRelay?.start();
  camera?.subscribeStatus(() => {
    if (started) events.cameraChanged?.();
  });

  // v1.6: clipboard and files between computers, routed by the phone.
  const relayOptions = options.relay ?? {};
  const relayClipboard = relayOptions.clipboard;
  const relaySettings = (): ReturnType<typeof resolveRelaySettings> => {
    const resolved = resolveRelaySettings(settings, relayOptions.home ?? dataDir);
    return relayOptions.home === undefined && settings.relay?.downloadDir === undefined ? { ...resolved, downloadDir: join(dataDir, 'downloads') } : resolved;
  };
  const relay: RelayService = createRelayService({
    selfId: identity.serverId,
    platform,
    logger,
    settings: relaySettings,
    ...(relayOptions.fs ? { fs: relayOptions.fs } : {}),
    ...(relayClipboard ? { clipboard: relayClipboard } : {}),
    notify: relayOptions.notify ?? ((notice) => logger.info(`${notice.title}: ${notice.body}`)),
    ...(relayOptions.pickFiles ? { pickFiles: relayOptions.pickFiles } : {}),
    ...relayOptions.tuning,
  });
  relay.subscribe(() => {
    if (started) events.relayChanged?.();
  });

  let server: CompanionServer | undefined;
  let current: { config: ProfileConfig; images: ProfileImages } = { config: loaded.config, images: NO_IMAGES };
  const publisher = createLayoutPublisher({
    resolve: (config) => resolver.resolve(config),
    apply: (config, images) => {
      current = { config, images };
      server?.updateConfig(config, images);
      if (started) events.layoutApplied?.();
    },
    logger,
    ...(options.imageWaitMs === undefined ? {} : { timeoutMs: options.imageWaitMs }),
  });
  await publisher.publish(startConfig);

  try {
    server = await startServer({
      port: options.port,
      ...(options.host === undefined ? {} : { host: options.host }),
      identity,
      pairing,
      config: current.config,
      images: current.images,
      platform,
      executor,
      logger,
      strip,
      keyStates,
      live,
      follow,
      clipboard,
      remoteInput,
      profiles,
      ...(camera ? { camera } : {}),
      relay,
      features: featuresFor(settings),
      events: {
        devicePaired: (device) => events.devicePaired?.(device),
        connectionsChanged: (devices) => events.connectionsChanged?.(devices),
        keyFailed: (failure) => {
          events.keyFailed?.({ keyId: failure.keyId, message: failure.message, at: new Date() });
          if (failure.accessibilityBlocked) events.accessibilityBlocked?.(responsibleApp);
        },
      },
    });
  } catch (error) {
    camera?.close();
    relay.close();
    if ((error as NodeJS.ErrnoException).code === 'EADDRINUSE') {
      throw new CompanionStartError('PORT_IN_USE', `Port ${options.port} is already in use.`);
    }
    throw error;
  }
  const liveServer = server;
  // Images that arrived while the server was starting.
  liveServer.updateConfig(current.config, current.images);

  const mdns =
    options.advertise === false
      ? undefined
      : advertise(identity, liveServer.port, (error) => logger.warn(`mDNS advertising failed (${error.message}); phones can still connect by IP.`));
  // Watches the ACTIVE deck's file; a switch moves the watch (v1.4 decks).
  function watchActiveProfile(): void {
    watcher?.close();
    watcher = watchConfigFile(
      profiles.activePath(),
      (config) => {
        events.configReloaded?.();
        void publisher.publish(config);
        profiles.changed(); // a hand edit may have renamed the deck
      },
      {
        info: (m) => logger.info(m),
        error: (m) => {
          logger.error(m);
          events.configError?.(m);
        },
      },
    );
  }
  watchActiveProfile();
  started = true;
  startCameraRelay();
  // Unfinished transfers older than 24 h (from a crash or a phone that never came back).
  void relay.cleanup();
  const webcamHttp = camera && options.webcamHttp ? await startWebcamHttp(camera, options.webcamHttp, logger) : undefined;
  let releaseWebcamWindow: (() => void) | undefined;

  let stopping: Promise<void> | undefined;
  return {
    serverId: identity.serverId,
    serverName: identity.serverName,
    port: liveServer.port,
    get profilePath() {
      return profiles.activePath() || profilePath;
    },
    profiles: profileManager,
    pairingUri() {
      const hosts = lanIPv4Addresses().slice(0, 4);
      if (hosts.length === 0) return undefined;
      return buildPairingUri({ hosts, port: liveServer.port, serverId: identity.serverId, serverName: identity.serverName, code: pairing.code });
    },
    platform,
    responsibleApp,
    relay,
    relaySettings,
    cameraStatus: () => camera?.status(),
    setWebcamWindowOpen(open) {
      if (!camera) return;
      if (open) releaseWebcamWindow ??= camera.addLocalConsumer('window');
      else {
        releaseWebcamWindow?.();
        releaseWebcamWindow = undefined;
      }
    },
    get pairingCode() {
      return pairing.code;
    },
    addresses: lanIPv4Addresses,
    devices() {
      const connected = new Set(liveServer.connectedDevices().map((d) => d.deviceId));
      return store.list().map((d) => ({
        deviceId: d.deviceId,
        deviceName: d.deviceName,
        pairedAt: d.pairedAt,
        lastSeenAt: d.lastSeenAt,
        connected: connected.has(d.deviceId),
      }));
    },
    connectedDevices: () => liveServer.connectedDevices(),
    layout: () => current,
    stripPreview: () => strip.preview(),
    holdStripPreview: (active) => strip.hold('window', active),
    imageBytes: (hash) => current.images.byHash.get(hash) ?? strip.imageBytes(hash),
    settings: () => structuredClone(settings),
    setSettings(next) {
      // The active deck is owned by the deck switcher; a settings form never changes it.
      next = { ...next, ...(settings.activeProfile === undefined ? {} : { activeProfile: settings.activeProfile }) };
      if (settings.activeProfile === undefined) delete next.activeProfile;
      saveSettings(dataDir, next);
      settings = structuredClone(next);
      clipboard.setSettings(settings.clipboardHistory);
      remoteInput.setSettings(settings.remoteInput);
      liveServer.setFeatures(featuresFor(settings));
    },
    revoke(deviceId) {
      const removed = pairing.revoke(deviceId);
      liveServer.disconnectDevice(deviceId);
      if (removed) {
        logger.info(`Revoked ${deviceId}`);
        events.deviceRevoked?.(deviceId);
      }
      return removed;
    },
    stop() {
      stopping ??= (async () => {
        watcher?.close();
        await Promise.all([mdns?.stop(), liveServer.close(), publisher.idle(), webcamHttp?.close()]);
        strip.close();
        live.close();
        follow.close();
        clipboard.close();
        remoteInput.releaseAll();
        remoteInput.close();
        keyStates.close();
        camera?.close();
        relay.close();
      })();
      return stopping;
    },
  };
}

/** Starts the loopback MJPEG stream; a failure (port taken, asset missing) only costs the OBS route. */
async function startWebcamHttp(camera: CameraService, options: { port: number; placeholderJpegPath: string }, logger: Logger): Promise<WebcamHttpServer | undefined> {
  try {
    const placeholderJpeg = readFileSync(options.placeholderJpegPath);
    const server = await startWebcamHttpServer({ feed: camera, placeholderJpeg, logger, port: options.port });
    camera.setStreamUrl(server.pageUrl);
    return server;
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code;
    logger.warn(
      code === 'EADDRINUSE'
        ? `Webcam: port ${options.port} is already in use; the local stream for OBS is off.`
        : `Webcam: the local stream for OBS is off (${(error as Error).message}).`,
    );
    return undefined;
  }
}
