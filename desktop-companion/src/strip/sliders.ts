// One system slider: coalesces rapid `slide`s (at most one apply in flight; only the latest target
// is applied next), echoes the value once the finger's latest target has been applied, and follows
// changes made on the computer (readings from the monitor).

import type { SliderId } from './config.ts';
import type { SliderBackend } from './levels.ts';
import { clamp01 } from './levels.ts';

/** Readings this soon after an apply may predate it; they'd bounce the slider back. */
export const READING_GRACE_MS = 1500;
export const INITIAL_ESTIMATE = 0.5;

export interface SliderController {
  readonly id: SliderId;
  readonly step: number;
  value(): number;
  /** Should the strip offer this slider right now? */
  available(): boolean;
  slide(target: number): void;
  reading(value: number): void;
  /** Settles when no apply is running (tests, shutdown). */
  idle(): Promise<void>;
}

export interface SliderControllerOptions {
  backend: SliderBackend;
  /** The authoritative/estimated value changed: broadcast `sliderValue`. */
  onValue(value: number): void;
  /** A reading made the slider available for the first time (needsReading backends). */
  onAvailable?(): void;
  onError(message: string): void;
  now?: () => number;
}

export function createSliderController(options: SliderControllerOptions): SliderController {
  const { backend } = options;
  const now = options.now ?? Date.now;
  let current = INITIAL_ESTIMATE;
  let hasReading = false;
  let pending: number | undefined;
  let running: Promise<void> | undefined;
  let lastApplyAt = Number.NEGATIVE_INFINITY;

  const pump = async (): Promise<void> => {
    while (pending !== undefined) {
      const target = pending;
      pending = undefined;
      try {
        current = clamp01(await backend.apply(target, current));
      } catch (error) {
        options.onError(`${backend.id}: ${(error as Error).message}`);
      }
      lastApplyAt = now();
    }
    running = undefined;
    // Echo once the latest target is applied (also after a failure: the phone snaps back).
    options.onValue(current);
  };

  return {
    id: backend.id,
    step: backend.step,
    value: () => current,
    available: () => !backend.needsReading || hasReading,
    slide(target) {
      pending = clamp01(target);
      running ??= pump();
    },
    reading(value) {
      const first = !hasReading;
      hasReading = true;
      if (running || pending !== undefined) return;
      if (!first && now() - lastApplyAt < READING_GRACE_MS) return;
      const changed = Math.abs(value - current) >= backend.step / 2 || first;
      current = clamp01(value);
      if (first && backend.needsReading) options.onAvailable?.();
      if (changed) options.onValue(current);
    },
    async idle() {
      while (running) await running;
    },
  };
}
