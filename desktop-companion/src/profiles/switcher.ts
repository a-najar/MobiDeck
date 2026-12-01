// v1.4 profiles — several decks, switched from the phone or the window (track T6). Without a
// switcher the server doesn't advertise `profiles` (and answers selectProfile FEATURE_DISABLED).
//
// Contract:
// - Storage: the current <dataDir>/profile.json stays the profile with id "default"; further
//   decks live in <dataDir>/profiles/<id>.json (same schema, validated by validateProfileConfig).
//   The active id is settings.json `activeProfile` (see settings.ts).
// - `select(id)` makes it active for the whole desktop, persists that, and makes the companion
//   publish the new profile (layout to every phone; profile.id = the active id), then notifies
//   subscribers so the server broadcasts a `profiles` message.
//
// Design choice (documented in README "Profiles"): the active profile is GLOBAL to the desktop,
// not per phone. Keys run actions on this one computer, so two phones showing two different decks
// would make "what does this key do right now" depend on which phone you hold; the protocol
// (PROTOCOL.md §Profiles) fixes it as global too.

import type { WireProfileSummary } from '../protocol.ts';
import { formatErrors } from '../config.ts';
import type { ProfileConfig } from '../config.ts';
import { DEFAULT_PROFILE_ID, MAX_PROFILES, isProfileId } from './store.ts';
import type { ProfileStore } from './store.ts';

export type SelectOutcome = { ok: true } | { ok: false; code: 'UNKNOWN_PROFILE'; message: string } | { ok: false; code: 'FAILED'; message: string };

export interface ProfileSwitcher {
  activeId(): string;
  list(): WireProfileSummary[];
  select(id: string): Promise<SelectOutcome>;
  subscribe(listener: () => void): () => void;
}

export interface ProfileSwitcherOptions {
  store: ProfileStore;
  /** The persisted active id (settings.json `activeProfile`), if any. */
  getActive(): string | undefined;
  /** Persists the active id (undefined = the default profile.json). */
  setActive(id: string | undefined): void;
  /** Publishes [config] to phones and watches [id]'s file from now on. Called after setActive. */
  activate(id: string, config: ProfileConfig): Promise<void>;
}

/** A switcher the companion and the window share. */
export interface ManagedProfileSwitcher extends ProfileSwitcher {
  /** Re-reads the list (after create / rename / delete / an edit) and notifies if it changed. */
  changed(): void;
  /** Path of the active deck's file. */
  activePath(): string;
}

export function createProfileSwitcher(options: ProfileSwitcherOptions): ManagedProfileSwitcher {
  const { store } = options;
  const listeners = new Set<() => void>();
  let queue: Promise<unknown> = Promise.resolve();

  const activeId = (): string => {
    const persisted = options.getActive();
    return persisted !== undefined && persisted !== DEFAULT_PROFILE_ID && store.has(persisted) ? persisted : DEFAULT_PROFILE_ID;
  };

  // Only valid decks are offered to phones: an invalid one could not be switched to anyway.
  const list = (): WireProfileSummary[] =>
    store
      .list()
      .filter((entry) => entry.valid)
      .slice(0, MAX_PROFILES)
      .map((entry) => ({ id: entry.id, name: entry.name }));

  let lastSent = JSON.stringify({ active: activeId(), list: list() });
  const notifyIfChanged = (): void => {
    const now = JSON.stringify({ active: activeId(), list: list() });
    if (now === lastSent) return;
    lastSent = now;
    for (const listener of [...listeners]) listener();
  };

  const doSelect = async (id: string): Promise<SelectOutcome> => {
    if (!isProfileId(id) || !store.has(id)) return { ok: false, code: 'UNKNOWN_PROFILE', message: `There is no deck "${id.slice(0, 64)}" on this computer.` };
    const loaded = store.load(id);
    if (!loaded) return { ok: false, code: 'UNKNOWN_PROFILE', message: `There is no deck "${id}" on this computer.` };
    if (!loaded.ok) return { ok: false, code: 'FAILED', message: `The deck "${id}" has errors and can't be shown:\n${formatErrors(loaded.errors)}` };
    if (id === activeId()) return { ok: true };
    options.setActive(id === DEFAULT_PROFILE_ID ? undefined : id);
    try {
      await options.activate(id, loaded.config);
    } finally {
      notifyIfChanged();
    }
    return { ok: true };
  };

  return {
    activeId,
    list,
    select(id) {
      // One switch at a time, so two quick taps can't interleave publishes.
      const next = queue.then(() => doSelect(id));
      queue = next.catch(() => undefined);
      return next.catch((error: unknown) => ({ ok: false, code: 'FAILED', message: (error as Error).message }) as const);
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    changed: notifyIfChanged,
    activePath: () => store.pathFor(activeId()) ?? store.pathFor(DEFAULT_PROFILE_ID) ?? '',
  };
}
