// v1.4 remote input — trackpad & keyboard mode (track T5). STUB: every call answers "not
// implemented". Track T5 replaces createRemoteInput's body (posting events through an injected
// backend; tests use a fake backend and must never move the real pointer or type).
//
// Contract:
// - The server has already validated, clamped (±1000) and rate-limited every call, and has
//   checked that remote input is enabled in settings.json (features `pointer` / `keyboard`).
// - Implementations scale pointer/scroll by settings.remoteInput.pointerSpeed, coalesce if they
//   need to, and must release any button left `down` after STUCK_BUTTON_RELEASE_MS without its
//   `up`, and on `releaseAll` (the server calls it when a connection that used input closes).

import type { ClickState, PointerButton } from '../protocol.ts';
import type { Modifier } from '../actions/keys.ts';
import type { Platform } from '../actions/types.ts';
import { NOT_IMPLEMENTED } from '../actions/build-commands.ts';
import type { RemoteInputSettings } from '../settings.ts';

export interface InputOutcome {
  ok: boolean;
  message?: string;
}

export interface RemoteInput {
  setSettings(settings: RemoteInputSettings): void;
  pointer(dx: number, dy: number): Promise<InputOutcome>;
  scroll(dx: number, dy: number): Promise<InputOutcome>;
  click(button: PointerButton, state: ClickState): Promise<InputOutcome>;
  typeText(text: string): Promise<InputOutcome>;
  typeKey(key: string, modifiers: readonly Modifier[]): Promise<InputOutcome>;
  /** Releases held buttons/modifiers (a connection closed). */
  releaseAll(): void;
  close(): void;
}

export interface RemoteInputOptions {
  platform: Platform;
  settings: RemoteInputSettings;
}

export function createRemoteInput(_options: RemoteInputOptions): RemoteInput {
  const notYet = async (): Promise<InputOutcome> => ({ ok: false, message: NOT_IMPLEMENTED });
  return {
    setSettings() {},
    pointer: notYet,
    scroll: notYet,
    click: notYet,
    typeText: notYet,
    typeKey: notYet,
    releaseAll() {},
    close() {},
  };
}
