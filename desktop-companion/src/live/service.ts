// v1.4 live keys + toggles + meeting state (track T1). STUB: the contract is final, the behaviour
// is not. Track T1 replaces the body of createLiveKeyService (and adds sources under src/live/).
//
// Contract:
// - `setProfile` is called with every applied profile (also on start). The service starts/stops the
//   sources the profile's `live` / `toggle` keys need, and writes their overrides to the hub.
// - Sources run only while `hold('phones', true)` (a phone is connected) or the window previews.
// - `pressToggle` is called by the server for a tap on a `toggle` key; it flips the state (running
//   the toggle's actions through the injected executor) and pushes `{ id, on }` to the hub.
// - All OS access is injected (see LiveDeps) so tests never touch the computer.

import type { CommandExecutor } from '../actions/executor.ts';
import type { Platform } from '../actions/types.ts';
import { NOT_IMPLEMENTED } from '../actions/build-commands.ts';
import type { ConfigKey, ProfileConfig } from '../config.ts';
import type { KeyStateHub } from '../keystate/hub.ts';

export interface PressOutcome {
  ok: boolean;
  message?: string;
}

/** OS readers the sources need; every one is optional and injected (fakes in tests). */
export interface LiveDeps {
  executor?: CommandExecutor;
  now?: () => Date;
}

export interface LiveKeyService {
  setProfile(config: ProfileConfig): void;
  /** Sources run while at least one holder is active. */
  hold(reason: string, active: boolean): void;
  pressToggle(key: ConfigKey): Promise<PressOutcome>;
  close(): void;
}

export interface LiveKeyServiceOptions {
  hub: KeyStateHub;
  platform: Platform;
  deps?: LiveDeps;
}

export function createLiveKeyService(_options: LiveKeyServiceOptions): LiveKeyService {
  return {
    setProfile() {},
    hold() {},
    async pressToggle() {
      return { ok: false, message: NOT_IMPLEMENTED };
    },
    close() {},
  };
}
