// v1.4 meeting controls (Zoom / Microsoft Teams / Google Meet), from each app's documented
// keyboard shortcuts:
//   Zoom   mac ⌘⇧A mute · ⌘⇧V video · ⌥Y raise/lower hand · ⌘W leave (Zoom asks to confirm)
//          win Alt+A · Alt+V · Alt+Y · Alt+Q (Zoom asks to confirm)
//   Teams  mac ⌘⇧M · ⌘⇧O · ⌘⇧K · ⌘⇧H        win Ctrl+Shift+M · O · K · H
//   Meet   mac ⌘D · ⌘E · ⌃⌘H                win Ctrl+D · Ctrl+E · Ctrl+Alt+H (no leave shortcut)
//
// Zoom and Teams are desktop apps: the command brings the app forward first — only if it is
// already running, never launching it — then sends the shortcut. Meet runs in a browser tab, so
// its shortcuts go to the frontmost window (the Meet tab must be in front). With no `app` on the
// action, the first running of Zoom, Teams is used.
//
// State: Zoom's "Meeting" menu (read through System Events, needs Accessibility) says whether the
// mic is muted, the video on and the hand raised. Teams and Meet expose nothing readable, so their
// keys stay stateless.

import type { BuildResult, Command, MeetingAction, MeetingApp, MeetingCommand, Platform } from '../actions/types.ts';
import { buildCommands, NOT_AVAILABLE, UNSUPPORTED_PLATFORM } from '../actions/build-commands.ts';
import type { CommandExecutor } from '../actions/executor.ts';
import type { OutputRunner } from './process.ts';
import { jxa, powershell } from './process.ts';
import type { PressOutcome } from './service.ts';
import type { ToggleBackend } from './toggles.ts';

type DesktopPlatform = 'mac' | 'windows';

export const MEETING_SHORTCUTS: Readonly<Record<MeetingApp, Readonly<Record<DesktopPlatform, Readonly<Partial<Record<MeetingCommand, readonly string[]>>>>>>> = {
  zoom: {
    mac: { toggleMute: ['cmd', 'shift', 'a'], toggleVideo: ['cmd', 'shift', 'v'], raiseHand: ['alt', 'y'], leave: ['cmd', 'w'] },
    windows: { toggleMute: ['alt', 'a'], toggleVideo: ['alt', 'v'], raiseHand: ['alt', 'y'], leave: ['alt', 'q'] },
  },
  teams: {
    mac: { toggleMute: ['cmd', 'shift', 'm'], toggleVideo: ['cmd', 'shift', 'o'], raiseHand: ['cmd', 'shift', 'k'], leave: ['cmd', 'shift', 'h'] },
    windows: { toggleMute: ['ctrl', 'shift', 'm'], toggleVideo: ['ctrl', 'shift', 'o'], raiseHand: ['ctrl', 'shift', 'k'], leave: ['ctrl', 'shift', 'h'] },
  },
  meet: {
    mac: { toggleMute: ['cmd', 'd'], toggleVideo: ['cmd', 'e'], raiseHand: ['ctrl', 'cmd', 'h'] },
    windows: { toggleMute: ['ctrl', 'd'], toggleVideo: ['ctrl', 'e'], raiseHand: ['ctrl', 'alt', 'h'] },
  },
};

export const MEETING_APP_NAMES: Readonly<Record<MeetingApp, string>> = { zoom: 'Zoom', teams: 'Microsoft Teams', meet: 'Google Meet' };

/** Application names (macOS) / process names (Windows) of the desktop meeting apps. Constants. */
const MAC_APPS: Readonly<Record<'zoom' | 'teams', readonly string[]>> = {
  zoom: ['zoom.us'],
  teams: ['Microsoft Teams', 'Microsoft Teams classic'],
};
const WINDOWS_PROCESSES: Readonly<Record<'zoom' | 'teams', readonly string[]>> = {
  zoom: ['Zoom'],
  teams: ['ms-teams', 'Teams'],
};

/** Desktop apps tried, in order, when the action names none. */
const AUTO_APPS: readonly ('zoom' | 'teams')[] = ['zoom', 'teams'];

export const NO_MEETING_APP = 'No Zoom or Microsoft Teams meeting app is running';

function hotkeyCommand(keys: readonly string[], platform: DesktopPlatform): Command | undefined {
  const built = buildCommands({ type: 'hotkey', keys: [...keys] }, platform);
  return built.ok ? built.commands[0] : undefined;
}

/** The `tell application "System Events" to keystroke …` line buildCommands made (whitelisted tokens only). */
function macKeystrokeLine(keys: readonly string[]): string | undefined {
  const command = hotkeyCommand(keys, 'mac');
  return command?.args[1];
}

const MAC_HELPERS: readonly string[] = [
  'on mdRunning(appName)',
  'try',
  'return application appName is running',
  'on error',
  'return false',
  'end try',
  'end mdRunning',
  'on mdFront(appName)',
  'tell application appName to activate',
  'delay 0.25',
  'end mdFront',
  'set mdDone to false',
];

function buildMac(command: MeetingCommand, apps: readonly ('zoom' | 'teams')[]): BuildResult {
  const lines = [...MAC_HELPERS];
  for (const app of apps) {
    const keys = MEETING_SHORTCUTS[app].mac[command];
    const keystroke = keys && macKeystrokeLine(keys);
    if (!keystroke) continue;
    for (const name of MAC_APPS[app]) {
      lines.push(`if (not mdDone) and mdRunning("${name}") then`, `mdFront("${name}")`, keystroke, 'set mdDone to true', 'end if');
    }
  }
  lines.push(`if not mdDone then error "${NO_MEETING_APP}"`);
  return { ok: true, commands: [{ file: '/usr/bin/osascript', args: lines.flatMap((line) => ['-e', line]), env: {} }] };
}

export const WINDOWS_MEETING_SCRIPT =
  '$targets = $env:MD_TARGETS | ConvertFrom-Json; ' +
  'foreach ($t in $targets) { ' +
  '$p = Get-Process -Name $t.p -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1; ' +
  'if ($p) { $ws = New-Object -ComObject WScript.Shell; [void]$ws.AppActivate($p.Id); Start-Sleep -Milliseconds 250; ' +
  'Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait($t.k); exit 0 } }; ' +
  `[Console]::Error.WriteLine('${NO_MEETING_APP}'); exit 1`;

function buildWindows(command: MeetingCommand, apps: readonly ('zoom' | 'teams')[]): BuildResult {
  const targets: Array<{ p: readonly string[]; k: string }> = [];
  for (const app of apps) {
    const keys = MEETING_SHORTCUTS[app].windows[command];
    const sendKeys = keys && hotkeyCommand(keys, 'windows')?.env['MD_KEYS'];
    if (sendKeys) targets.push({ p: WINDOWS_PROCESSES[app], k: sendKeys });
  }
  if (targets.length === 0) return { ok: false, message: NOT_AVAILABLE };
  return { ok: true, commands: [powershell(WINDOWS_MEETING_SCRIPT, { MD_TARGETS: JSON.stringify(targets) })] };
}

/** PURE: the processes a meeting action runs (the hook build-commands.ts calls). */
export function buildMeetingCommands(action: MeetingAction, platform: Platform): BuildResult {
  if (platform === 'unsupported') return { ok: false, message: UNSUPPORTED_PLATFORM };
  if (action.app === 'meet') {
    const keys = MEETING_SHORTCUTS.meet[platform][action.command];
    if (!keys) return { ok: false, message: `${NOT_AVAILABLE}: Google Meet has no shortcut to leave a call` };
    const command = hotkeyCommand(keys, platform);
    return command ? { ok: true, commands: [command] } : { ok: false, message: NOT_AVAILABLE };
  }
  const apps = action.app === undefined ? AUTO_APPS : [action.app];
  return platform === 'mac' ? buildMac(action.command, apps) : buildWindows(action.command, apps);
}

// ---- state -------------------------------------------------------------------------------------

export interface MeetingState {
  muted?: boolean;
  cameraOn?: boolean;
  handRaised?: boolean;
}

export type MeetingStateReader = () => Promise<MeetingState | undefined>;

export const MAC_ZOOM_MENU_JXA = `function run() {
  var zoom;
  try { zoom = Application('zoom.us'); if (!zoom.running()) return ''; } catch (e) { return ''; }
  var proc = Application('System Events').processes.byName('zoom.us');
  return JSON.stringify(proc.menuBars[0].menuBarItems.byName('Meeting').menus[0].menuItems.name());
}`;

/** Reads Zoom's "Meeting" menu item titles. Pure. No meeting / unknown titles → fields left out. */
export function parseZoomMeetingMenu(text: string): MeetingState | undefined {
  let names: unknown;
  try {
    names = JSON.parse(text.trim() || 'null');
  } catch {
    return undefined;
  }
  if (!Array.isArray(names)) return undefined;
  const has = (title: string): boolean => names.some((n) => typeof n === 'string' && n.trim().toLowerCase() === title);
  const state: MeetingState = {};
  if (has('unmute audio')) state.muted = true;
  else if (has('mute audio')) state.muted = false;
  if (has('stop video')) state.cameraOn = true;
  else if (has('start video')) state.cameraOn = false;
  if (has('lower hand')) state.handRaised = true;
  else if (has('raise hand')) state.handRaised = false;
  return Object.keys(state).length > 0 ? state : undefined;
}

export function systemMeetingState(platform: Platform, run: OutputRunner): MeetingStateReader | undefined {
  if (platform !== 'mac') return undefined;
  return async () => {
    const out = await run(jxa(MAC_ZOOM_MENU_JXA));
    return out.code === 0 ? parseZoomMeetingMenu(out.stdout) : undefined;
  };
}

/** Toggle backends for the meeting builtins: the shortcut on press, Zoom's menu (if readable) for state. */
export function meetingToggleBackends(
  platform: Platform,
  executor: CommandExecutor | undefined,
  readState: MeetingStateReader | undefined,
): Partial<Record<'meetingMute' | 'meetingCamera' | 'meetingHand', ToggleBackend>> {
  const backend = (command: MeetingCommand, field: keyof MeetingState): ToggleBackend => ({
    ...(readState ? { read: async () => (await readState())?.[field] } : {}),
    async press(): Promise<PressOutcome> {
      if (!executor) return { ok: false, message: NOT_AVAILABLE };
      const built = buildMeetingCommands({ type: 'meeting', command }, platform);
      if (!built.ok) return { ok: false, message: built.message };
      const result = await executor.run(built.commands);
      return result.message === undefined ? { ok: result.ok } : { ok: result.ok, message: result.message };
    },
  });
  return {
    meetingMute: backend('toggleMute', 'muted'),
    meetingCamera: backend('toggleVideo', 'cameraOn'),
    meetingHand: backend('raiseHand', 'handRaised'),
  };
}
