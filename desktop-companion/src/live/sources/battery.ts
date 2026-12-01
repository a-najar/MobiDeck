// Battery level. macOS: `pmset -g batt`. Windows: Win32_Battery (UNTESTED on a real PC).
// A computer without a battery shows "No battery" rather than a fake 100 %.

import type { Platform } from '../../actions/types.ts';
import type { KeyStateUpdate } from '../../keystate/hub.ts';
import type { OutputRunner } from '../process.ts';
import { clamp01, percent, powershell } from '../process.ts';

export interface BatteryReading {
  /** 0..1 */
  level: number;
  /** On mains power (charging, charged or "not charging" while plugged in). */
  pluggedIn: boolean;
  charging: boolean;
}

/** undefined = this computer has no battery (or it can't be read). */
export type BatteryReader = () => Promise<BatteryReading | undefined>;

/** Parses `pmset -g batt`. Pure. */
export function parsePmsetBatt(text: string): BatteryReading | undefined {
  const line = text.split(/\r?\n/).find((l) => /InternalBattery/.test(l));
  if (!line) return undefined;
  const level = /(\d{1,3})%/.exec(line)?.[1];
  if (level === undefined) return undefined;
  const pluggedIn = /'AC Power'/.test(text);
  const charging = /;\s*charging;/.test(line);
  return { level: clamp01(Number(level) / 100), pluggedIn, charging };
}

/** Parses "<percent>;<BatteryStatus>" from Win32_Battery. Status 2 = on AC; 6–9 = charging. Pure. */
export function parseWindowsBattery(text: string): BatteryReading | undefined {
  const match = /^\s*(\d{1,3})\s*;\s*(\d+)\s*$/m.exec(text);
  if (!match) return undefined;
  const status = Number(match[2]);
  const charging = status >= 6 && status <= 9;
  return { level: clamp01(Number(match[1]) / 100), pluggedIn: status === 2 || charging, charging };
}

const WINDOWS_BATTERY_SCRIPT =
  '$b = Get-CimInstance -ClassName Win32_Battery | Select-Object -First 1; if ($b) { "$($b.EstimatedChargeRemaining);$($b.BatteryStatus)" }';

export function systemBatteryReader(platform: Platform, run: OutputRunner): BatteryReader {
  return async () => {
    if (platform === 'mac') {
      const out = await run({ file: '/usr/bin/pmset', args: ['-g', 'batt'], env: {} });
      return out.code === 0 ? parsePmsetBatt(out.stdout) : undefined;
    }
    if (platform === 'windows') {
      const out = await run(powershell(WINDOWS_BATTERY_SCRIPT));
      return out.code === 0 ? parseWindowsBattery(out.stdout) : undefined;
    }
    return undefined;
  };
}

export function batteryOverride(id: string, reading: BatteryReading | undefined): KeyStateUpdate {
  if (!reading) return { id, caption: 'No battery' };
  return {
    id,
    caption: reading.charging ? `${percent(reading.level)} · charging` : percent(reading.level),
    value: reading.level,
    icon: reading.pluggedIn ? 'battery-charging' : 'battery',
  };
}
