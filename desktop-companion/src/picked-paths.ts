// Short-lived allow-list of paths the main process got from its own native open dialog. The window
// may only name a path for "Open file or folder…" if it is in here, so a compromised or buggy
// window cannot point a key at an arbitrary path. PURE apart from the injected clock.

import type { PickedPath } from './action-catalog.ts';

export const PICKED_PATH_TTL_MS = 10 * 60 * 1000;
export const MAX_PICKED_PATHS = 16;

export interface PickedPaths {
  remember(picked: PickedPath): void;
  /** The remembered entry for exactly this path, if it hasn't expired. */
  find(path: string): PickedPath | undefined;
}

export function createPickedPaths(now: () => number = Date.now, ttlMs = PICKED_PATH_TTL_MS, max = MAX_PICKED_PATHS): PickedPaths {
  const entries = new Map<string, { picked: PickedPath; at: number }>();
  const prune = (): void => {
    const t = now();
    for (const [path, entry] of entries) if (t - entry.at > ttlMs) entries.delete(path);
  };
  return {
    remember(picked) {
      prune();
      entries.delete(picked.path); // re-insert: newest last
      entries.set(picked.path, { picked: { path: picked.path, isDirectory: picked.isDirectory }, at: now() });
      while (entries.size > max) entries.delete(entries.keys().next().value as string);
    },
    find(path) {
      prune();
      const entry = entries.get(path);
      return entry ? { ...entry.picked } : undefined;
    },
  };
}
