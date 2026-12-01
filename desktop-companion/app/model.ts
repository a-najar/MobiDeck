// What the window and tray show. PURE (no Electron imports) so it is unit-tested with node --test
// and its types can be shared with the sandboxed renderer (type-only imports are erased).

import type { ApplyResponse, DeckResult } from '../src/deck-service.ts';
import type { EditRequest } from '../src/profile-editor.ts';
import type { StripPreview } from '../src/strip/service.ts';

export type { ApplyResponse, DeckKeyView, DeckPageView, DeckResult, DeckView, StripSettingsView } from '../src/deck-service.ts';
export type { StripPreview } from '../src/strip/service.ts';
export type { StripMessage, WireStripItem } from '../src/protocol.ts';
export type { EditRequest } from '../src/profile-editor.ts';
export type { ImportPreviewView, PreviewOutcome, ProfileOutcome, ProfileView, ProfilesView } from '../src/profiles/manager.ts';
import type { PreviewOutcome, ProfileOutcome, ProfilesView } from '../src/profiles/manager.ts';
export type { ActionCatalogView, ActionCategoryView, ActionEntryView, ActionForm, ActionParams } from '../src/action-catalog.ts';
import type { ActionCatalogView } from '../src/action-catalog.ts';
export type { ActionSummary, KeyGestureSlot, KeyStepsResult, KeyStepsView, StepRequest, StepView } from '../src/multi-step.ts';
import type { KeyGestureSlot, KeyStepsResult, StepRequest, StepView } from '../src/multi-step.ts';

/** v1.4 (T2): a new step checked and described by main, or why it can't be a step. */
export type StepDescription = { ok: true; step: StepView } | { ok: false; message: string };
export type { SnippetLibraryView } from '../src/deck-service.ts';
export type { ClipboardSettingsView } from './clipboard-model.ts';
import type { ClipboardSettingsView } from './clipboard-model.ts';

export type CompanionStatus = 'starting' | 'running' | 'port-in-use' | 'config-error' | 'error';
export type AccessibilityState = 'allowed' | 'not-allowed' | 'not-applicable';

export interface DeviceView {
  deviceId: string;
  deviceName: string;
  connected: boolean;
  lastSeenAt: string;
}

export interface FailureView {
  keyId: string;
  message: string;
  /** ISO time */
  at: string;
}

export interface AppState {
  status: CompanionStatus;
  /** Shown when status is not "running" (and for config reload errors). */
  problem?: string;
  serverName?: string;
  port: number;
  /** "192.168.1.20:7710" entries for manual entry on the phone. */
  addresses: string[];
  pairingCode?: string;
  devices: DeviceView[];
  failures: FailureView[];
  /** Last invalid edit of profile.json (the previous profile stays active). */
  configWarning?: string;
  accessibility: AccessibilityState;
  /** App that macOS attributes keystrokes to (normally "MobiDeck"). */
  responsibleApp?: string;
  profilePath?: string;
  /** v1.4: QR code of the pairing link for the current code ("1"/"0" rows, no quiet zone). */
  pairingQr?: PairingQrView;
}

export interface PairingQrView {
  size: number;
  rows: string[];
}

/** The narrow API the preload script exposes to the window as `window.mobideck`. */
export interface MobiDeckApi {
  getState(): Promise<AppState>;
  onState(listener: (state: AppState) => void): () => void;
  revoke(deviceId: string): Promise<boolean>;
  grantAccessibility(): Promise<void>;
  retry(): Promise<void>;

  // Deck editor
  /** The deck as in profile.json, with the image hashes phones currently get. */
  getDeck(): Promise<DeckResult>;
  /** Fires when profile.json was reloaded (by the editor, a hand edit, or new images). */
  onDeckChanged(listener: () => void): () => void;
  /** `revision` is the deck the edit was made on; a mismatch reloads instead of overwriting. */
  applyEdit(edit: EditRequest, revision: string): Promise<ApplyResponse>;
  /** Installed apps (cached for the session; `refresh` re-scans). */
  listApps(refresh?: boolean): Promise<AppEntry[]>;
  /** path → PNG data URL, for paths from listApps (others are ignored). Call in small batches. */
  getAppIcons(paths: string[]): Promise<Record<string, string>>;
  /** hash → PNG data URL, for the key images phones currently get. */
  getKeyImages(hashes: string[]): Promise<Record<string, string>>;
  openProfile(): Promise<void>;
  /** The action picker's catalogue for this computer (names and icons; actions stay in main). */
  listActions(): Promise<ActionCatalogView>;
  /**
   * Shows the native open dialog. The returned path is remembered by main for a few minutes and
   * is the only kind of path an "Open file or folder…" key can be made from.
   */
  pickPath(kind: PickKind): Promise<PickedPathView | undefined>;

  // Touch strip (v1.2)
  /** The strip phones currently get (undefined while the companion isn't running). */
  getStrip(): Promise<StripPreview | undefined>;
  /** Fires when the strip changed (frontmost app, profile, slider availability). */
  onStripChanged(listener: () => void): () => void;
  /** While true, the frontmost-app watcher runs even without a phone, so the preview follows it. */
  setStripPreview(active: boolean): Promise<void>;

  // Multi-step editor and gestures (v1.4, T2). Saving goes through applyEdit (setSteps / addSteps).
  /** The current steps of a key's tap / hold / double-tap (descriptions only, no actions). */
  loadSteps(keyId: string, gesture: KeyGestureSlot): Promise<KeyStepsResult>;
  /** Builds and describes one new step (catalogue entry, app or pause) so the list can show it. */
  describeStep(step: StepRequest): Promise<StepDescription>;
  // Clipboard history (v1.4 T4). Machine setting, OFF by default; snippets are deck edits (applyEdit).
  getClipboardSettings(): Promise<ClipboardSettingsView>;
  /** Saves settings.json; resolves with what is now in effect. */
  setClipboardSettings(settings: { enabled: boolean; maxItems: number }): Promise<ClipboardSettingsView>;
  // v1.4 decks (profiles), export / import
  getProfiles(): Promise<ProfilesView | undefined>;
  onProfilesChanged(listener: () => void): () => void;
  createProfile(name: string): Promise<ProfileOutcome>;
  duplicateProfile(id: string, name: string): Promise<ProfileOutcome>;
  renameProfile(id: string, name: string): Promise<ProfileOutcome>;
  deleteProfile(id: string): Promise<ProfileOutcome>;
  selectProfile(id: string): Promise<ProfileOutcome>;
  /** Shows the save dialog in main; the deck file is written there. */
  exportProfile(id: string): Promise<DeckExportResult>;
  /** Shows the open dialog in main and validates the file; nothing is saved yet. */
  pickDeckImport(): Promise<PreviewOutcome | undefined>;
  /** Saves the previewed deck. `acceptRisky` must be true when the preview listed risky actions. */
  commitDeckImport(token: string, acceptRisky: boolean): Promise<ProfileOutcome>;
}

export type DeckExportResult = { ok: true; path: string; images: number; warnings: string[] } | { ok: false; message: string } | { ok: false; cancelled: true };

export type PickKind = 'file' | 'folder';

export interface PickedPathView {
  path: string;
  /** File or folder name, for the default label. */
  name: string;
  isDirectory: boolean;
}

/** IPC input check for pickPath. */
export function isPickKind(value: unknown): value is PickKind {
  return value === 'file' || value === 'folder';
}

export interface AppEntry {
  name: string;
  path: string;
}

export const MAX_ICON_REQUEST = 48;
export const MAX_IMAGE_REQUEST = 64;
const MAX_PATH_LENGTH = 1024;
const HASH_RE = /^[0-9a-f]{64}$/;

/** IPC input check: a short list of short strings, or undefined. */
export function stringList(value: unknown, maxItems: number, maxLength = MAX_PATH_LENGTH): string[] | undefined {
  if (!Array.isArray(value) || value.length > maxItems) return undefined;
  if (!value.every((v): v is string => typeof v === 'string' && v.length > 0 && v.length <= maxLength)) return undefined;
  return [...new Set(value)];
}

export function hashList(value: unknown): string[] | undefined {
  const list = stringList(value, MAX_IMAGE_REQUEST, 64);
  return list && list.every((h) => HASH_RE.test(h)) ? list : undefined;
}

export function pngDataUrl(png: Uint8Array): string {
  return `data:image/png;base64,${Buffer.from(png).toString('base64')}`;
}

export const MAX_FAILURES = 8;

export function initialState(port: number): AppState {
  return { status: 'starting', port, addresses: [], devices: [], failures: [], accessibility: 'not-applicable' };
}

export function connectedCount(state: AppState): number {
  return state.devices.filter((d) => d.connected).length;
}

/** First line of the tray menu. */
export function statusLine(state: AppState): string {
  switch (state.status) {
    case 'starting':
      return 'Starting…';
    case 'port-in-use':
      return `Not running · port ${state.port} is in use`;
    case 'config-error':
      return 'Not running · profile.json has errors';
    case 'error':
      return 'Not running · error';
    case 'running': {
      const n = connectedCount(state);
      return `Running · ${n === 0 ? 'no phones' : n === 1 ? '1 phone' : `${n} phones`} connected`;
    }
  }
}

/** Newest first, capped, so a stuck key can't grow the list forever. */
export function addFailure(failures: FailureView[], failure: FailureView, max = MAX_FAILURES): FailureView[] {
  return [failure, ...failures].slice(0, max);
}

export function formatPairingCode(code: string | undefined): string {
  return code && code.length === 6 ? `${code.slice(0, 3)} ${code.slice(3)}` : '––– –––';
}

export function portInUseMessage(port: number): string {
  return `Port ${port} is already in use — another MobiDeck companion is probably running (for example the command-line one started with "npm start"). Quit it, then press Retry.`;
}

const DEVICE_ID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** IPC input check: the renderer is untrusted. */
export function isDeviceId(value: unknown): value is string {
  return typeof value === 'string' && DEVICE_ID_RE.test(value);
}
