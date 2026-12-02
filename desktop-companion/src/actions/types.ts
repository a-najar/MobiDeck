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
/**
 * v1.4: a pause, valid ONLY as a step of a `multi`. The pause before a step is the multi's
 * `delayMs` plus every `delay` step between it and the previous non-delay step.
 */
export interface DelayAction { type: 'delay'; ms: number }

/** v1.4 meeting controls (Zoom / Teams / Meet). */
export type MeetingCommand = 'toggleMute' | 'toggleVideo' | 'raiseHand' | 'leave';
export const MEETING_COMMANDS: readonly MeetingCommand[] = ['toggleMute', 'toggleVideo', 'raiseHand', 'leave'];
export type MeetingApp = 'zoom' | 'teams' | 'meet';
export const MEETING_APPS: readonly MeetingApp[] = ['zoom', 'teams', 'meet'];
/** `app` absent → whichever supported meeting app is running / frontmost. */
export interface MeetingAction { type: 'meeting'; command: MeetingCommand; app?: MeetingApp }

/** v1.4: types the profile snippet `snippet` (by id) with its placeholders expanded at press time. */
export interface SnippetAction { type: 'snippet'; snippet: string }

/** v1.4: pastes the `index`-th most recent clipboard item (0 = newest). Needs clipboard history on. */
export interface PasteClipAction { type: 'pasteClip'; index: number }
/**
 * v1.6 relay: send this computer's clipboard / chosen files to another computer through the phone.
 * `to` is a serverId or "other" (the only other computer the phone is connected to); `toName` is
 * the target's name when the key was made (display only).
 */
export interface SendClipboardAction { type: 'sendClipboard'; to: string; toName?: string }
export interface SendFilesAction { type: 'sendFiles'; to: string; toName?: string }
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
  | DelayAction
  | MeetingAction
  | SnippetAction
  | PasteClipAction
  | SendClipboardAction
  | SendFilesAction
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
