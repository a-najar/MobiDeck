// Test doubles for the strip's OS access. Not shipped (excluded from the app build).

import type { Command } from '../actions/types.ts';
import type { LineProcess, LineSpawner } from '../strip/line-process.ts';
import type { FrontmostApp, FrontmostSource } from '../strip/frontmost.ts';
import type { LevelsReading, LevelsSource, SliderBackend } from '../strip/levels.ts';
import type { SliderId } from '../strip/config.ts';

export interface FakeProcess extends LineProcess {
  command: Command;
  killed: boolean;
  line(text: string): void;
  exit(reason?: string): void;
}

export function fakeSpawner(): { spawner: LineSpawner; procs: FakeProcess[] } {
  const procs: FakeProcess[] = [];
  const spawner: LineSpawner = (command, onLine, onExit) => {
    const proc: FakeProcess = {
      command,
      killed: false,
      kill() {
        proc.killed = true;
      },
      line: (text) => onLine(text),
      exit: (reason = 'exited with 1') => onExit(reason),
    };
    procs.push(proc);
    return proc;
  };
  return { spawner, procs };
}

export class FakeFrontmost implements FrontmostSource {
  listener: ((app: FrontmostApp) => void) | undefined;
  starts = 0;
  start(onChange: (app: FrontmostApp) => void): void {
    this.starts++;
    this.listener = onChange;
  }
  stop(): void {
    this.listener = undefined;
  }
  get active(): boolean {
    return this.listener !== undefined;
  }
  emit(app: FrontmostApp): void {
    this.listener?.(app);
  }
}

export class FakeLevels implements LevelsSource {
  listener: ((reading: LevelsReading) => void) | undefined;
  start(onReading: (reading: LevelsReading) => void): void {
    this.listener = onReading;
  }
  stop(): void {
    this.listener = undefined;
  }
  get active(): boolean {
    return this.listener !== undefined;
  }
  emit(reading: LevelsReading): void {
    this.listener?.(reading);
  }
}

/** Records applied targets; `gate` lets a test hold an apply "in flight". */
export class FakeSlider implements SliderBackend {
  readonly applied: Array<{ target: number; current: number }> = [];
  gate: Promise<void> | undefined;
  fail = false;
  readonly id: SliderId;
  readonly step: number;
  readonly relative: boolean;
  readonly needsReading: boolean;
  constructor(id: SliderId, options: { step?: number; relative?: boolean; needsReading?: boolean } = {}) {
    this.id = id;
    this.step = options.step ?? 0.01;
    this.relative = options.relative ?? false;
    this.needsReading = options.needsReading ?? false;
  }
  async apply(target: number, current: number): Promise<number> {
    this.applied.push({ target, current });
    if (this.gate) await this.gate;
    if (this.fail) throw new Error('backend failed');
    return Math.round(target / this.step) * this.step;
  }
}
