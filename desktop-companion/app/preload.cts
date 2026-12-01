// Preload for the sandboxed window. CommonJS on purpose: sandboxed preloads cannot be ES modules.
// Exposes a narrow, typed API; the renderer never sees ipcRenderer itself.

import type { IpcRendererEvent } from 'electron';
import type { ActionCatalogView, AppEntry, AppState, ApplyResponse, DeckResult, MobiDeckApi, PickedPathView, StripPreview } from './model.ts';
import type { DeckExportResult, PreviewOutcome, ProfileOutcome, ProfilesView } from './model.ts';

const { contextBridge, ipcRenderer } = require('electron') as typeof import('electron');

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
