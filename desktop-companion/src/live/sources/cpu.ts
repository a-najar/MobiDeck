// CPU load from os.cpus() tick counters: the busy share of the time since the previous sample.

import { cpus } from 'node:os';
import type { KeyStateUpdate } from '../../keystate/hub.ts';
import { clamp01, percent } from '../process.ts';

export interface CpuTimes {
  idle: number;
  total: number;
}

export type CpuTimesReader = () => CpuTimes;

/** Sums the tick counters of every core. */
export const readCpuTimes: CpuTimesReader = () => {
  let idle = 0;
  let total = 0;
  for (const cpu of cpus()) {
    const t = cpu.times;
    idle += t.idle;
    total += t.user + t.nice + t.sys + t.idle + t.irq;
  }
  return { idle, total };
};

/**
 * Returns a sampler: each call gives the busy fraction since the previous call (the first call:
 * since boot, which is a fair first guess and keeps the key from starting blank).
 */
export function createCpuSampler(read: CpuTimesReader): () => number | undefined {
  let previous: CpuTimes | undefined;
  return () => {
    const current = read();
    const base = previous ?? { idle: 0, total: 0 };
    previous = current;
    const total = current.total - base.total;
    if (!(total > 0)) return undefined;
    return clamp01(1 - (current.idle - base.idle) / total);
  };
}

export function cpuOverride(id: string, busy: number | undefined): KeyStateUpdate {
  return busy === undefined ? { id, caption: '…' } : { id, caption: percent(busy), value: clamp01(busy) };
}
