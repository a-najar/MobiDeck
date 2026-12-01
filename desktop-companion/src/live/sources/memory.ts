// Memory in use. Windows: os.totalmem/freemem. macOS: os.freemem only counts completely unused
// pages (a Mac always looks ~100% full), so we read vm_stat and count what Activity Monitor calls
// "Memory Used": active (app) + wired + compressed pages. Falls back to the os module.

import { freemem, totalmem } from 'node:os';
import type { Platform } from '../../actions/types.ts';
import type { KeyStateUpdate } from '../../keystate/hub.ts';
import type { OutputRunner } from '../process.ts';
import { clamp01, percent } from '../process.ts';

export interface MemoryReading {
  total: number;
  used: number;
}

export type MemoryReader = () => Promise<MemoryReading | undefined>;

/** Parses `vm_stat` output into used bytes (active + wired + compressor pages). Pure. */
export function parseVmStat(text: string): number | undefined {
  const pageSize = /page size of (\d+) bytes/.exec(text)?.[1];
  const pages = (label: string): number | undefined => {
    const match = new RegExp(`^${label}:\\s+(\\d+)\\.?$`, 'm').exec(text)?.[1];
    return match === undefined ? undefined : Number(match);
  };
  const active = pages('Pages active');
  const wired = pages('Pages wired down');
  const compressed = pages('Pages occupied by compressor') ?? 0;
  if (pageSize === undefined || active === undefined || wired === undefined) return undefined;
  return (active + wired + compressed) * Number(pageSize);
}

export function systemMemoryReader(platform: Platform, run: OutputRunner): MemoryReader {
  return async () => {
    const total = totalmem();
    if (platform === 'mac') {
      const out = await run({ file: '/usr/bin/vm_stat', args: [], env: {} });
      const used = out.code === 0 ? parseVmStat(out.stdout) : undefined;
      if (used !== undefined) return { total, used: Math.min(used, total) };
    }
    return { total, used: total - freemem() };
  };
}

const GIB = 1024 ** 3;

export function memoryOverride(id: string, reading: MemoryReading | undefined): KeyStateUpdate {
  if (!reading || !(reading.total > 0)) return { id, caption: 'Not available' };
  const fraction = clamp01(reading.used / reading.total);
  return { id, caption: `${percent(fraction)} · ${(reading.used / GIB).toFixed(1)} GB`, value: fraction };
}
