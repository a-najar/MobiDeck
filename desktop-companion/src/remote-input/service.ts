// v1.4 remote input — trackpad & keyboard mode (track T5).
//
// Contract:
// - The server has already validated, clamped (±1000) and rate-limited every call, and has
//   checked that remote input is enabled in settings.json (features `pointer` / `keyboard`).
// - Implementations scale pointer/scroll by settings.remoteInput.pointerSpeed, coalesce if they
//   need to, and must release any button left `down` after STUCK_BUTTON_RELEASE_MS without its
//   `up`, and on `releaseAll` (the server calls it when a connection that used input closes).
//
// Events are posted by an InputBackend. The real one is a single long-lived helper process per
// platform (mac-helper.ts: CGEvent via JXA; windows-helper.ts: SendInput via PowerShell), so
// events stay in order and cost well under a millisecond each. Tests inject a fake backend and
// never move the real pointer or type.

import type { ClickState, PointerButton } from '../protocol.ts';
import { STUCK_BUTTON_RELEASE_MS } from '../protocol.ts';
import type { Modifier } from '../actions/keys.ts';
import type { Platform } from '../actions/types.ts';
import { UNSUPPORTED_PLATFORM } from '../actions/build-commands.ts';
import { accessibilityHint } from '../actions/executor.ts';
import type { RemoteInputSettings } from '../settings.ts';
import type { HelperReply, InputCommand } from './commands.ts';
import { encodeInputCommand } from './commands.ts';
import { createHelperProcess } from './helper-process.ts';
import type { SpawnHelper } from './helper-process.ts';
import { macInputHelperSpawn } from './mac-helper.ts';
import { windowsInputHelperSpawn } from './windows-helper.ts';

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

/** Posts input events. `send` must forward commands in call order. */
export interface InputBackend {
  send(command: InputCommand): Promise<HelperReply>;
  close(): void;
}

export interface RemoteInputOptions {
  platform: Platform;
  settings: RemoteInputSettings;
  /** Defaults to the platform helper process. Tests inject a fake. */
  backend?: InputBackend;
  /** The app macOS attributes our events to, for the Accessibility hint. */
  responsibleApp?: string;
  /** macOS refused the events (Accessibility not granted) — the window shows how to fix it. */
  onAccessibilityBlocked?(): void;
  now?: () => number;
  setTimer?: (callback: () => void, ms: number) => unknown;
  clearTimer?: (handle: unknown) => void;
}

export const REMOTE_INPUT_OFF = 'Remote input is turned off on the computer';
/** At most one failure per this interval goes back to the phone; the rest are dropped quietly. */
export const FAILURE_REPORT_INTERVAL_MS = 2_000;

/** The real backend for this platform: one persistent helper process. */
export function createHelperBackend(platform: 'mac' | 'windows', options: { spawn?: SpawnHelper; dryRun?: boolean } = {}): InputBackend {
  const spec = platform === 'mac' ? macInputHelperSpawn(options) : windowsInputHelperSpawn(options);
  const helper = createHelperProcess({ spec, ...(options.spawn ? { spawn: options.spawn } : {}) });
  return {
    send(command) {
      const encoded = encodeInputCommand(command, platform);
      return encoded.ok ? helper.send(encoded.line) : Promise.resolve({ kind: 'err', message: encoded.message });
    },
    close: () => helper.close(),
  };
}

/** Integer deltas out, fractional remainders carried to the next call (no drift at slow speeds). */
class SubpixelAccumulator {
  private rx = 0;
  private ry = 0;

  take(dx: number, dy: number): [number, number] {
    this.rx += dx;
    this.ry += dy;
    const ix = Math.trunc(this.rx);
    const iy = Math.trunc(this.ry);
    this.rx -= ix;
    this.ry -= iy;
    return [ix, iy];
  }

  reset(): void {
    this.rx = 0;
    this.ry = 0;
  }
}

export function createRemoteInput(options: RemoteInputOptions): RemoteInput {
  const { platform } = options;
  const now = options.now ?? Date.now;
  const setTimer = options.setTimer ?? ((cb: () => void, ms: number) => setTimeout(cb, ms).unref());
  const clearTimer = options.clearTimer ?? ((h: unknown) => clearTimeout(h as ReturnType<typeof setTimeout>));
  const hint = accessibilityHint(options.responsibleApp);

  let settings: RemoteInputSettings = { ...options.settings };
  let backend: InputBackend | undefined = options.backend;
  const pointerAcc = new SubpixelAccumulator();
  const scrollAcc = new SubpixelAccumulator();
  /** Buttons the phone holds down, with their stuck-button release timer. */
  const held = new Map<PointerButton, unknown>();
  let lastFailureReportAt = Number.NEGATIVE_INFINITY;
  let lastAxReportAt = Number.NEGATIVE_INFINITY;

  const getBackend = (): InputBackend | undefined => {
    if (platform === 'unsupported') return undefined;
    backend ??= createHelperBackend(platform);
    return backend;
  };

  const report = (message: string): InputOutcome => {
    const t = now();
    if (t - lastFailureReportAt < FAILURE_REPORT_INTERVAL_MS) return { ok: true };
    lastFailureReportAt = t;
    return { ok: false, message };
  };

  const toOutcome = (reply: HelperReply): InputOutcome => {
    if (reply.kind === 'ok') return { ok: true };
    if (reply.kind === 'ax') {
      const t = now();
      if (t - lastAxReportAt >= FAILURE_REPORT_INTERVAL_MS) {
        lastAxReportAt = t;
        options.onAccessibilityBlocked?.();
      }
      return report(hint);
    }
    return report(reply.message);
  };

  /** Sends synchronously (so call order = event order) and maps the reply. */
  const run = (command: InputCommand, evenWhenOff = false): Promise<InputOutcome> => {
    if (!settings.enabled && !evenWhenOff) return Promise.resolve(report(REMOTE_INPUT_OFF));
    const target = getBackend();
    if (!target) return Promise.resolve(report(UNSUPPORTED_PLATFORM));
    return target.send(command).then(toOutcome, () => report('Remote input failed'));
  };

  const release = (button: PointerButton): Promise<InputOutcome> => {
    const timer = held.get(button);
    if (timer === undefined) return Promise.resolve({ ok: true });
    held.delete(button);
    clearTimer(timer);
    // Letting go is always allowed, also right after remote input was switched off.
    return run({ kind: 'button', button, down: false }, true);
  };

  const releaseAll = (): void => {
    for (const button of [...held.keys()]) void release(button);
    pointerAcc.reset();
    scrollAcc.reset();
  };

  const scaled = (value: number): number => value * settings.pointerSpeed;

  return {
    setSettings(next) {
      settings = { ...next };
      if (!settings.enabled) {
        releaseAll();
        backend?.close();
        if (!options.backend) backend = undefined; // a fresh helper when it's switched on again
      }
    },
    pointer(dx, dy) {
      const [x, y] = pointerAcc.take(scaled(dx), scaled(dy));
      if (x === 0 && y === 0) return Promise.resolve({ ok: true });
      return run({ kind: 'move', dx: x, dy: y });
    },
    scroll(dx, dy) {
      const [x, y] = scrollAcc.take(scaled(dx), scaled(dy));
      if (x === 0 && y === 0) return Promise.resolve({ ok: true });
      return run({ kind: 'scroll', dx: x, dy: y });
    },
    click(button, state) {
      if (state === 'up') return release(button);
      if (state === 'down') {
        const previous = held.get(button);
        if (previous !== undefined) clearTimer(previous);
        held.set(button, setTimer(() => void release(button), STUCK_BUTTON_RELEASE_MS));
        // Already down: only the safety timer restarts; a second `down` event would confuse apps.
        return previous !== undefined ? Promise.resolve({ ok: true }) : run({ kind: 'button', button, down: true });
      }
      // A plain click while the same button is held (a drag) finishes the drag instead.
      if (held.has(button)) return release(button);
      const down = run({ kind: 'button', button, down: true });
      const up = run({ kind: 'button', button, down: false });
      return Promise.all([down, up]).then(([a, b]) => (a.ok ? b : a));
    },
    typeText(text) {
      return run({ kind: 'text', text });
    },
    typeKey(key, modifiers) {
      return run({ kind: 'key', key, modifiers: [...new Set(modifiers)] });
    },
    releaseAll,
    close() {
      releaseAll();
      backend?.close();
    },
  };
}
