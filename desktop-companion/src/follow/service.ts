// v1.4 follow-the-frontmost-app (track T3): turns "this app came to the front" into a `showPage`
// hint for phones.
//
// Contract:
// - `setProfile` receives every applied profile; its `followApps` block (or none) is the map.
// - While held (a phone is connected), watch the frontmost app (a FrontmostSource, injected — the
//   companion passes a subscriber of the strip's shared watcher, see shared-frontmost.ts) and emit
//   a ShowPageMessage when the app changes to one that maps to a page different from the last one
//   emitted. Never repeat the same hint.
// - Matching rules are those of touchStrip.apps (name / bundle id / exe, case-insensitive); the
//   first matching entry wins. Apps without an entry go to `defaultPage` when there is one, else
//   the phone stays where it is.
// - `followApps.enabled: false` (or no entries and no default page) → the watcher doesn't run.
// - When the last holder lets go, the last hint is forgotten, so a phone that connects later gets
//   the page of the app that is in front at that moment.

import type { ShowPageMessage } from '../protocol.ts';
import type { ProfileConfig } from '../config.ts';
import type { FrontmostApp, FrontmostSource } from '../strip/frontmost.ts';
import { appKeyMatches } from '../strip/app-defaults.ts';
import type { FollowAppsConfig } from './config.ts';

export type ShowPageListener = (message: ShowPageMessage) => void;

export interface FollowAppService {
  setProfile(config: ProfileConfig): void;
  hold(reason: string, active: boolean): void;
  subscribe(listener: ShowPageListener): () => void;
  close(): void;
}

export interface FollowAppServiceOptions {
  /** Injected; the companion passes the same kind of source the strip uses. */
  frontmost?: FrontmostSource;
}

/** PROTOCOL.md: `showPage.app` is display-only, at most 64 chars. */
export const MAX_HINT_APP = 64;

/** The page `app` maps to under `follow`, or undefined (stay on the current page). PURE. */
export function pageForApp(follow: FollowAppsConfig | undefined, app: FrontmostApp): string | undefined {
  if (!follow || !follow.enabled) return undefined;
  const entry = follow.apps.find((candidate) => appKeyMatches(app, candidate.match));
  return entry?.page ?? follow.defaultPage;
}

/** Cuts to `max` UTF-16 units without leaving half a surrogate pair. */
function clip(text: string, max: number): string {
  if (text.length <= max) return text;
  const code = text.charCodeAt(max - 1);
  return text.slice(0, code >= 0xd800 && code <= 0xdbff ? max - 1 : max);
}

function wantsWatcher(follow: FollowAppsConfig | undefined): boolean {
  return follow !== undefined && follow.enabled && (follow.apps.length > 0 || follow.defaultPage !== undefined);
}

export function createFollowAppService(options: FollowAppServiceOptions = {}): FollowAppService {
  const { frontmost } = options;
  const listeners = new Set<ShowPageListener>();
  const holders = new Set<string>();
  let follow: FollowAppsConfig | undefined;
  let pageIds = new Set<string>();
  let watching = false;
  let closed = false;
  let lastHint: string | undefined;

  const onApp = (app: FrontmostApp): void => {
    const pageId = pageForApp(follow, app);
    if (pageId === undefined || pageId === lastHint || !pageIds.has(pageId)) return;
    lastHint = pageId;
    const message: ShowPageMessage = { type: 'showPage', pageId, reason: 'app' };
    const name = app.name.trim();
    if (name) message.app = clip(name, MAX_HINT_APP);
    for (const listener of [...listeners]) listener(message);
  };

  const updateWatching = (): void => {
    const want = !closed && holders.size > 0 && wantsWatcher(follow);
    if (want === watching) return;
    watching = want;
    if (want) frontmost?.start(onApp);
    else {
      frontmost?.stop();
      lastHint = undefined;
    }
  };

  return {
    setProfile(config) {
      follow = config.followApps;
      pageIds = new Set(config.pages.map((page) => page.id));
      // A new mapping doesn't move the phone by itself; the next app switch does.
      if (lastHint !== undefined && !pageIds.has(lastHint)) lastHint = undefined;
      updateWatching();
    },
    hold(reason, active) {
      if (active) holders.add(reason);
      else holders.delete(reason);
      updateWatching();
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    close() {
      closed = true;
      holders.clear();
      updateWatching();
      listeners.clear();
    },
  };
}
