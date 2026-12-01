// v1.4 toggle builtins: what a press does and, where the computer lets us, the real state.
//
//   mute          mac: read/flip "output muted" (AppleScript volume settings)
//                 win: the mute media key; state not readable (stateless key)
//   micMute       mac: input volume 0 = muted; a press sets 0 or restores the last level
//   keepAwake     mac: the caffeinate process marked by MAC_KEEP_AWAKE_ARGS (action-catalog.ts)
//   doNotDisturb  mac: Focus state from ~/Library/DoNotDisturb/DB/Assertions.json when readable
//                 (macOS may need Full Disk Access); macOS has no public way to switch it
//   meeting*      see meeting.ts
//
// Every OS access goes through the injected runner / executor / file reader.

import { homedir } from 'node:os';
import { join } from 'node:path';
import { readFile } from 'node:fs/promises';
import type { Action, Platform } from '../actions/types.ts';
import { MAC_ENV_PRELUDE, NOT_AVAILABLE, buildCommands } from '../actions/build-commands.ts';
import type { CommandExecutor } from '../actions/executor.ts';
import { MAC_KEEP_AWAKE, MAC_KEEP_AWAKE_ARGS } from '../action-catalog.ts';
import type { ToggleBuiltinId } from './config.ts';
import type { OutputRunner } from './process.ts';
import { appleScript } from './process.ts';
import type { PressOutcome } from './service.ts';

export interface ToggleBackend {
  /** The real state, or undefined when it can't be read right now. Absent = never readable. */
  read?(): Promise<boolean | undefined>;
  /** Flips it. `current` is the last state read (undefined if unknown). */
  press(current: boolean | undefined): Promise<PressOutcome>;
}

export type ToggleBackends = Partial<Record<ToggleBuiltinId, ToggleBackend>>;

export interface VolumeSettings {
  outputMuted?: boolean;
  /** 0..100, absent without an input device. */
  inputVolume?: number;
}

/** Parses AppleScript's `get volume settings` record. Pure. */
export function parseVolumeSettings(text: string): VolumeSettings | undefined {
  const muted = /output muted:(true|false)/.exec(text)?.[1];
  const input = /input volume:(\d+)/.exec(text)?.[1];
  if (muted === undefined && input === undefined) return undefined;
  return { ...(muted === undefined ? {} : { outputMuted: muted === 'true' }), ...(input === undefined ? {} : { inputVolume: Number(input) }) };
}

/** Focus is on when the assertion store holds a record. Pure. */
export function parseFocusAssertions(text: string): boolean | undefined {
  try {
    const json = JSON.parse(text) as { data?: Array<{ storeAssertionRecords?: unknown[] }> };
    if (!Array.isArray(json.data)) return undefined;
    return json.data.some((d) => Array.isArray(d.storeAssertionRecords) && d.storeAssertionRecords.length > 0);
  } catch {
    return undefined;
  }
}

export const MAC_SET_INPUT_VOLUME: readonly string[] = [...MAC_ENV_PRELUDE, 'set volume input volume ((mdEnv("MD_VALUE")) as integer)'];
export const DEFAULT_MIC_LEVEL = 75;
export const FOCUS_NOT_SWITCHABLE = 'Turn Focus on or off on the computer; MobiDeck can show it but not change it';

export interface SystemToggleOptions {
  platform: Platform;
  run: OutputRunner;
  executor?: CommandExecutor;
  readText?: (path: string) => Promise<string>;
  home?: string;
}

async function runAction(executor: CommandExecutor | undefined, action: Action, platform: Platform): Promise<PressOutcome> {
  if (!executor) return { ok: false, message: NOT_AVAILABLE };
  const built = buildCommands(action, platform);
  if (!built.ok) return { ok: false, message: built.message };
  const result = await executor.run(built.commands);
  return result.message === undefined ? { ok: result.ok } : { ok: result.ok, message: result.message };
}

export function systemToggleBackends(options: SystemToggleOptions): ToggleBackends {
  const { platform, run, executor } = options;
  if (platform === 'windows') {
    return { mute: { press: () => runAction(executor, { type: 'media', command: 'mute' }, platform) } };
  }
  if (platform !== 'mac') return {};

  // `get volume settings` is cheap, but mute and mic keys refresh together: share one read.
  let volumeRead: { at: number; value: Promise<VolumeSettings | undefined> } | undefined;
  const volume = (): Promise<VolumeSettings | undefined> => {
    const now = Date.now();
    if (!volumeRead || now - volumeRead.at > 500) {
      volumeRead = {
        at: now,
        value: run(appleScript(['get volume settings'])).then((out) => (out.code === 0 ? parseVolumeSettings(out.stdout) : undefined)),
      };
    }
    return volumeRead.value;
  };
  let lastMicLevel = DEFAULT_MIC_LEVEL;
  const readText = options.readText ?? ((path: string) => readFile(path, 'utf8'));
  const focusFile = join(options.home ?? homedir(), 'Library', 'DoNotDisturb', 'DB', 'Assertions.json');

  return {
    mute: {
      read: async () => (await volume())?.outputMuted,
      async press() {
        const outcome = await runAction(executor, { type: 'media', command: 'mute' }, platform);
        volumeRead = undefined;
        return outcome;
      },
    },
    micMute: {
      read: async () => {
        const input = (await volume())?.inputVolume;
        if (input === undefined) return undefined;
        if (input > 0) lastMicLevel = input;
        return input === 0;
      },
      async press(current) {
        if (!executor) return { ok: false, message: NOT_AVAILABLE };
        const target = current === true ? lastMicLevel : 0;
        const result = await executor.run([appleScript(MAC_SET_INPUT_VOLUME, { MD_VALUE: String(target) })]);
        volumeRead = undefined;
        return result.message === undefined ? { ok: result.ok } : { ok: result.ok, message: result.message };
      },
    },
    keepAwake: {
      read: async () => {
        const out = await run({ file: '/usr/bin/pgrep', args: ['-f', '-x', `/usr/bin/caffeinate ${MAC_KEEP_AWAKE_ARGS}`], env: {} });
        // pgrep: 0 = found, 1 = none; anything else = couldn't tell.
        return out.code === 0 ? true : out.code === 1 ? false : undefined;
      },
      press: () => runAction(executor, { type: 'shell', command: MAC_KEEP_AWAKE }, platform),
    },
    doNotDisturb: {
      read: async () => {
        try {
          return parseFocusAssertions(await readText(focusFile));
        } catch {
          return undefined; // not readable without Full Disk Access: stateless
        }
      },
      press: async () => ({ ok: false, message: FOCUS_NOT_SWITCHABLE }),
    },
  };
}
