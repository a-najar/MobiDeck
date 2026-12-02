// What the desktop window's deck editor talks to (through IPC in app/main.ts). Electron-free, so
// the whole request path — input check, installed-app allow-list, transform, validation, atomic
// write with conflict detection — is unit-tested against a temp directory.
//
// The service only writes profile.json. The companion's existing file watcher then reloads it
// and pushes the layout to phones, exactly as for a hand edit: one write, one reload, one
// broadcast (and the server skips re-sending an identical layout).

import { LIMITS, findKey, keyIcon } from './config.ts';
import type { ConfigKey, ConfigPage } from './config.ts';
import type { FollowAppsConfig } from './follow/config.ts';
import type { Platform } from './actions/types.ts';
import { singleOpenApp } from './images/source.ts';
import type { InstalledApp } from './apps/installed-apps.ts';
import { applyEdit, nodeWriterFs, parseEditRequest, slugify, snapshotFromText, writeProfile } from './profile-editor.ts';
import type { ProfileEdit, ProfileSnapshot, WriterFs } from './profile-editor.ts';
import { CONTROL_IDS, DEFAULT_STRIP_CONFIG } from './strip/config.ts';
import type { ControlId } from './strip/config.ts';
import type { IconName } from './icons.ts';
import { actionCatalogView, buildCatalogKey } from './action-catalog.ts';
import { SNIPPET_LIMITS } from './snippets/config.ts';
import type { ActionCatalogView, PickedPath } from './action-catalog.ts';
import { assembleSteps, describeAction, describeStep, gestureAction, isGestureSlot, loadKeySteps, parseStepRequest, stepsOf } from './multi-step.ts';
import type { ActionSummary, KeyStepsResult, StepBuildContext, StepView } from './multi-step.ts';

export interface DeckKeyView {
  id: string;
  slot: number;
  label: string;
  glyph?: string;
  /** v1.3 named icon: the user's, or the one derived from the action (what phones get). */
  icon?: IconName;
  /** True when the icon was chosen (profile.json `icon`), not derived from the action. */
  iconIsCustom?: true;
  background?: string;
  foreground?: string;
  /** Hash of the image the phone gets for this key (fetch the bytes with getKeyImages). */
  imageHash?: string;
  /** For app keys: the app this key opens on this computer. */
  app?: string;
  /** "app" keys open an app on this computer; anything else is "other". */
  kind: 'app' | 'other';
  /** v1.4 (T2): the extra gestures phones get for this key (only when it has any). */
  gestures?: ('hold' | 'double')[];
  /** v1.4 (T2): what press-and-hold / double-tap run, as text for the editor. */
  holdAction?: ActionSummary;
  doubleAction?: ActionSummary;
  /** v1.4 (T2): number of steps (pauses included) when the tap runs a multi-step action. */
  steps?: number;
  /** v1.4 (T2): the tap is not an action (toggle / folder / back key): no steps editor for it. */
  tapLocked?: true;
  /** v1.4 (T2): folder and back keys can't have gestures. */
  noGestures?: true;
  /** v1.4 (T3): this key opens the folder page with this id on the phone. */
  folder?: string;
  /** v1.4 (T3): this key leaves the folder on the phone. */
  back?: true;
}

export interface DeckPageView {
  id: string;
  name: string;
  keys: DeckKeyView[];
  /** v1.4 (T3): a folder page (not in the phone's swipe). */
  hidden?: true;
  /** v1.4 (T3): apps (followApps `match`) that bring this page up on the phone. */
  followApps?: string[];
}

export interface DeckView {
  /** Base version for the next edit (sha256 of profile.json). */
  revision: string;
  name: string;
  columns: number;
  rows: number;
  pages: DeckPageView[];
  /** False on platforms where apps can't be added (not macOS/Windows). */
  canAddApps: boolean;
  limits: { maxLabel: number; maxPageName: number; maxPages: number };
  /** v1.2 Touch strip settings as in profile.json (defaults when the block is absent). */
  strip: StripSettingsView;
  /** v1.4 (T3): follow-the-frontmost-app switches (`followApps`, defaults when absent). */
  follow: { enabled: boolean; defaultPage?: string };
  /** v1.4 (T4) snippet library, for the Snippets editor and the "Snippet…" action. */
  snippets: SnippetLibraryView;
}

export interface SnippetLibraryView {
  items: Array<{ id: string; name: string; text: string }>;
  maxSnippets: number;
  maxName: number;
  maxText: number;
}

export interface StripSettingsView {
  enabled: boolean;
  escape: boolean;
  functionKeys: boolean;
  /** Enabled controls, in strip order. */
  controls: ControlId[];
  /** Every built-in control, for the window's checklist. */
  allControls: ControlId[];
  /** Number of user-defined default items (undefined: the built-in fallback is used). */
  customItems?: number;
  /** App names / bundle ids with their own items in profile.json. */
  customApps: string[];
}

export type DeckResult = { ok: true; deck: DeckView } | { ok: false; message: string };

export type ApplyResponse =
  | { ok: true; deck: DeckView; notice?: string; pageId?: string; keyId?: string }
  | { ok: false; message: string; conflict?: boolean; deck?: DeckView };

export interface DeckServiceOptions {
  profilePath: string;
  platform: Platform;
  /** Allow-list: only apps from the main process's own scan can be put on a key. */
  findApp(path: string): InstalledApp | undefined;
  /** key id → image hash, as currently served to phones. */
  imageHashes(): ReadonlyMap<string, string>;
  /**
   * Allow-list for "Open file or folder…": only paths this process got from its own open dialog
   * (and only for a short while). Absent: that action can't be added.
   */
  findPickedPath?(path: string): PickedPath | undefined;
  /** v1.6: the other computers the phone is connected to (for "Send to …" keys). */
  peers?(): ReadonlyArray<{ id: string; name: string }>;
  fs?: WriterFs;
}

export interface DeckService {
  load(): DeckResult;
  apply(request: unknown, baseRevision: unknown): ApplyResponse;
  /** The action picker's list for this platform (names and icons only, no actions). */
  actionCatalog(): ActionCatalogView;
  /** v1.4 (T2): the steps of a key's tap / hold / double-tap, for the multi-step editor. */
  keySteps(keyId: unknown, gesture: unknown): KeyStepsResult;
  /** v1.4 (T2): checks and describes one new step before it goes in the editor's list. */
  describeStep(request: unknown): { ok: true; step: StepView } | { ok: false; message: string };
}

export function deckView(snapshot: ProfileSnapshot, platform: Platform, imageHashes: ReadonlyMap<string, string>): DeckView {
  const { config } = snapshot;
  return {
    revision: snapshot.revision,
    name: config.name,
    columns: config.columns,
    rows: config.rows,
    pages: config.pages.map((page) => ({ id: page.id, name: page.name, keys: page.keys.map((key) => keyView(key, platform, imageHashes)), ...t3PageFields(page, config.followApps) })),
    canAddApps: platform !== 'unsupported',
    limits: { maxLabel: LIMITS.maxLabel, maxPageName: LIMITS.maxPageName, maxPages: LIMITS.maxPages },
    strip: stripSettings(snapshot),
    ...t3View(snapshot),
    snippets: {
      items: (config.snippets ?? []).map((sn) => ({ id: sn.id, name: sn.name, text: sn.text })),
      maxSnippets: SNIPPET_LIMITS.maxSnippets,
      maxName: SNIPPET_LIMITS.maxName,
      maxText: SNIPPET_LIMITS.maxText,
    },
  };
}

/** v1.4 (T3): folder flags and follow-app mappings, layered onto the plain view. */
function t3View(snapshot: ProfileSnapshot): Pick<DeckView, 'follow'> {
  const follow = snapshot.config.followApps;
  return { follow: { enabled: follow?.enabled ?? true, ...(follow?.defaultPage === undefined ? {} : { defaultPage: follow.defaultPage }) } };
}

function t3PageFields(page: ConfigPage, follow: FollowAppsConfig | undefined): Pick<DeckPageView, 'hidden' | 'followApps'> {
  const apps = follow?.apps.filter((entry) => entry.page === page.id).map((entry) => entry.match) ?? [];
  return { ...(page.hidden ? { hidden: true as const } : {}), ...(apps.length > 0 ? { followApps: apps } : {}) };
}

function stripSettings(snapshot: ProfileSnapshot): StripSettingsView {
  const strip = snapshot.config.touchStrip ?? DEFAULT_STRIP_CONFIG;
  return {
    enabled: strip.enabled,
    escape: strip.escape,
    functionKeys: strip.functionKeys,
    controls: [...strip.controls],
    allControls: [...CONTROL_IDS],
    ...(strip.items ? { customItems: strip.items.length } : {}),
    customApps: strip.apps.map((a) => a.match),
  };
}

function keyView(key: ConfigKey, platform: Platform, imageHashes: ReadonlyMap<string, string>): DeckKeyView {
  const app = singleOpenApp(key.action, platform);
  const view: DeckKeyView = { id: key.id, slot: key.slot, label: key.label, kind: app === undefined ? 'other' : 'app' };
  const icon = keyIcon(key, platform);
  if (icon !== undefined) view.icon = icon;
  if (key.icon !== undefined) view.iconIsCustom = true;
  if (key.glyph !== undefined) view.glyph = key.glyph;
  if (key.background !== undefined) view.background = key.background;
  if (key.foreground !== undefined) view.foreground = key.foreground;
  const hash = imageHashes.get(key.id);
  if (hash !== undefined) view.imageHash = hash;
  if (app !== undefined) view.app = app;
  addGestureViews(view, key, platform);
  if (key.folder !== undefined) view.folder = key.folder;
  if (key.back) view.back = true;
  return view;
}

function addGestureViews(view: DeckKeyView, key: ConfigKey, platform: Platform): void {
  const gestures: ('hold' | 'double')[] = [];
  if (key.holdAction) {
    gestures.push('hold');
    view.holdAction = describeAction(key.holdAction, platform);
  }
  if (key.doubleAction) {
    gestures.push('double');
    view.doubleAction = describeAction(key.doubleAction, platform);
  }
  if (gestures.length > 0) view.gestures = gestures;
  const tap = key.action?.type === undefined && key.action !== undefined && platform !== 'unsupported' ? key.action[platform] : key.action;
  if (tap?.type === 'multi') view.steps = tap.actions.length;
  if (key.toggle || key.folder !== undefined || key.back) view.tapLocked = true;
  if (key.folder !== undefined || key.back) view.noGestures = true;
}

export function createDeckService(options: DeckServiceOptions): DeckService {
  const fs = options.fs ?? nodeWriterFs;
  const { platform } = options;
  const stepContext = (p: 'mac' | 'windows'): StepBuildContext => ({
    platform: p,
    findPickedPath: (path) => options.findPickedPath?.(path),
    findApp: (path) => options.findApp(path),
    peers: () => options.peers?.() ?? [],
  });

  const read = (): { ok: true; snapshot: ProfileSnapshot } | { ok: false; message: string } => {
    let text: string;
    try {
      text = fs.read(options.profilePath);
    } catch (error) {
      return { ok: false, message: `Cannot read ${options.profilePath}: ${(error as Error).message}` };
    }
    return snapshotFromText(text);
  };
  const view = (snapshot: ProfileSnapshot): DeckView => deckView(snapshot, platform, options.imageHashes());

  return {
    load() {
      const result = read();
      return result.ok ? { ok: true, deck: view(result.snapshot) } : result;
    },

    apply(rawRequest, baseRevision) {
      const request = parseEditRequest(rawRequest);
      if (!request || typeof baseRevision !== 'string') return { ok: false, message: 'That change was not understood.' };
      const current = read();
      if (!current.ok) return { ok: false, message: current.message };
      if (current.snapshot.revision !== baseRevision) {
        // Someone edited profile.json since the window loaded it: show theirs, don't clobber it.
        return { ok: false, conflict: true, message: 'profile.json changed on disk — reloaded. Try your change again.', deck: view(current.snapshot) };
      }

      let edit: ProfileEdit;
      if (request.kind === 'addApp' || request.kind === 'setApp') {
        if (platform === 'unsupported') return { ok: false, message: 'Apps can only be added on macOS and Windows.' };
        const app = options.findApp(request.appPath);
        if (!app) return { ok: false, message: 'That app is not in the list of installed apps. Refresh the list and try again.' };
        edit = request.kind === 'addApp'
          ? { kind: 'addApp', pageId: request.pageId, app, ...(request.slot === undefined ? {} : { slot: request.slot }) }
          : { kind: 'setApp', keyId: request.keyId, app };
      } else if (request.kind === 'addAction' || request.kind === 'setAction') {
        if (platform === 'unsupported') return { ok: false, message: 'Actions can only be added on macOS and Windows.' };
        // The action is built here, from the catalogue — never taken from the window.
        const built = buildCatalogKey(request.entryId, request.params, {
          platform,
          findPickedPath: (path) => options.findPickedPath?.(path),
          peers: () => options.peers?.() ?? [],
        });
        if (!built.ok) return { ok: false, message: built.message };
        edit = request.kind === 'addAction'
          ? { kind: 'addKey', pageId: request.pageId, key: built.key, ...(request.slot === undefined ? {} : { slot: request.slot }) }
          : { kind: 'replaceAction', keyId: request.keyId, key: built.key };
      } else if (request.kind === 'setSteps' || request.kind === 'addSteps') {
        if (platform === 'unsupported') return { ok: false, message: 'Actions can only be added on macOS and Windows.' };
        // v1.4 (T2): every step is built here (catalogue / app scan / kept from profile.json).
        const key = request.kind === 'setSteps' ? findKey(current.snapshot.config, request.keyId) : undefined;
        if (request.kind === 'setSteps' && !key) return { ok: false, message: 'That key no longer exists.' };
        const kept = key && request.kind === 'setSteps' ? stepsOf(gestureAction(key, request.gesture), platform).steps : [];
        const built = assembleSteps(request.steps, request.delayMs, kept, stepContext(platform));
        if (!built.ok) return { ok: false, message: built.message };
        edit = request.kind === 'setSteps'
          ? { kind: 'setGestureAction', keyId: request.keyId, gesture: request.gesture, action: built.action, ...(request.label === undefined ? {} : { label: request.label }) }
          : { kind: 'addKey', pageId: request.pageId, key: { idBase: `multi-${slugify(request.label, 'steps')}`, label: request.label.trim() || 'Steps', action: built.action }, ...(request.slot === undefined ? {} : { slot: request.slot }) };
      } else {
        edit = request;
      }

      const outcome = applyEdit(current.snapshot.profile, edit, platform === 'windows' ? 'windows' : 'mac');
      if (!outcome.ok) return { ok: false, message: outcome.message };
      const written = writeProfile(options.profilePath, outcome.profile, current.snapshot.revision, fs);
      if (!written.ok) {
        if (!written.conflict) return { ok: false, message: written.message };
        const fresh = snapshotFromText(written.currentText);
        return fresh.ok ? { ok: false, conflict: true, message: written.message, deck: view(fresh.snapshot) } : { ok: false, conflict: true, message: fresh.message };
      }
      const snapshot: ProfileSnapshot = { text: written.text, revision: written.revision, profile: outcome.profile, config: outcome.config };
      return {
        ok: true,
        deck: view(snapshot),
        ...(written.backupPath ? { notice: `Saved. Your hand-formatted profile was backed up to ${written.backupPath}.` } : {}),
        ...(outcome.pageId === undefined ? {} : { pageId: outcome.pageId }),
        ...(outcome.keyId === undefined ? {} : { keyId: outcome.keyId }),
      };
    },

    actionCatalog() {
      return actionCatalogView(platform, LIMITS.maxLabel);
    },

    keySteps(keyId, gesture) {
      if (typeof keyId !== 'string' || !isGestureSlot(gesture)) return { ok: false, message: 'That key was not understood.' };
      const current = read();
      if (!current.ok) return current;
      return loadKeySteps(current.snapshot.config, keyId, gesture, platform);
    },

    describeStep(rawRequest) {
      const request = parseStepRequest(rawRequest);
      if (!request || 'keep' in request) return { ok: false, message: 'That step was not understood.' };
      if (platform === 'unsupported') return { ok: false, message: 'Actions can only be added on macOS and Windows.' };
      return describeStep(request, stepContext(platform));
    },
  };
}
