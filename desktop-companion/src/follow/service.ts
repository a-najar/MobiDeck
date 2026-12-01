// v1.4 follow-the-frontmost-app (track T3). STUB: never emits. Track T3 replaces the body of
// createFollowAppService.
//
// Contract:
// - `setProfile` receives every applied profile; its `followApps` block (or none) is the map.
// - While held (a phone is connected), watch the frontmost app (reuse strip/frontmost.ts's
//   FrontmostSource, injected) and emit a ShowPageMessage when the app changes to one that maps to
//   a page different from the last one emitted. Never repeat the same hint.
// - Matching rules are those of touchStrip.apps (name / bundle id / exe, case-insensitive).

import type { ShowPageMessage } from '../protocol.ts';
import type { ProfileConfig } from '../config.ts';
import type { FrontmostSource } from '../strip/frontmost.ts';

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

export function createFollowAppService(_options: FollowAppServiceOptions = {}): FollowAppService {
  return {
    setProfile() {},
    hold() {},
    subscribe() {
      return () => {};
    },
    close() {},
  };
}
