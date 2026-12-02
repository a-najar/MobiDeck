// Preload for the sandboxed window. CommonJS on purpose: sandboxed preloads cannot be ES modules.
// Exposes a narrow, typed API; the renderer never sees ipcRenderer itself.

import type { IpcRendererEvent } from 'electron';
import type { RemoteInputApi } from './remote-input-model.ts';
import type { WebcamApi, WebcamView, WebcamWindowResult } from './webcam-model.ts';
import type { RelayApi, RelayResult, RelayView } from './relay-model.ts';
import type { ActionCatalogView, AppEntry, AppState, ApplyResponse, ClipboardSettingsView, DeckResult, KeyStepsResult, MobiDeckApi, PickedPathView, StepDescription, StripPreview } from './model.ts';
import type { DeckExportResult, PreviewOutcome, ProfileOutcome, ProfilesView } from './model.ts';

const { contextBridge, ipcRenderer, webUtils } = require('electron') as typeof import('electron');

const api: MobiDeckApi = {
  getState: () => ipcRenderer.invoke('mobideck:get-state') as Promise<AppState>,
  onState(listener) {
    const handler = (_event: IpcRendererEvent, state: AppState): void => listener(state);
    ipcRenderer.on('mobideck:state', handler);
    return () => {
      ipcRenderer.off('mobideck:state', handler);
    };
  },
  revoke: (deviceId) => ipcRenderer.invoke('mobideck:revoke', String(deviceId)) as Promise<boolean>,
  grantAccessibility: () => ipcRenderer.invoke('mobideck:grant-accessibility') as Promise<void>,
  retry: () => ipcRenderer.invoke('mobideck:retry') as Promise<void>,
  getDeck: () => ipcRenderer.invoke('mobideck:get-deck') as Promise<DeckResult>,
  onDeckChanged(listener) {
    const handler = (): void => listener();
    ipcRenderer.on('mobideck:deck-changed', handler);
    return () => {
      ipcRenderer.off('mobideck:deck-changed', handler);
    };
  },
  applyEdit: (edit, revision) => ipcRenderer.invoke('mobideck:apply-edit', edit, revision) as Promise<ApplyResponse>,
  listApps: (refresh) => ipcRenderer.invoke('mobideck:list-apps', refresh === true) as Promise<AppEntry[]>,
  getAppIcons: (paths) => ipcRenderer.invoke('mobideck:get-app-icons', paths) as Promise<Record<string, string>>,
  getKeyImages: (hashes) => ipcRenderer.invoke('mobideck:get-key-images', hashes) as Promise<Record<string, string>>,
  openProfile: () => ipcRenderer.invoke('mobideck:open-profile') as Promise<void>,
  listActions: () => ipcRenderer.invoke('mobideck:list-actions') as Promise<ActionCatalogView>,
  pickPath: (kind) => ipcRenderer.invoke('mobideck:pick-path', kind === 'folder' ? 'folder' : 'file') as Promise<PickedPathView | undefined>,
  getStrip: () => ipcRenderer.invoke('mobideck:get-strip') as Promise<StripPreview | undefined>,
  onStripChanged(listener) {
    const handler = (): void => listener();
    ipcRenderer.on('mobideck:strip-changed', handler);
    return () => {
      ipcRenderer.off('mobideck:strip-changed', handler);
    };
  },
  setStripPreview: (active) => ipcRenderer.invoke('mobideck:strip-preview', active === true) as Promise<void>,
  // v1.4 (T2) multi-step editor
  loadSteps: (keyId, gesture) => ipcRenderer.invoke('mobideck:multistep-load', keyId, gesture) as Promise<KeyStepsResult>,
  describeStep: (step) => ipcRenderer.invoke('mobideck:multistep-describe', step) as Promise<StepDescription>,
  getClipboardSettings: () => ipcRenderer.invoke('mobideck:clipboard-get-settings') as Promise<ClipboardSettingsView>,
  setClipboardSettings: (settings) =>
    ipcRenderer.invoke('mobideck:clipboard-set-settings', { enabled: settings.enabled === true, maxItems: Number(settings.maxItems) }) as Promise<ClipboardSettingsView>,
  // v1.4 decks (track T6)
  getProfiles: () => ipcRenderer.invoke('mobideck:profiles-get') as Promise<ProfilesView | undefined>,
  onProfilesChanged(listener) {
    const handler = (): void => listener();
    ipcRenderer.on('mobideck:profiles-changed', handler);
    return () => {
      ipcRenderer.off('mobideck:profiles-changed', handler);
    };
  },
  createProfile: (name) => ipcRenderer.invoke('mobideck:profiles-create', String(name)) as Promise<ProfileOutcome>,
  duplicateProfile: (id, name) => ipcRenderer.invoke('mobideck:profiles-duplicate', String(id), String(name)) as Promise<ProfileOutcome>,
  renameProfile: (id, name) => ipcRenderer.invoke('mobideck:profiles-rename', String(id), String(name)) as Promise<ProfileOutcome>,
  deleteProfile: (id) => ipcRenderer.invoke('mobideck:profiles-delete', String(id)) as Promise<ProfileOutcome>,
  selectProfile: (id) => ipcRenderer.invoke('mobideck:profiles-select', String(id)) as Promise<ProfileOutcome>,
  exportProfile: (id) => ipcRenderer.invoke('mobideck:profiles-export', String(id)) as Promise<DeckExportResult>,
  pickDeckImport: () => ipcRenderer.invoke('mobideck:profiles-import-pick') as Promise<PreviewOutcome | undefined>,
  commitDeckImport: (token, acceptRisky) => ipcRenderer.invoke('mobideck:profiles-import-commit', String(token), acceptRisky === true) as Promise<ProfileOutcome>,
};

contextBridge.exposeInMainWorld('mobideck', api);

// v1.4 T5: remote input settings, on their own key so tracks don't collide in `api`.
const remoteInputApi: RemoteInputApi = {
  get: () => ipcRenderer.invoke('mobideck:remote-input-get') as ReturnType<RemoteInputApi['get']>,
  set: (next) => ipcRenderer.invoke('mobideck:remote-input-set', { enabled: next.enabled === true, pointerSpeed: Number(next.pointerSpeed) }) as ReturnType<RemoteInputApi['set']>,
};
contextBridge.exposeInMainWorld('mobideckRemoteInput', remoteInputApi);

// v1.5: the "Webcam" card (relay status, the Webcam window and the loopback stream for OBS).
const webcamApi: WebcamApi = {
  get: () => ipcRenderer.invoke('mobideck:webcam-get') as Promise<WebcamView | undefined>,
  onChange(listener) {
    const handler = (_event: IpcRendererEvent, view: WebcamView | undefined): void => listener(view);
    ipcRenderer.on('mobideck:webcam', handler);
    return () => {
      ipcRenderer.off('mobideck:webcam', handler);
    };
  },
  openWindow: () => ipcRenderer.invoke('mobideck:webcam-window') as Promise<WebcamWindowResult>,
  copyUrl: () => ipcRenderer.invoke('mobideck:webcam-copy-url') as Promise<boolean>,
};
contextBridge.exposeInMainWorld('mobideckWebcam', webcamApi);

// v1.6: "Send to another computer" (drop zone, picker, transfers) and the "Receive" switches.
const relayApi: RelayApi = {
  get: () => ipcRenderer.invoke('mobideck:relay-get') as Promise<RelayView | undefined>,
  onChange(listener) {
    const handler = (_event: IpcRendererEvent, view: RelayView | undefined): void => listener(view);
    ipcRenderer.on('mobideck:relay', handler);
    return () => {
      ipcRenderer.off('mobideck:relay', handler);
    };
  },
  sendPaths: (paths, to) => ipcRenderer.invoke('mobideck:relay-send-paths', Array.isArray(paths) ? paths.map(String) : [], String(to)) as Promise<RelayResult>,
  pickAndSend: (to) => ipcRenderer.invoke('mobideck:relay-pick-send', String(to)) as Promise<RelayResult>,
  sendClipboard: (to) => ipcRenderer.invoke('mobideck:relay-send-clipboard', String(to)) as Promise<RelayResult>,
  cancel: (id) => ipcRenderer.invoke('mobideck:relay-cancel', String(id)) as Promise<boolean>,
  reveal: (id) => ipcRenderer.invoke('mobideck:relay-reveal', String(id)) as Promise<boolean>,
  setReceive: (next) =>
    ipcRenderer.invoke('mobideck:relay-set-receive', { receiveFiles: next.receiveFiles === true, receiveClipboard: next.receiveClipboard === true }) as Promise<RelayView | undefined>,
  changeDownloadDir: () => ipcRenderer.invoke('mobideck:relay-change-dir') as Promise<RelayView | undefined>,
  // Dropped files carry no path in a sandboxed page; Electron gives it to the preload only.
  pathForFile: (file) => {
    try {
      return webUtils.getPathForFile(file);
    } catch {
      return '';
    }
  },
};
contextBridge.exposeInMainWorld('mobideckRelay', relayApi);
