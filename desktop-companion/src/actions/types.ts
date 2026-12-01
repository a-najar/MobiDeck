// Action model as written in ~/.mobideck/profile.json. Actions never leave this machine.

export type Platform = 'mac' | 'windows' | 'unsupported';

export type MediaCommand = 'playPause' | 'next' | 'previous' | 'volumeUp' | 'volumeDown' | 'mute';
export const MEDIA_COMMANDS: readonly MediaCommand[] = ['playPause', 'next', 'previous', 'volumeUp', 'volumeDown', 'mute'];

export interface HotkeyAction { type: 'hotkey'; keys: string[] }
export interface OpenUrlAction { type: 'openUrl'; url: string }
export interface OpenAppAction { type: 'openApp'; app: string }
export interface MediaAction { type: 'media'; command: MediaCommand; app?: string }
export interface TextAction { type: 'text'; text: string }
export interface ShellAction { type: 'shell'; command: string }
export interface MultiAction { type: 'multi'; actions: Action[]; delayMs: number }
/** Per-platform variant: a missing side means "not available on this computer". */
export interface PlatformVariantAction { type?: undefined; mac?: Action; windows?: Action }

export type Action =
  | HotkeyAction
  | OpenUrlAction
  | OpenAppAction
  | MediaAction
  | TextAction
  | ShellAction
  | MultiAction
  | PlatformVariantAction;

/**
 * One process to spawn. `args` and `env` carry user-supplied values; `file` and any script
 * text inside `args` are constants chosen by this program.
 */
export interface Command {
  file: string;
  args: string[];
  env: Record<string, string>;
  /** Pause before spawning; used for `multi` delays. */
  delayBeforeMs?: number;
}

export type BuildResult = { ok: true; commands: Command[] } | { ok: false; message: string };

export function platformFromNode(nodePlatform: NodeJS.Platform): Platform {
  if (nodePlatform === 'darwin') return 'mac';
  if (nodePlatform === 'win32') return 'windows';
  return 'unsupported';
}
