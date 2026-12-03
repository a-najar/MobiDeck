// System sliders: volume and brightness. Reading happens in one long-running monitor process per
// platform (a JSON line whenever a level changes); writing is one short command per applied value.
// Scripts are constants; values travel as environment variables (MD_VALUE / MD_STEPS).
//
// macOS volume: absolute (AppleScript `volume settings`). macOS brightness: absolute through the
// private DisplayServices framework (read and set; no Accessibility needed), falling back to
// RELATIVE key codes 144/145 via System Events (16 steps) where that framework is unavailable;
// without a reading the value is an estimate that starts at 0.5.
// Windows volume (Core Audio IAudioEndpointVolume) and brightness (WMI, laptops only) are
// UNTESTED: they were written without a Windows machine.

import type { Command, Platform } from '../actions/types.ts';
import { MAC_ENV_PRELUDE } from '../actions/build-commands.ts';
import type { CommandExecutor } from '../actions/executor.ts';
import type { SliderId } from './config.ts';
import { JXA_PARENT_WATCH, POWERSHELL_PARENT_GONE, createLineWatcher, parentEnv, spawnLines } from './line-process.ts';
import type { LineSpawner } from './line-process.ts';

export type LevelsReading = Partial<Record<SliderId, number>>;

export interface LevelsSource {
  start(onReading: (reading: LevelsReading) => void): void;
  stop(): void;
}

export interface SliderBackend {
  readonly id: SliderId;
  /** Granularity in [0,1] units (sent as the slider's `step`). */
  readonly step: number;
  /** Relative-only: `apply` converts the change since `current` into key steps. */
  readonly relative: boolean;
  /** Only offer the slider once the monitor has produced a reading (e.g. Windows brightness: laptops only). */
  readonly needsReading: boolean;
  /** Applies `target` and resolves with the value to echo (authoritative, or the best estimate). */
  apply(target: number, current: number): Promise<number>;
}

export const MAC_BRIGHTNESS_STEPS = 16;
export const MAC_KEY_BRIGHTNESS_UP = 144;
export const MAC_KEY_BRIGHTNESS_DOWN = 145;
export const LEVELS_POLL_S = 1;

const OSASCRIPT = '/usr/bin/osascript';
const POWERSHELL = 'powershell.exe';
const POWERSHELL_FLAGS = ['-NoProfile', '-NonInteractive', '-Command'];

export const clamp01 = (v: number): number => Math.min(1, Math.max(0, v));
export const roundToStep = (v: number, step: number): number => clamp01(Math.round(v / step) * step);

// ---- macOS ------------------------------------------------------------------------------------

export const MAC_LEVELS_JXA = `ObjC.import('Foundation');
ObjC.import('CoreGraphics');
${JXA_PARENT_WATCH}
function run() {
  var sa = Application.currentApplication();
  sa.includeStandardAdditions = true;
  var getBrightness = function () { return null; };
  try {
    // Private framework, READ-ONLY use. Missing or failing → brightness is estimated instead.
    if ($.NSBundle.bundleWithPath('/System/Library/PrivateFrameworks/DisplayServices.framework').load) {
      ObjC.bindFunction('DisplayServicesGetBrightness', ['int', ['unsigned int', 'float *']]);
      getBrightness = function () {
        var ref = Ref();
        return $.DisplayServicesGetBrightness($.CGMainDisplayID(), ref) === 0 ? ref[0] : null;
      };
    }
  } catch (e) {}
  var out = $.NSFileHandle.fileHandleWithStandardOutput;
  var last = '';
  while (!mdParentGone()) {
    var volume = null, brightness = null;
    try { var v = sa.getVolumeSettings().outputVolume; volume = typeof v === 'number' ? v / 100 : null; } catch (e) {}
    try { brightness = getBrightness(); } catch (e) {}
    var line = JSON.stringify({ volume: volume, brightness: brightness });
    if (line !== last) {
      last = line;
      out.writeData($(line + '\\n').dataUsingEncoding($.NSUTF8StringEncoding));
    }
    delay(${LEVELS_POLL_S});
  }
}`;

// No ASObjC prelude here: under `use framework "Foundation"`, `set volume` receives an ObjC
// object and fails ("Can't make «class ocid» … into type small real", -1700). The value is plain
// digits we generate ourselves, so `system attribute` (MacRoman-decoding) is safe for it.
const MAC_SET_VOLUME = ['set volume output volume ((system attribute "MD_VALUE") as integer)'];

const macBrightnessSteps = (keyCode: number): string[] => [
  ...MAC_ENV_PRELUDE,
  'set mdSteps to (mdEnv("MD_STEPS")) as integer',
  'tell application "System Events"',
  'repeat mdSteps times',
  `key code ${keyCode}`,
  'end repeat',
  'end tell',
];

function osascript(lines: string[], env: Record<string, string> = {}): Command {
  return { file: OSASCRIPT, args: lines.flatMap((line) => ['-e', line]), env };
}

export function macSetVolumeCommand(value: number): Command {
  return osascript(MAC_SET_VOLUME, { MD_VALUE: String(Math.round(clamp01(value) * 100)) });
}

// Absolute brightness through the same private DisplayServices framework the monitor reads
// with. Unlike the brightness keys it needs no Accessibility permission and lands exactly on the
// requested value. Exits non-zero (→ key-step fallback) if the framework is missing or refuses.
export const MAC_SET_BRIGHTNESS_JXA = `ObjC.import('Foundation');
ObjC.import('CoreGraphics');
function run() {
  var raw = $.NSProcessInfo.processInfo.environment.objectForKey('MD_VALUE');
  var value = parseFloat(ObjC.unwrap(raw));
  if (!(value >= 0 && value <= 1)) throw new Error('bad MD_VALUE');
  if (!$.NSBundle.bundleWithPath('/System/Library/PrivateFrameworks/DisplayServices.framework').load) throw new Error('DisplayServices unavailable');
  ObjC.bindFunction('DisplayServicesSetBrightness', ['int', ['unsigned int', 'float']]);
  var status = $.DisplayServicesSetBrightness($.CGMainDisplayID(), value);
  if (status !== 0) throw new Error('DisplayServicesSetBrightness returned ' + status);
  return 'ok';
}`;

export function macSetBrightnessCommand(value: number): Command {
  return { file: OSASCRIPT, args: ['-l', 'JavaScript', '-e', MAC_SET_BRIGHTNESS_JXA], env: { MD_VALUE: clamp01(value).toFixed(4) } };
}

/** `steps` > 0 brightens, < 0 dims; undefined for 0. */
export function macBrightnessCommand(steps: number): Command | undefined {
  if (steps === 0) return undefined;
  return osascript(macBrightnessSteps(steps > 0 ? MAC_KEY_BRIGHTNESS_UP : MAC_KEY_BRIGHTNESS_DOWN), { MD_STEPS: String(Math.min(MAC_BRIGHTNESS_STEPS, Math.abs(steps))) });
}

// ---- Windows (UNTESTED) -----------------------------------------------------------------------

const WINDOWS_AUDIO_TYPE = `Add-Type @'
using System; using System.Runtime.InteropServices;
[Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMdAudioEndpointVolume {
  int RegisterControlChangeNotify(IntPtr p); int UnregisterControlChangeNotify(IntPtr p); int GetChannelCount(out uint c);
  int SetMasterVolumeLevel(float level, Guid ctx); int SetMasterVolumeLevelScalar(float level, Guid ctx);
  int GetMasterVolumeLevel(out float level); int GetMasterVolumeLevelScalar(out float level);
}
[Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMdMMDevice { int Activate(ref Guid iid, int ctx, IntPtr p, [MarshalAs(UnmanagedType.IUnknown)] out object o); }
[Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMdMMDeviceEnumerator { int EnumAudioEndpoints(int f, int s, out IntPtr d); int GetDefaultAudioEndpoint(int flow, int role, out IMdMMDevice d); }
[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MdMMDeviceEnumerator {}
public static class MdAudio {
  static IMdAudioEndpointVolume Endpoint() {
    var e = (IMdMMDeviceEnumerator)(new MdMMDeviceEnumerator());
    IMdMMDevice d; Marshal.ThrowExceptionForHR(e.GetDefaultAudioEndpoint(0, 1, out d));
    var iid = typeof(IMdAudioEndpointVolume).GUID; object o;
    Marshal.ThrowExceptionForHR(d.Activate(ref iid, 23, IntPtr.Zero, out o));
    return (IMdAudioEndpointVolume)o;
  }
  public static float Get() { float v; Marshal.ThrowExceptionForHR(Endpoint().GetMasterVolumeLevelScalar(out v)); return v; }
  public static void Set(float v) { Marshal.ThrowExceptionForHR(Endpoint().SetMasterVolumeLevelScalar(v, Guid.Empty)); }
}
'@;`;

const WINDOWS_READ_BRIGHTNESS = '$b = $null; try { $b = (Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness -ErrorAction Stop | Select-Object -First 1).CurrentBrightness / 100.0 } catch {}';

export const WINDOWS_LEVELS_SCRIPT = `$ErrorActionPreference = 'Stop';
${WINDOWS_AUDIO_TYPE}
$last = '';
while (-not ${POWERSHELL_PARENT_GONE}) {
  $v = $null; try { $v = [MdAudio]::Get() } catch {}
  ${WINDOWS_READ_BRIGHTNESS}
  $line = (@{ volume = $v; brightness = $b } | ConvertTo-Json -Compress);
  if ($line -ne $last) { $last = $line; [Console]::Out.WriteLine($line); [Console]::Out.Flush() }
  Start-Sleep -Milliseconds ${LEVELS_POLL_S * 1000};
}`;

export const WINDOWS_SET_VOLUME = `$ErrorActionPreference = 'Stop';
${WINDOWS_AUDIO_TYPE}
[MdAudio]::Set([float]::Parse($env:MD_VALUE, [Globalization.CultureInfo]::InvariantCulture))`;

export const WINDOWS_SET_BRIGHTNESS = `$ErrorActionPreference = 'Stop';
$m = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightnessMethods | Select-Object -First 1;
Invoke-CimMethod -InputObject $m -MethodName WmiSetBrightness -Arguments @{ Timeout = [uint32]1; Brightness = [byte][int]$env:MD_VALUE } | Out-Null`;

export function windowsSetVolumeCommand(value: number): Command {
  return { file: POWERSHELL, args: [...POWERSHELL_FLAGS, WINDOWS_SET_VOLUME], env: { MD_VALUE: clamp01(value).toFixed(4) } };
}

export function windowsSetBrightnessCommand(value: number): Command {
  return { file: POWERSHELL, args: [...POWERSHELL_FLAGS, WINDOWS_SET_BRIGHTNESS], env: { MD_VALUE: String(Math.round(clamp01(value) * 100)) } };
}

// ---- monitor + backends -----------------------------------------------------------------------

export function levelsCommand(platform: Platform): Command | undefined {
  if (platform === 'mac') return { file: OSASCRIPT, args: ['-l', 'JavaScript', '-e', MAC_LEVELS_JXA], env: {} };
  if (platform === 'windows') return { file: POWERSHELL, args: [...POWERSHELL_FLAGS, WINDOWS_LEVELS_SCRIPT], env: parentEnv() };
  return undefined;
}

/** One monitor line → reading; null/missing/out-of-range values are left out. */
export function parseLevelsLine(line: string): LevelsReading | undefined {
  let data: unknown;
  try {
    data = JSON.parse(line);
  } catch {
    return undefined;
  }
  if (typeof data !== 'object' || data === null) return undefined;
  const r = data as Record<string, unknown>;
  const reading: LevelsReading = {};
  for (const id of ['volume', 'brightness'] as const) {
    const v = r[id];
    if (typeof v === 'number' && Number.isFinite(v) && v >= 0 && v <= 1.0001) reading[id] = clamp01(v);
  }
  return reading;
}

export function createLevelsSource(platform: Platform, logger: { warn(message: string): void }, spawner: LineSpawner = spawnLines): LevelsSource | undefined {
  const command = levelsCommand(platform);
  if (!command) return undefined;
  let listener: ((reading: LevelsReading) => void) | undefined;
  const watcher = createLineWatcher({
    command,
    spawner,
    logger,
    name: 'Volume/brightness monitor',
    onLine(line) {
      const reading = parseLevelsLine(line);
      if (reading) listener?.(reading);
    },
  });
  return {
    start(onReading) {
      listener = onReading;
      watcher.start();
    },
    stop() {
      watcher.stop();
      listener = undefined;
    },
  };
}

async function runOrThrow(executor: CommandExecutor, command: Command): Promise<void> {
  const result = await executor.run([command]);
  if (!result.ok) throw new Error(result.message ?? 'failed');
}

/** The real slider backends for this platform (none on unsupported platforms). */
export function systemSliderBackends(platform: Platform, executor: CommandExecutor): SliderBackend[] {
  if (platform === 'mac') {
    return [
      {
        id: 'volume',
        step: 0.01,
        relative: false,
        needsReading: false,
        async apply(target) {
          await runOrThrow(executor, macSetVolumeCommand(target));
          return roundToStep(target, 0.01);
        },
      },
      {
        id: 'brightness',
        step: 0.01,
        relative: false,
        needsReading: false,
        async apply(target, current) {
          // Absolute and permission-free first; brightness keys (needs Accessibility, 1/16
          // steps) only where DisplayServices isn't available.
          const direct = await executor.run([macSetBrightnessCommand(target)]);
          if (direct.ok) return roundToStep(target, 0.01);
          const steps = Math.round((target - current) * MAC_BRIGHTNESS_STEPS);
          const command = macBrightnessCommand(steps);
          if (command) await runOrThrow(executor, command);
          return clamp01(current + steps / MAC_BRIGHTNESS_STEPS);
        },
      },
    ];
  }
  if (platform === 'windows') {
    return [
      {
        id: 'volume',
        step: 0.01,
        relative: false,
        needsReading: false,
        async apply(target) {
          await runOrThrow(executor, windowsSetVolumeCommand(target));
          return roundToStep(target, 0.01);
        },
      },
      {
        id: 'brightness',
        step: 0.01,
        relative: false,
        needsReading: true,
        async apply(target) {
          await runOrThrow(executor, windowsSetBrightnessCommand(target));
          return roundToStep(target, 0.01);
        },
      },
    ];
  }
  return [];
}
