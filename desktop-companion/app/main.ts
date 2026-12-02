// MobiDeck desktop app (Electron main process, ESM): runs the companion in-process and shows a
// menu-bar (macOS) / notification-area (Windows) icon plus one small status window.
//
// Running as a real app means macOS attributes keystrokes to "MobiDeck" in Accessibility,
// instead of to whatever terminal or IDE happened to run `npm start`.

import { app, BrowserWindow, Menu, Tray, clipboard, dialog, ipcMain, nativeImage, session, shell, systemPreferences } from 'electron';
import type { IpcMainInvokeEvent, MenuItemConstructorOptions } from 'electron';
import { homedir } from 'node:os';
import { appendFileSync, existsSync, mkdirSync, readFileSync, renameSync, statSync, writeFileSync } from 'node:fs';
import { basename, dirname, join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { CompanionStartError, startCompanion } from '../src/companion.ts';
import type { CompanionHandle, Logger } from '../src/companion.ts';
import { DEFAULT_PORT } from '../src/protocol.ts';
import { defaultDataDir } from '../src/storage.ts';
import { detectResponsibleApp } from '../src/responsible-app.ts';
import { cameraRelayPortFromEnv } from '../src/camera/relay-client.ts';
import { webcamHttpPortFromEnv } from '../src/camera/mjpeg-server.ts';
import { webcamView } from './webcam-model.ts';
import type { WebcamWindowResult } from './webcam-model.ts';
import { platformFromNode } from '../src/actions/types.ts';
import { createAppCatalog, discoverInstalledApps } from '../src/apps/installed-apps.ts';
import { loadMacIcons } from '../src/apps/app-icons.ts';
import { createDeckService } from '../src/deck-service.ts';
import type { ApplyResponse } from '../src/deck-service.ts';
import { createPickedPaths } from '../src/picked-paths.ts';
import type { ActionParams } from '../src/action-catalog.ts';
import {
  MAX_ICON_REQUEST,
  addFailure,
  formatPairingCode,
  hashList,
  initialState,
  isDeviceId,
  isPickKind,
  pngDataUrl,
  portInUseMessage,
  statusLine,
  stringList,
} from './model.ts';
import type { AppEntry, AppState, PickKind, PickedPathView } from './model.ts';
import { clipboardSettingsView, parseClipboardSettingsInput, withClipboardSettings } from './clipboard-model.ts';
import { mergeRemoteInput, remoteInputView } from './remote-input-model.ts';
import type { RemoteInputSetResult } from './remote-input-model.ts';
import type { DeckExportResult, PreviewOutcome } from './model.ts';
import { encodeQr, qrRows } from '../src/profiles/qr.ts';
import { DECK_LIMITS } from '../src/profiles/bundle.ts';
import { electronNotifier, electronRelayClipboard } from './relay-electron.ts';
import { isRelayTarget, isTransferId, parseDroppedPaths, parseReceiveInput, relayView, withRelaySettings } from './relay-model.ts';
import type { RelayResult, RelayView } from './relay-model.ts';

const isMac = process.platform === 'darwin';
const ACCESSIBILITY_SETTINGS_URL = 'x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility';
const appRoot = app.getAppPath();
const RENDERER_HTML = join(appRoot, 'dist', 'app', 'renderer', 'index.html');
const RENDERER_URL = pathToFileURL(RENDERER_HTML).href;

// Optional isolation for development runs (keeps Electron's own cache out of the real profile).
const userDataOverride = process.env['MOBIDECK_ELECTRON_USER_DATA'];
if (userDataOverride) {
  app.setPath('userData', userDataOverride);
  // Isolated runs must not write into the real ~/Library/Logs/MobiDeck/main.log either.
  app.setPath('logs', join(userDataOverride, 'logs'));
}

// Launched from Finder/login, console output goes nowhere, so also keep a small log file
// (~/Library/Logs/MobiDeck/main.log on macOS, %APPDATA%\MobiDeck\logs on Windows). It records
// lifecycle events too, so "MobiDeck stopped" always has an explanation. One rotation at 1 MiB.
const LOG_MAX_BYTES = 1024 * 1024;
const logFile = join(app.getPath('logs'), 'main.log');
function writeLog(level: string, message: string): void {
  try {
    mkdirSync(dirname(logFile), { recursive: true });
    if (existsSync(logFile) && statSync(logFile).size > LOG_MAX_BYTES) renameSync(logFile, `${logFile}.1`);
    appendFileSync(logFile, `${new Date().toISOString()} ${level} ${message}\n`);
  } catch {
    // Logging must never take the app down.
  }
}

const logger: Logger = {
  info: (m) => {
    console.log(`[mobideck] ${m}`);
    writeLog('INFO ', m);
  },
  warn: (m) => {
    console.warn(`[mobideck] ${m}`);
    writeLog('WARN ', m);
  },
  error: (m) => {
    console.error(`[mobideck] ${m}`);
    writeLog('ERROR', m);
  },
};

process.on('uncaughtException', (error) => logger.error(`Uncaught exception: ${error.stack ?? error}`));
process.on('unhandledRejection', (reason) => logger.error(`Unhandled rejection: ${String(reason)}`));
for (const signal of ['SIGTERM', 'SIGINT', 'SIGHUP'] as const) {
  process.on(signal, () => {
    logger.warn(`Received ${signal}; quitting.`);
    app.quit();
  });
}
app.on('render-process-gone', (_event, _contents, details) => logger.error(`Window process gone: ${details.reason} (exit ${details.exitCode})`));
app.on('child-process-gone', (_event, details) => logger.error(`${details.type} process gone: ${details.reason} (exit ${details.exitCode})`));
app.on('will-quit', () => logger.info('Quit complete.'));

function configuredPort(): number {
  const raw = process.env['MOBIDECK_PORT'];
  const port = raw === undefined ? DEFAULT_PORT : Number(raw);
  return Number.isInteger(port) && port >= 1 && port <= 65535 ? port : DEFAULT_PORT;
}

const dataDir = defaultDataDir(); // same as the CLI: ~/.mobideck or $MOBIDECK_HOME
// "MobiDeck" when packaged; "Electron" for `npm run app` (that is what macOS lists then).
const responsibleApp = detectResponsibleApp();
const withResponsibleApp = (s: AppState): AppState => (responsibleApp ? { ...s, responsibleApp } : s);
let state: AppState = withResponsibleApp(initialState(configuredPort()));
const profilePath = join(dataDir, 'profile.json');
const platform = platformFromNode(process.platform);

// Deck editor: installed apps (scanned once per session) and the profile writer. Only paths from
// this process's own scan are ever accepted from the window.
const catalog = createAppCatalog(() => discoverInstalledApps({ platform, homeDir: homedir(), env: process.env }));
// "Open file or folder…": only paths this process's own open dialog returned, for 10 minutes.
const pickedPaths = createPickedPaths();
const deckService = createDeckService({
  // v1.4 decks: always the ACTIVE deck's file (read on every load/apply).
  get profilePath() {
    return companion?.profilePath ?? profilePath;
  },
  platform,
  findApp: (path) => catalog.find(path),
  findPickedPath: (path) => pickedPaths.find(path),
  // v1.6 "Send to …" keys: a target is chosen from the computers the phone is connected to now.
  peers: () => companion?.relay.peers() ?? [],
  imageHashes: () => companion?.layout().images.byKey ?? new Map<string, string>(),
});
const appIcons = new Map<string, string | null>(); // path → data URL (null: no icon)
let iconQueue: Promise<unknown> = Promise.resolve();
let companion: CompanionHandle | undefined;
let tray: Tray | undefined;
let win: BrowserWindow | undefined;
/** v1.5 "MobiDeck Webcam": the phone's video, for OBS Window Capture. Open = camera demand. */
let webcamWin: BrowserWindow | undefined;
let stripPreviewActive = false;

function accessibilityState(): AppState['accessibility'] {
  if (!isMac) return 'not-applicable';
  return systemPreferences.isTrustedAccessibilityClient(false) ? 'allowed' : 'not-allowed';
}

function refreshDevices(): void {
  if (!companion) return;
  state.devices = companion.devices().map((d) => ({ deviceId: d.deviceId, deviceName: d.deviceName, connected: d.connected, lastSeenAt: d.lastSeenAt }));
}

/** Recomputes derived fields, then updates the tray menu and the window. */
function publish(): void {
  refreshDevices();
  state.accessibility = accessibilityState();
  rebuildTrayMenu();
  if (win && !win.isDestroyed()) win.webContents.send('mobideck:state', state);
}

async function startOrRetry(): Promise<void> {
  if (companion) return;
  state = { ...withResponsibleApp(initialState(configuredPort())), failures: state.failures };
  publish();
  try {
    companion = await startCompanion({
      dataDir,
      port: state.port,
      exampleProfilePath: join(appRoot, 'examples', 'profile.example.json'),
      logger,
      // Development runs can stay invisible to phones on the network (no mDNS announcement).
      ...(process.env['MOBIDECK_NO_MDNS'] === '1' ? { advertise: false } : {}),
      ...(responsibleApp ? { responsibleApp } : {}),
      // v1.5: phone-as-webcam relay to the macOS Camera Extension (always on for macOS).
      // MOBIDECK_CAMERA_PORT points development runs at a fake extension instead of 7719.
      ...(isMac ? { camera: { port: cameraRelayPortFromEnv() } } : {}),
      // The "OBS route": a loopback-only MJPEG stream + page on 127.0.0.1:7720
      // (MOBIDECK_WEBCAM_HTTP_PORT overrides it). If the port is taken, only that route is off.
      ...(isMac ? { webcamHttp: { port: webcamHttpPortFromEnv(), placeholderJpegPath: join(appRoot, 'assets', 'webcam-placeholder.jpg') } } : {}),
      // v1.6: clipboard (text and images) and files between computers, through the phone.
      relay: { home: homedir(), clipboard: electronRelayClipboard, notify: electronNotifier((m) => logger.info(m)), pickFiles: pickFilesToSend },
      events: {
        pairingCodeChanged: (code) => {
          state.pairingCode = code;
          refreshPairingQr();
          publish();
        },
        devicePaired: () => publish(),
        deviceRevoked: () => publish(),
        connectionsChanged: () => {
          publish();
          notifyStripChanged(); // the preview shows whether the strip is following the frontmost app
        },
        keyFailed: (failure) => {
          state.failures = addFailure(state.failures, { keyId: failure.keyId, message: failure.message, at: failure.at.toISOString() });
          publish();
        },
        accessibilityBlocked: () => publish(),
        configError: (message) => {
          state.configWarning = message;
          publish();
          notifyDeckChanged();
        },
        layoutApplied: () => notifyDeckChanged(),
        stripChanged: () => notifyStripChanged(),
        configReloaded: () => {
          delete state.configWarning;
          publish();
        },
        profilesChanged: () => {
          if (companion) state.profilePath = companion.profilePath;
          publish();
          notifyProfilesChanged();
        },
        cameraChanged: () => notifyWebcamChanged(),
        relayChanged: () => scheduleRelayPush(),
      },
    });
    if (stripPreviewActive) companion.holdStripPreview(true);
    if (webcamWin && !webcamWin.isDestroyed()) {
      companion.setWebcamWindowOpen(true);
      reloadWebcamWindow(); // the stream it showed ended with the previous companion
    }
    state.status = 'running';
    state.serverName = companion.serverName;
    state.port = companion.port;
    state.addresses = companion.addresses().map((a) => `${a}:${companion!.port}`);
    state.pairingCode = companion.pairingCode;
    state.profilePath = companion.profilePath;
    refreshPairingQr();
  } catch (error) {
    if (error instanceof CompanionStartError && error.code === 'PORT_IN_USE') {
      state.status = 'port-in-use';
      state.problem = portInUseMessage(state.port);
    } else if (error instanceof CompanionStartError && error.code === 'CONFIG_INVALID') {
      state.status = 'config-error';
      state.problem = error.message;
    } else {
      state.status = 'error';
      state.problem = error instanceof Error ? error.message : String(error);
    }
    logger.error(state.problem);
    showWindow();
  }
  publish();
  notifyWebcamChanged();
  notifyRelayChanged();
}

// ---- v1.6: "Send to another computer" and "Receive" ----

function currentRelayView(): RelayView | undefined {
  if (!companion) return undefined;
  return relayView(companion.relay.peers(), companion.relay.transfers(), companion.relaySettings());
}

function notifyRelayChanged(): void {
  if (win && !win.isDestroyed()) win.webContents.send('mobideck:relay', currentRelayView());
}

/** Progress changes with every chunk: the window gets at most ~4 updates a second. */
let relayPushTimer: ReturnType<typeof setTimeout> | undefined;
function scheduleRelayPush(): void {
  if (relayPushTimer !== undefined) return;
  relayPushTimer = setTimeout(() => {
    relayPushTimer = undefined;
    notifyRelayChanged();
  }, 250);
}

/** The native picker for a `sendFiles` key or the card's "Choose…" button. */
async function pickFilesToSend(): Promise<string[] | undefined> {
  const options: Electron.OpenDialogOptions = {
    title: 'Send to another computer',
    buttonLabel: 'Send',
    // Windows (and Linux) can't pick files and folders in one dialog: files there; folders by drag and drop.
    properties: isMac ? ['openFile', 'openDirectory', 'multiSelections'] : ['openFile', 'multiSelections'],
  };
  if (isMac) app.focus({ steal: true }); // a key press on the phone: bring the dialog to the front
  const result = win && !win.isDestroyed() && win.isVisible() ? await dialog.showOpenDialog(win, options) : await dialog.showOpenDialog(options);
  return result.canceled || result.filePaths.length === 0 ? undefined : result.filePaths;
}

const relayNotRunning: RelayResult = { ok: false, message: 'MobiDeck is not running.' };

function registerRelayIpc(): void {
  ipcMain.handle('mobideck:relay-get', (event) => (fromOurWindow(event) ? currentRelayView() : undefined));
  ipcMain.handle('mobideck:relay-send-paths', async (event, paths: unknown, to: unknown): Promise<RelayResult> => {
    if (!fromOurWindow(event) || !companion) return relayNotRunning;
    const list = parseDroppedPaths(paths);
    if (!list || !isRelayTarget(to)) return { ok: false, message: 'That could not be sent.' };
    const outcome = await companion.relay.sendPaths(list, to);
    return outcome.ok ? { ok: true, ...(outcome.message ? { message: outcome.message } : {}) } : { ok: false, message: outcome.message };
  });
  ipcMain.handle('mobideck:relay-pick-send', async (event, to: unknown): Promise<RelayResult> => {
    if (!fromOurWindow(event) || !companion) return relayNotRunning;
    if (!isRelayTarget(to)) return { ok: false, message: 'Choose a computer first.' };
    const paths = await pickFilesToSend();
    if (!paths || !companion) return { ok: true };
    const outcome = await companion.relay.sendPaths(paths, to);
    return outcome.ok ? { ok: true, ...(outcome.message ? { message: outcome.message } : {}) } : { ok: false, message: outcome.message };
  });
  ipcMain.handle('mobideck:relay-send-clipboard', async (event, to: unknown): Promise<RelayResult> => {
    if (!fromOurWindow(event) || !companion) return relayNotRunning;
    if (!isRelayTarget(to)) return { ok: false, message: 'Choose a computer first.' };
    const outcome = await companion.relay.sendClipboard(to);
    return outcome.ok ? { ok: true, ...(outcome.message ? { message: outcome.message } : {}) } : { ok: false, message: outcome.message };
  });
  ipcMain.handle('mobideck:relay-cancel', (event, id: unknown) => (fromOurWindow(event) && companion && isTransferId(id) ? companion.relay.cancel(id) : false));
  ipcMain.handle('mobideck:relay-reveal', (event, id: unknown) => {
    if (!fromOurWindow(event) || !companion || !isTransferId(id)) return false;
    // Only a path this process itself sent or saved; never one named by the window.
    const path = companion.relay.revealPath(id);
    if (!path) return false;
    shell.showItemInFolder(path);
    return true;
  });
  ipcMain.handle('mobideck:relay-set-receive', (event, value: unknown) => {
    const next = parseReceiveInput(value);
    if (!fromOurWindow(event) || !companion || !next) return currentRelayView();
    companion.setSettings(withRelaySettings(companion.settings(), next));
    logger.info(`Receiving from other computers: files ${next.receiveFiles ? 'on' : 'off'}, clipboard ${next.receiveClipboard ? 'on' : 'off'}.`);
    return currentRelayView();
  });
  ipcMain.handle('mobideck:relay-change-dir', async (event) => {
    if (!fromOurWindow(event) || !companion) return currentRelayView();
    const options: Electron.OpenDialogOptions = { title: 'Save received files in', buttonLabel: 'Choose', properties: ['openDirectory', 'createDirectory'], defaultPath: companion.relaySettings().downloadDir };
    const result = win && !win.isDestroyed() ? await dialog.showOpenDialog(win, options) : await dialog.showOpenDialog(options);
    const dir = result.canceled ? undefined : result.filePaths[0];
    if (dir && companion) {
      try {
        companion.setSettings(withRelaySettings(companion.settings(), { downloadDir: dir }));
        logger.info(`Received files now go to ${dir}.`);
      } catch (error) {
        logger.warn(`Cannot use ${dir} for received files: ${(error as Error).message}`);
      }
    }
    return currentRelayView();
  });
}

/** v1.5: the read-only "Webcam" card (its own channel: it updates about once a second while streaming). */
function notifyWebcamChanged(): void {
  if (win && !win.isDestroyed()) win.webContents.send('mobideck:webcam', webcamView(companion?.cameraStatus()));
}

/** Opens (or brings forward) the "MobiDeck Webcam" window: the loopback page, letterboxed on black. */
function openWebcamWindow(): WebcamWindowResult {
  if (webcamWin && !webcamWin.isDestroyed()) {
    webcamWin.show();
    webcamWin.focus();
    return { ok: true };
  }
  const url = companion?.cameraStatus()?.streamUrl;
  if (!companion || !url) return { ok: false, message: 'The local webcam stream is not running (is port 7720 in use?).' };
  const target = new BrowserWindow({
    width: 1280,
    height: 720,
    useContentSize: true,
    minWidth: 320,
    minHeight: 180,
    resizable: true,
    fullscreenable: true,
    title: 'MobiDeck Webcam',
    backgroundColor: '#000000',
    autoHideMenuBar: true,
    // macOS: no title bar (the window buttons appear on hover); the page itself is draggable.
    ...(isMac ? { frame: false, titleBarStyle: 'customButtonsOnHover' as const } : {}),
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webviewTag: false,
      spellcheck: false,
    },
  });
  webcamWin = target;
  target.removeMenu();
  target.setAspectRatio(16 / 9);
  // OBS Window Capture finds the window by this title; the page can't change it.
  target.on('page-title-updated', (event) => event.preventDefault());
  target.on('closed', () => {
    if (webcamWin === target) webcamWin = undefined;
    companion?.setWebcamWindowOpen(false);
    notifyWebcamChanged();
  });
  companion.setWebcamWindowOpen(true);
  void target.loadURL(url).catch((error: unknown) => logger.warn(`Webcam window: ${(error as Error).message}`));
  notifyWebcamChanged();
  return { ok: true };
}

function reloadWebcamWindow(): void {
  const url = companion?.cameraStatus()?.streamUrl;
  if (webcamWin && !webcamWin.isDestroyed() && url) void webcamWin.loadURL(url).catch(() => undefined);
}

function notifyDeckChanged(): void {
  if (win && !win.isDestroyed()) win.webContents.send('mobideck:deck-changed');
}

function notifyStripChanged(): void {
  if (win && !win.isDestroyed()) win.webContents.send('mobideck:strip-changed');
}

/** Icons for the picker: real app icons, extracted lazily in small batches and cached. */
async function appIconsFor(paths: string[]): Promise<Record<string, string>> {
  const wanted = paths.filter((p) => catalog.find(p) !== undefined);
  const missing = wanted.filter((p) => !appIcons.has(p));
  if (missing.length > 0) {
    // One extraction at a time, so scrolling through the list can't fan out into many processes.
    const job = iconQueue.then(async () => {
      const todo = missing.filter((p) => !appIcons.has(p));
      if (todo.length === 0) return;
      if (isMac) {
        // NOT app.getFileIcon: on macOS it returns a generic placeholder for .app bundles, and
        // size "large" is unsupported there (it crashes Electron).
        const icons = await loadMacIcons(todo);
        for (const p of todo) appIcons.set(p, icons.has(p) ? pngDataUrl(icons.get(p)!) : null);
      } else {
        for (const p of todo) {
          try {
            const image = await app.getFileIcon(p, { size: 'large' });
            appIcons.set(p, image.isEmpty() ? null : image.toDataURL());
          } catch {
            appIcons.set(p, null);
          }
        }
      }
    });
    iconQueue = job.catch(() => undefined);
    await job.catch(() => undefined);
  }
  const out: Record<string, string> = {};
  for (const p of wanted) {
    const url = appIcons.get(p);
    if (url) out[p] = url;
  }
  return out;
}

/** Key images and Touch strip images (incl. the frontmost app's icon) that phones currently get. */
function keyImagesFor(hashes: string[]): Record<string, string> {
  const out: Record<string, string> = {};
  if (!companion) return out;
  for (const hash of hashes) {
    const png = companion.imageBytes(hash);
    if (png) out[hash] = pngDataUrl(png);
  }
  return out;
}

async function listApps(refresh: boolean): Promise<AppEntry[]> {
  try {
    return (await catalog.list(refresh)).map((a) => ({ name: a.name, path: a.path }));
  } catch (error) {
    logger.warn(`Could not list installed apps: ${(error as Error).message}`);
    return [];
  }
}

/** The single entry point for edits, from the window (IPC) and the dev hook alike. */
async function applyEdit(request: unknown, revision: unknown): Promise<ApplyResponse> {
  // An app path is only valid once this process has scanned it.
  await listApps(false);
  return deckService.apply(request, revision);
}

/** Native open dialog; the result is remembered as the only path a key may be made from. */
async function pickPath(kind: PickKind): Promise<PickedPathView | undefined> {
  const options: Electron.OpenDialogOptions = {
    title: kind === 'folder' ? 'Choose a folder for the key' : 'Choose a file for the key',
    buttonLabel: 'Choose',
    properties: [kind === 'folder' ? 'openDirectory' : 'openFile'],
  };
  const result = win && !win.isDestroyed() ? await dialog.showOpenDialog(win, options) : await dialog.showOpenDialog(options);
  const path = result.canceled ? undefined : result.filePaths[0];
  return path === undefined ? undefined : rememberPickedPath(path);
}

function rememberPickedPath(path: string): PickedPathView | undefined {
  let isDirectory: boolean;
  try {
    isDirectory = statSync(path).isDirectory();
  } catch {
    return undefined;
  }
  pickedPaths.remember({ path, isDirectory });
  return { path, name: basename(path), isDirectory };
}

function rebuildTrayMenu(): void {
  if (!tray) return;
  const template: MenuItemConstructorOptions[] = [
    { label: statusLine(state), enabled: false },
    { type: 'separator' },
    { label: state.status === 'running' ? `Show pairing code (${formatPairingCode(state.pairingCode)})…` : 'Show MobiDeck…', click: showWindow },
    { label: 'Edit deck…', click: showWindow },
    { label: 'Open profile.json', click: () => void shell.openPath(companion?.profilePath ?? profilePath) },
    { label: 'Reveal config folder', click: () => shell.showItemInFolder(companion?.profilePath ?? profilePath) },
    { type: 'separator' },
    {
      label: 'Start at login',
      type: 'checkbox',
      checked: app.getLoginItemSettings().openAtLogin,
      click: (item) => {
        app.setLoginItemSettings({ openAtLogin: item.checked });
        rebuildTrayMenu();
      },
    },
    { type: 'separator' },
    { label: 'Quit MobiDeck', role: 'quit' },
  ];
  tray.setContextMenu(Menu.buildFromTemplate(template));
  tray.setToolTip(`MobiDeck — ${statusLine(state)}`);
}

function createTray(): void {
  const image = isMac
    ? nativeImage.createFromPath(join(appRoot, 'assets', 'trayTemplate.png')) // @2x is picked up automatically
    : nativeImage.createFromPath(join(appRoot, 'assets', 'tray.png'));
  if (isMac) image.setTemplateImage(true);
  tray = new Tray(image);
  if (!isMac) tray.on('click', showWindow); // Windows: left click opens the window, right click the menu
  rebuildTrayMenu();
}

function showWindow(): void {
  if (win && !win.isDestroyed()) {
    win.show();
    win.focus();
    return;
  }
  win = new BrowserWindow({
    width: 960,
    height: 680,
    minWidth: 720,
    minHeight: 560,
    resizable: true,
    maximizable: true,
    fullscreenable: false,
    show: false,
    title: 'MobiDeck',
    backgroundColor: '#0B0E13',
    autoHideMenuBar: true,
    webPreferences: {
      preload: join(appRoot, 'dist', 'app', 'preload.cjs'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webviewTag: false,
      spellcheck: false,
    },
  });
  win.removeMenu();
  win.once('ready-to-show', () => {
    win?.show();
    if (isMac) app.focus({ steal: true });
  });
  // Accessibility can be granted while the window is open; re-check whenever it gets focus.
  win.on('focus', publish);
  win.on('closed', () => {
    win = undefined;
    // The preview can't be seen any more: stop following the frontmost app for it.
    stripPreviewActive = false;
    companion?.holdStripPreview(false);
  });
  void win.loadFile(RENDERER_HTML);
}

/** IPC is only accepted from our own page (not from anything that might get navigated in). */
function fromOurWindow(event: IpcMainInvokeEvent): boolean {
  return event.senderFrame?.url === RENDERER_URL;
}

function registerIpc(): void {
  ipcMain.handle('mobideck:get-state', (event) => (fromOurWindow(event) ? state : undefined));
  ipcMain.handle('mobideck:revoke', (event, deviceId: unknown) => {
    if (!fromOurWindow(event) || !companion || !isDeviceId(deviceId)) return false;
    const removed = companion.revoke(deviceId);
    publish();
    return removed;
  });
  ipcMain.handle('mobideck:grant-accessibility', async (event) => {
    if (!fromOurWindow(event) || !isMac) return;
    // Adds MobiDeck to the Accessibility list (and shows the system prompt), then opens the pane.
    systemPreferences.isTrustedAccessibilityClient(true);
    await shell.openExternal(ACCESSIBILITY_SETTINGS_URL);
  });
  ipcMain.handle('mobideck:retry', async (event) => {
    if (!fromOurWindow(event)) return;
    await startOrRetry();
  });
  ipcMain.handle('mobideck:get-deck', (event) => (fromOurWindow(event) ? deckService.load() : undefined));
  ipcMain.handle('mobideck:apply-edit', async (event, request: unknown, revision: unknown) => {
    if (!fromOurWindow(event)) return { ok: false, message: 'Not allowed.' };
    return applyEdit(request, revision); // fully validated in deckService.apply
  });
  ipcMain.handle('mobideck:list-apps', async (event, refresh: unknown) => (fromOurWindow(event) ? listApps(refresh === true) : []));
  ipcMain.handle('mobideck:get-app-icons', async (event, paths: unknown) => {
    const list = stringList(paths, MAX_ICON_REQUEST);
    return fromOurWindow(event) && list ? appIconsFor(list) : {};
  });
  ipcMain.handle('mobideck:get-key-images', (event, hashes: unknown) => {
    const list = hashList(hashes);
    return fromOurWindow(event) && list ? keyImagesFor(list) : {};
  });
  ipcMain.handle('mobideck:get-strip', (event) => (fromOurWindow(event) ? companion?.stripPreview() : undefined));
  ipcMain.handle('mobideck:strip-preview', (event, active: unknown) => {
    if (!fromOurWindow(event)) return;
    stripPreviewActive = active === true;
    companion?.holdStripPreview(stripPreviewActive);
    notifyStripChanged();
  });
  ipcMain.handle('mobideck:list-actions', (event) => (fromOurWindow(event) ? deckService.actionCatalog() : undefined));
  ipcMain.handle('mobideck:pick-path', async (event, kind: unknown) => (fromOurWindow(event) && isPickKind(kind) ? pickPath(kind) : undefined));
  ipcMain.handle('mobideck:open-profile', async (event) => {
    if (!fromOurWindow(event)) return;
    await shell.openPath(companion?.profilePath ?? profilePath);
  });
  // v1.4 (T2) multi-step editor: views only; the steps are built and checked in deckService.
  ipcMain.handle('mobideck:multistep-load', (event, keyId: unknown, gesture: unknown) =>
    fromOurWindow(event) ? deckService.keySteps(keyId, gesture) : { ok: false, message: 'Not allowed.' });
  ipcMain.handle('mobideck:multistep-describe', (event, step: unknown) =>
    fromOurWindow(event) ? deckService.describeStep(step) : { ok: false, message: 'Not allowed.' });
  // v1.4 (T4) clipboard history switch. Only this window can turn it on; never part of a deck.
  ipcMain.handle('mobideck:clipboard-get-settings', (event) => (fromOurWindow(event) ? clipboardSettingsView(companion?.settings()) : undefined));
  ipcMain.handle('mobideck:clipboard-set-settings', (event, value: unknown) => {
    const next = parseClipboardSettingsInput(value);
    if (!fromOurWindow(event) || !companion || !next) return clipboardSettingsView(companion?.settings());
    companion.setSettings(withClipboardSettings(companion.settings(), next));
    logger.info(`Clipboard history ${next.enabled ? `on (last ${next.maxItems} items, memory only)` : 'off'}.`);
    return clipboardSettingsView(companion.settings());
  });
  // v1.4 T5: the "Remote input" switch and pointer speed (machine settings; never part of a deck).
  ipcMain.handle('mobideck:remote-input-get', (event) => (fromOurWindow(event) && companion ? remoteInputView(companion.settings().remoteInput) : undefined));
  ipcMain.handle('mobideck:remote-input-set', (event, request: unknown): RemoteInputSetResult => {
    if (!fromOurWindow(event) || !companion) return { ok: false, message: 'MobiDeck is not running.' };
    const merged = mergeRemoteInput(companion.settings(), request);
    if (!merged.ok) return merged;
    companion.setSettings(merged.settings);
    logger.info(`Remote input ${merged.settings.remoteInput.enabled ? 'enabled' : 'disabled'} (pointer speed ${merged.settings.remoteInput.pointerSpeed})`);
    return { ok: true, view: remoteInputView(merged.settings.remoteInput) };
  });
  ipcMain.handle('mobideck:webcam-get', (event) => (fromOurWindow(event) ? webcamView(companion?.cameraStatus()) : undefined));
  ipcMain.handle('mobideck:webcam-window', (event): WebcamWindowResult => (fromOurWindow(event) ? openWebcamWindow() : { ok: false, message: 'Not allowed.' }));
  ipcMain.handle('mobideck:webcam-copy-url', (event) => {
    const url = companion?.cameraStatus()?.streamUrl;
    if (!fromOurWindow(event) || !url) return false;
    clipboard.writeText(url);
    return true;
  });
  registerProfileIpc();
  registerRelayIpc();
}

// ---- v1.4 decks: switch / create / rename / duplicate / delete / export / import (track T6) ----

function notifyProfilesChanged(): void {
  if (win && !win.isDestroyed()) win.webContents.send('mobideck:profiles-changed');
}

/** The QR of the pairing link; regenerated whenever the code rotates (codes stay single-use). */
function refreshPairingQr(): void {
  const uri = companion?.pairingUri();
  if (!uri) {
    delete state.pairingQr;
    return;
  }
  const code = encodeQr(uri);
  state.pairingQr = { size: code.size, rows: qrRows(code) };
}

const NOT_RUNNING = { ok: false as const, message: 'MobiDeck is not running.' };

async function exportProfile(id: unknown): Promise<DeckExportResult> {
  if (!companion) return NOT_RUNNING;
  const exported = await companion.profiles.exportDeck(id);
  if (!exported.ok) return exported;
  const options = {
    title: 'Export deck',
    defaultPath: join(app.getPath('documents'), exported.fileName),
    filters: [{ name: 'MobiDeck deck', extensions: ['json'] }],
  };
  const choice = win && !win.isDestroyed() ? await dialog.showSaveDialog(win, options) : await dialog.showSaveDialog(options);
  if (choice.canceled || !choice.filePath) return { ok: false, cancelled: true };
  writeFileSync(choice.filePath, exported.text, { mode: 0o600 });
  logger.info(`Exported a deck to ${choice.filePath} (${exported.images} images).`);
  return { ok: true, path: choice.filePath, images: exported.images, warnings: exported.warnings };
}

/** Only files the user picked in OUR open dialog are read; nothing in them is run or saved here. */
async function pickDeckImport(): Promise<PreviewOutcome | undefined> {
  if (!companion) return NOT_RUNNING;
  const options = {
    title: 'Import deck',
    properties: ['openFile' as const],
    filters: [{ name: 'MobiDeck deck', extensions: ['json', 'mobideck'] }],
  };
  const choice = win && !win.isDestroyed() ? await dialog.showOpenDialog(win, options) : await dialog.showOpenDialog(options);
  const path = choice.filePaths[0];
  if (choice.canceled || !path) return undefined;
  try {
    const size = statSync(path).size;
    if (size > DECK_LIMITS.maxFileBytes) return { ok: false, message: `That file is larger than ${DECK_LIMITS.maxFileBytes / (1024 * 1024)} MiB; it is not a MobiDeck deck.` };
    return companion.profiles.previewImport(readFileSync(path, 'utf8'));
  } catch (error) {
    return { ok: false, message: `Cannot read ${basename(path)}: ${(error as Error).message}` };
  }
}

function registerProfileIpc(): void {
  ipcMain.handle('mobideck:profiles-get', (event) => (fromOurWindow(event) ? companion?.profiles.view() : undefined));
  ipcMain.handle('mobideck:profiles-create', (event, name: unknown) => (fromOurWindow(event) && companion ? companion.profiles.create(name) : NOT_RUNNING));
  ipcMain.handle('mobideck:profiles-duplicate', (event, id: unknown, name: unknown) =>
    fromOurWindow(event) && companion ? companion.profiles.duplicate(id, name) : NOT_RUNNING,
  );
  ipcMain.handle('mobideck:profiles-rename', (event, id: unknown, name: unknown) => (fromOurWindow(event) && companion ? companion.profiles.rename(id, name) : NOT_RUNNING));
  ipcMain.handle('mobideck:profiles-delete', async (event, id: unknown) => (fromOurWindow(event) && companion ? companion.profiles.remove(id) : NOT_RUNNING));
  ipcMain.handle('mobideck:profiles-select', async (event, id: unknown) => (fromOurWindow(event) && companion ? companion.profiles.select(id) : NOT_RUNNING));
  ipcMain.handle('mobideck:profiles-export', async (event, id: unknown) => (fromOurWindow(event) ? exportProfile(id) : NOT_RUNNING));
  ipcMain.handle('mobideck:profiles-import-pick', async (event) => (fromOurWindow(event) ? pickDeckImport() : undefined));
  ipcMain.handle('mobideck:profiles-import-commit', (event, token: unknown, acceptRisky: unknown) =>
    fromOurWindow(event) && companion ? companion.profiles.commitImport(token, acceptRisky === true) : NOT_RUNNING,
  );
}

function hardenWebContents(): void {
  session.defaultSession.setPermissionRequestHandler((_wc, _permission, callback) => callback(false));
  app.on('web-contents-created', (_event, contents) => {
    contents.setWindowOpenHandler(() => ({ action: 'deny' }));
    contents.on('will-navigate', (event) => event.preventDefault());
    contents.on('will-redirect', (event) => event.preventDefault());
    contents.on('will-attach-webview', (event) => event.preventDefault());
  });
}

async function captureForDevelopment(path: string, pickerPath: string | undefined, stripPath: string | undefined): Promise<void> {
  // Development aid only: MOBIDECK_DEV_SCREENSHOT=<file.png> saves the rendered window;
  // MOBIDECK_DEV_PICKER_SCREENSHOT=<file.png> also opens the app picker and saves that;
  // MOBIDECK_DEV_STRIP_SCREENSHOT=<file.png> switches to the Touch strip tab and saves that.
  showWindow();
  const target = win!;
  await new Promise<void>((resolve) => (target.webContents.isLoading() ? target.webContents.once('did-finish-load', () => resolve()) : resolve()));
  await new Promise((r) => setTimeout(r, 2500));
  const { writeFileSync } = await import('node:fs');
  writeFileSync(path, (await target.webContents.capturePage()).toPNG());
  logger.info(`Saved window capture to ${path} (window id ${target.getMediaSourceId()})`);
  if (pickerPath) {
    await target.webContents.executeJavaScript("document.getElementById('add-app')?.click()");
    await new Promise((r) => setTimeout(r, 3500));
    writeFileSync(pickerPath, (await target.webContents.capturePage()).toPNG());
    logger.info(`Saved picker capture to ${pickerPath}`);
    await target.webContents.executeJavaScript("document.getElementById('picker-close')?.click()");
  }
  await captureActionPickerForDevelopment(target);
  await captureMultiStepForDevelopment(target);
  if (stripPath) {
    await target.webContents.executeJavaScript("document.getElementById('tab-strip')?.click()");
    await new Promise((r) => setTimeout(r, Number(process.env['MOBIDECK_DEV_STRIP_WAIT_MS'] ?? 2500) || 2500));
    writeFileSync(stripPath, (await target.webContents.capturePage()).toPNG());
    logger.info(`Saved Touch strip capture to ${stripPath}`);
  }
}

/**
 * Development aid only: MOBIDECK_DEV_ACTIONS_SCREENSHOT=<png> (picker on the Actions tab),
 * MOBIDECK_DEV_FORM_SCREENSHOT=<png> (shortcut recorder after a simulated ⌘⇧4 keydown) and
 * MOBIDECK_DEV_ICONS_SCREENSHOT=<png> (icon chooser for the first key of the first page).
 */
async function captureActionPickerForDevelopment(target: BrowserWindow): Promise<void> {
  const { writeFileSync } = await import('node:fs');
  const js = (code: string): Promise<unknown> => target.webContents.executeJavaScript(code);
  const settle = (): Promise<void> => new Promise((r) => setTimeout(r, 900));
  const save = async (path: string, what: string): Promise<void> => {
    writeFileSync(path, (await target.webContents.capturePage()).toPNG());
    logger.info(`Saved ${what} capture to ${path}`);
  };
  const actionsPath = process.env['MOBIDECK_DEV_ACTIONS_SCREENSHOT'];
  const formPath = process.env['MOBIDECK_DEV_FORM_SCREENSHOT'];
  const iconsPath = process.env['MOBIDECK_DEV_ICONS_SCREENSHOT'];
  if (actionsPath || formPath) {
    await js("document.getElementById('add-app')?.click()");
    await settle();
    await js("document.getElementById('picker-tab-actions')?.click()");
    await settle();
    if (actionsPath) await save(actionsPath, 'Actions tab');
    if (formPath) {
      await js("document.querySelector('[data-entry=\"shortcut\"]')?.click()");
      await settle();
      await js(`(() => {
        const r = document.getElementById('shortcut-recorder');
        r?.focus();
        r?.dispatchEvent(new KeyboardEvent('keydown', { key: '4', code: 'Digit4', metaKey: true, shiftKey: true, bubbles: true, cancelable: true }));
      })()`);
      await settle();
      await save(formPath, 'shortcut form');
    }
    await js("document.getElementById('picker-close')?.click()");
    await settle();
  }
  if (iconsPath) {
    await js("document.querySelector('#grid .slot:not(.empty)')?.click()");
    await settle();
    await js("document.getElementById('pop-icon')?.click()");
    await settle();
    await save(iconsPath, 'icon chooser');
    await js("document.getElementById('icon-close')?.click()");
  }
}

/**
 * Development aid only (never in a packaged app): MOBIDECK_DEV_PICK_PATH=<path> acts as if the
 * open dialog had returned that path; MOBIDECK_DEV_ADD_ACTIONS='[{"entryId":"mute"},…]' then
 * adds catalogue actions through exactly the path the window's Actions tab uses (applyEdit).
 */
async function addActionsForDevelopment(json: string): Promise<void> {
  const pick = process.env['MOBIDECK_DEV_PICK_PATH'];
  if (pick) logger.info(`Dev: picked path ${pick} → ${JSON.stringify(rememberPickedPath(pick))}`);
  // Items are catalogue entries ({ entryId, params?, slot? }) or any other window request
  // ({ kind: 'setIcon', … }); all go through applyEdit, i.e. the full IPC validation.
  let list: Array<{ entryId?: string; params?: ActionParams; slot?: number; kind?: string }>;
  try {
    list = JSON.parse(json);
  } catch (error) {
    return logger.error(`Dev: MOBIDECK_DEV_ADD_ACTIONS is not JSON: ${(error as Error).message}`);
  }
  for (const item of list) {
    const deck = deckService.load();
    if (!deck.ok) return logger.error(`Dev: ${deck.message}`);
    const pageId = deck.deck.pages[0]!.id;
    const request = item.kind
      ? item
      : { kind: 'addAction', pageId, entryId: item.entryId, params: item.params ?? {}, ...(item.slot === undefined ? {} : { slot: item.slot }) };
    const result = await applyEdit(request, deck.deck.revision);
    logger.info(`Dev: ${item.kind ?? `add action ${item.entryId}`} → ${result.ok ? `key ${result.keyId} on ${result.pageId}` : result.message}`);
  }
}

/**
 * Development aid only (never in a packaged app): MOBIDECK_DEV_ADD_APPS="Calculator,Notes" adds
 * those installed apps through exactly the path the window's picker uses (applyEdit).
 */
async function addAppsForDevelopment(names: string[]): Promise<void> {
  const apps = await listApps(false);
  logger.info(`Dev: ${apps.length} installed apps found`);
  for (const name of names) {
    const found = apps.find((a) => a.name.toLowerCase() === name.toLowerCase());
    if (!found) {
      logger.warn(`Dev: no installed app named "${name}"`);
      continue;
    }
    const deck = deckService.load();
    if (!deck.ok) return logger.error(`Dev: ${deck.message}`);
    const pageId = deck.deck.pages[0]!.id;
    const result = await applyEdit({ kind: 'addApp', pageId, appPath: found.path }, deck.deck.revision);
    logger.info(`Dev: add "${found.name}" (${found.path}) → ${result.ok ? `key ${result.keyId} on ${result.pageId}` : result.message}`);
  }
}

if (!app.requestSingleInstanceLock()) {
  writeLog('INFO ', 'Another MobiDeck is already running; handing over to it and exiting.');
  app.quit();
} else {
  app.on('second-instance', showWindow);
  // Keep running in the tray when the window closes.
  app.on('window-all-closed', () => {});
  let quitting = false;
  app.on('before-quit', (event) => {
    if (!quitting) logger.info('Quitting (menu Quit, Cmd-Q, logout/shutdown, or a signal).');
    if (quitting || !companion) return;
    // Close phone connections and the mDNS announcement cleanly before exiting.
    event.preventDefault();
    quitting = true;
    void companion.stop().finally(() => app.exit(0));
  });

  void app.whenReady().then(async () => {
    logger.info(`MobiDeck ${app.getVersion()} starting (pid ${process.pid}, ${app.isPackaged ? 'packaged' : 'dev'}, log ${logFile}).`);
    if (isMac) app.dock?.hide();
    hardenWebContents();
    registerIpc();
    createTray();
    await startOrRetry();
    const devApps = process.env['MOBIDECK_DEV_ADD_APPS'];
    if (devApps && !app.isPackaged) {
      await new Promise((r) => setTimeout(r, Number(process.env['MOBIDECK_DEV_ADD_APPS_AFTER_MS'] ?? 0) || 0));
      await addAppsForDevelopment(devApps.split(',').map((n) => n.trim()).filter(Boolean));
    }
    const devActions = process.env['MOBIDECK_DEV_ADD_ACTIONS'];
    if (devActions && !app.isPackaged) {
      await new Promise((r) => setTimeout(r, Number(process.env['MOBIDECK_DEV_ADD_ACTIONS_AFTER_MS'] ?? 0) || 0));
      await addActionsForDevelopment(devActions);
    }
    const screenshot = process.env['MOBIDECK_DEV_SCREENSHOT'];
    if (screenshot && process.env['MOBIDECK_DEV_STRIP_SCREENSHOT'] && companion) {
      // Learn the real frontmost app before our own window takes focus (MobiDeck itself is ignored).
      companion.holdStripPreview(true);
      await new Promise((r) => setTimeout(r, 1500));
    }
    if (screenshot) await captureForDevelopment(screenshot, process.env['MOBIDECK_DEV_PICKER_SCREENSHOT'], process.env['MOBIDECK_DEV_STRIP_SCREENSHOT']);
    const captureDir = process.env['MOBIDECK_DEV_CAPTURE_DIR'];
    if (captureDir && !app.isPackaged) {
      await captureTabsForDevelopment(captureDir);
      app.quit();
    }
  });
}

/**
 * Development aid only (never in a packaged app): MOBIDECK_DEV_CAPTURE_DIR=<dir> saves every visible
 * tab at 720×560, 960×680 and 1440×900 content size (<tab>-<w>x<h>.png), the Deck tab with the
 * Auto-switch panel and the help open (deck-open-…), the key popover, the key picker (Apps and
 * Actions), the steps editor and the hold / double-tap dialog, then the caller quits. It only
 * clicks the window's own controls: nothing is sent to a phone and no key is pressed.
 */
async function captureTabsForDevelopment(dir: string): Promise<void> {
  mkdirSync(dir, { recursive: true });
  showWindow();
  const target = win!;
  await new Promise<void>((resolve) => (target.webContents.isLoading() ? target.webContents.once('did-finish-load', () => resolve()) : resolve()));
  const js = (code: string): Promise<unknown> => target.webContents.executeJavaScript(code);
  const settle = (ms = 700): Promise<void> => new Promise((r) => setTimeout(r, ms));
  const click = (selector: string): Promise<unknown> => js(`document.querySelector(${JSON.stringify(selector)})?.click()`);
  const save = async (name: string): Promise<void> => {
    const path = join(dir, `${name}.png`);
    writeFileSync(path, (await target.webContents.capturePage()).toPNG());
    logger.info(`Dev: saved ${path}`);
  };
  await settle(2500);
  const tabs = (await js("[...document.querySelectorAll('.app-tab')].filter((b) => !b.hidden).map((b) => b.id.slice(4))")) as string[];
  for (const [width, height] of [
    [720, 560],
    [960, 680],
    [1440, 900],
  ] as const) {
    target.setContentSize(width, height);
    await settle(900);
    const size = `${width}x${height}`;
    for (const tab of tabs) {
      await click(`#tab-${tab}`);
      await settle(tab === 'strip' ? 1500 : 700);
      await save(`${tab}-${size}`);
      // Long panels: also the bottom, so nothing below the fold goes unchecked.
      const scrolls = await js(`(() => { const p = document.getElementById('${tab}-view'); if (p.scrollHeight <= p.clientHeight + 1) return false; p.scrollTop = p.scrollHeight; return true; })()`);
      if (scrolls) {
        await settle(300);
        await save(`${tab}-${size}-end`);
        await js(`document.getElementById('${tab}-view').scrollTop = 0`);
      }
    }
    // Deck with everything expanded: the Auto-switch panel and "How editing works".
    await click('#tab-deck');
    await settle(300);
    await click('#follow-toggle');
    await js("document.querySelector('.deck-help').open = true");
    await settle();
    await save(`deck-open-${size}`);
    await click('#follow-toggle');
    await js("document.querySelector('.deck-help').open = false");
    // The key popover (opening it presses nothing: it is the window's own editor).
    await click('#grid .slot:not(.empty)');
    await settle();
    await save(`popover-${size}`);
    await js("document.getElementById('popover').hidden = true");
    // The key picker, both tabs.
    await click('#add-app');
    await settle(2000);
    await save(`picker-apps-${size}`);
    await click('#picker-tab-actions');
    await settle(1200);
    await save(`picker-actions-${size}`);
    await click('#picker-close');
    await settle(300);
    // The steps editor and the hold / double-tap dialog of the first key.
    for (const [label, name, close] of [
      ['Steps…', 'steps', '#steps-close'],
      ['Hold / 2×…', 'gestures', '#gestures-close'],
    ] as const) {
      await click('#grid .slot:not(.empty)');
      await settle(400);
      await js(`[...document.querySelectorAll('#popover button')].find((b) => b.textContent === ${JSON.stringify(label)})?.click()`);
      await settle(1000);
      await save(`${name}-${size}`);
      await click(close);
      await settle(300);
    }
  }
  // The transfers list, from a made-up relay view sent straight to the renderer (nothing is sent or
  // received; the next real relay update replaces it). Checks long names and every row state.
  const real = (await js('window.mobideckRelay.get()')) as Record<string, unknown> | undefined;
  const longName = 'Quarterly-report-final-v3-with-the-appendix-and-all-the-scanned-receipts-2026.pdf';
  const row = (id: string, direction: string, peer: string, name: string, percent: number, status: string, active: boolean, tone: string) =>
    ({ id, direction, peer, name, size: '48.2 MB', percent, status, active, canCancel: active, canReveal: !active && tone === 'ok' && direction === 'receive', tone });
  target.webContents.send('mobideck:relay', {
    peers: [],
    receive: real?.['receive'] ?? { receiveFiles: true, receiveClipboard: true, downloadDir: '/tmp' },
    sendBlocked: real?.['sendBlocked'],
    transfers: [
      row('t1', 'send', 'To Studio Mac Pro in the back office next to the printer, 2nd f', longName, 42, '42 % · 3.1 MB/s', true, 'ok'),
      row('t2', 'receive', 'From Gaming PC', longName, 100, 'Saved', false, 'ok'),
      row('t3', 'send', 'To Gaming PC', 'notes.txt', 0, 'Failed: the other computer went away', false, 'error'),
    ],
  });
  await click('#tab-transfer');
  for (const [width, height] of [
    [720, 560],
    [960, 680],
    [1440, 900],
  ] as const) {
    target.setContentSize(width, height);
    await settle(700);
    await js("document.getElementById('transfers-card')?.scrollIntoView({ block: 'start' })");
    await settle(300);
    await save(`transfer-rows-${width}x${height}`);
  }
}

/**
 * Development aid only (v1.4, T2): MOBIDECK_DEV_STEPS_SCREENSHOT=<png> opens the steps editor of the
 * first key; MOBIDECK_DEV_GESTURES_SCREENSHOT=<png> opens its "Hold and double-tap" dialog.
 */
async function captureMultiStepForDevelopment(target: BrowserWindow): Promise<void> {
  const stepsPath = process.env['MOBIDECK_DEV_STEPS_SCREENSHOT'];
  const gesturesPath = process.env['MOBIDECK_DEV_GESTURES_SCREENSHOT'];
  if (!stepsPath && !gesturesPath) return;
  const { writeFileSync } = await import('node:fs');
  const js = (code: string): Promise<unknown> => target.webContents.executeJavaScript(code);
  const settle = (): Promise<void> => new Promise((r) => setTimeout(r, 900));
  const clickPopover = async (label: string): Promise<void> => {
    await js("document.querySelector('#grid .slot:not(.empty)')?.click()");
    await settle();
    await js(`[...document.querySelectorAll('#popover button')].find((b) => b.textContent === ${JSON.stringify(label)})?.click()`);
    await settle();
  };
  if (gesturesPath) {
    await clickPopover('Hold / 2×…');
    writeFileSync(gesturesPath, (await target.webContents.capturePage()).toPNG());
    logger.info(`Saved gestures capture to ${gesturesPath}`);
    await js("document.getElementById('gestures-close')?.click()");
    await settle();
  }
  if (stepsPath) {
    await clickPopover('Steps…');
    writeFileSync(stepsPath, (await target.webContents.capturePage()).toPNG());
    logger.info(`Saved steps capture to ${stepsPath}`);
    await js("document.getElementById('steps-close')?.click()");
  }
}
