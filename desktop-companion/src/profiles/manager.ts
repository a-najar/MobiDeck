// What the desktop window's "Decks" section talks to (through IPC in app/main.ts). Electron-free,
// so every path — input checks, file writes, the import confirmation — is unit-tested against a
// temp directory. The renderer is untrusted: ids and names are re-checked here, and an import
// can only be committed with a token from a preview this process made.

import { randomBytes } from 'node:crypto';
import { DEFAULT_PROFILE_ID, MAX_PROFILES, isProfileId } from './store.ts';
import type { ProfileStore } from './store.ts';
import type { ManagedProfileSwitcher } from './switcher.ts';
import { deckFileName, exportDeck } from './export.ts';
import type { ExportDeps } from './export.ts';
import { commitImport, previewImport } from './import.ts';
import type { ImportPreview } from './import.ts';
import type { DeckBundle } from './bundle.ts';

/** A pending import is forgotten after this long (the user must preview it again). */
export const IMPORT_TOKEN_TTL_MS = 10 * 60_000;

export interface ProfileView {
  id: string;
  name: string;
  active: boolean;
  /** profile.json — can't be deleted. */
  isDefault: boolean;
  valid: boolean;
  error?: string;
}

export interface ProfilesView {
  active: string;
  profiles: ProfileView[];
  max: number;
}

export type ProfileOutcome = { ok: true; id: string } | { ok: false; message: string };

export interface ImportPreviewView extends ImportPreview {
  /** Pass back to commitImport; single-use, expires after IMPORT_TOKEN_TTL_MS. */
  token: string;
}

export type PreviewOutcome = { ok: true; preview: ImportPreviewView } | { ok: false; message: string };
export type ExportOutcome = { ok: true; text: string; fileName: string; images: number; warnings: string[] } | { ok: false; message: string };

export interface ProfileManager {
  view(): ProfilesView;
  create(name: unknown): ProfileOutcome;
  duplicate(id: unknown, name: unknown): ProfileOutcome;
  rename(id: unknown, name: unknown): ProfileOutcome;
  remove(id: unknown): Promise<ProfileOutcome>;
  select(id: unknown): Promise<ProfileOutcome>;
  exportDeck(id: unknown): Promise<ExportOutcome>;
  previewImport(text: string): PreviewOutcome;
  commitImport(token: unknown, acceptRisky: unknown): ProfileOutcome;
}

export interface ProfileManagerOptions {
  store: ProfileStore;
  switcher: ManagedProfileSwitcher;
  loadImage: ExportDeps['loadImage'];
  now?: () => Date;
}

const NO_SUCH_DECK: { ok: false; message: string } = { ok: false, message: 'That deck no longer exists.' };

export function createProfileManager(options: ProfileManagerOptions): ProfileManager {
  const { store, switcher } = options;
  const now = options.now ?? (() => new Date());
  let pending: { token: string; bundle: DeckBundle; expiresAt: number } | undefined;

  const grid = (): { columns: number; rows: number } | undefined => {
    const active = store.load(switcher.activeId());
    return active?.ok ? { columns: active.config.columns, rows: active.config.rows } : undefined;
  };

  const after = (result: { ok: true; value: string } | { ok: false; message: string }): ProfileOutcome => {
    if (!result.ok) return result;
    switcher.changed();
    return { ok: true, id: result.value };
  };

  return {
    view() {
      const active = switcher.activeId();
      return {
        active,
        max: MAX_PROFILES,
        profiles: store.list().map((entry) => ({
          id: entry.id,
          name: entry.name,
          active: entry.id === active,
          isDefault: entry.id === DEFAULT_PROFILE_ID,
          valid: entry.valid,
          ...(entry.error === undefined ? {} : { error: entry.error }),
        })),
      };
    },
    create(name) {
      return after(store.create(String(name ?? ''), grid()));
    },
    duplicate(id, name) {
      if (!isProfileId(id)) return NO_SUCH_DECK;
      return after(store.duplicate(id, String(name ?? '')));
    },
    rename(id, name) {
      if (!isProfileId(id)) return NO_SUCH_DECK;
      const result = store.rename(id, String(name ?? ''));
      if (!result.ok) return result;
      switcher.changed();
      return { ok: true, id };
    },
    async remove(id) {
      if (!isProfileId(id)) return NO_SUCH_DECK;
      if (id === DEFAULT_PROFILE_ID) return { ok: false, message: 'The default deck (profile.json) can’t be deleted.' };
      if (!store.has(id)) return NO_SUCH_DECK;
      // Deleting the deck phones are showing: switch them to the default deck first.
      if (switcher.activeId() === id) {
        const switched = await switcher.select(DEFAULT_PROFILE_ID);
        if (!switched.ok) return { ok: false, message: switched.message };
      }
      const removed = store.remove(id);
      if (!removed.ok) return removed;
      switcher.changed();
      return { ok: true, id: DEFAULT_PROFILE_ID };
    },
    async select(id) {
      if (!isProfileId(id)) return NO_SUCH_DECK;
      const outcome = await switcher.select(id);
      return outcome.ok ? { ok: true, id } : { ok: false, message: outcome.message };
    },
    async exportDeck(id) {
      if (!isProfileId(id)) return NO_SUCH_DECK;
      const json = store.readJson(id);
      const entry = store.list().find((e) => e.id === id);
      if (!json || !entry) return NO_SUCH_DECK;
      if (!entry.valid) return { ok: false, message: 'This deck has errors; fix them before exporting it.' };
      const result = await exportDeck(json, { loadImage: options.loadImage, now });
      return result.ok ? { ...result, fileName: deckFileName(entry.name) } : result;
    },
    previewImport(text) {
      const result = previewImport(text);
      if (!result.ok) return result;
      const token = randomBytes(16).toString('hex');
      pending = { token, bundle: result.bundle, expiresAt: now().getTime() + IMPORT_TOKEN_TTL_MS };
      return { ok: true, preview: { ...result.preview, token } };
    },
    commitImport(token, acceptRisky) {
      if (!pending || typeof token !== 'string' || token !== pending.token || now().getTime() > pending.expiresAt) {
        pending = undefined;
        return { ok: false, message: 'This import expired. Choose the file again.' };
      }
      const { bundle } = pending;
      const result = commitImport(bundle, { store, dataDir: store.dataDir, acceptRisky: acceptRisky === true });
      // Single-use, except when the user still has to confirm (they may tick the box and retry).
      if (result.ok) pending = undefined;
      return after(result);
    },
  };
}
