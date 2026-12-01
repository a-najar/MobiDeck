import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import type { Command } from '../actions/types.ts';
import { buildCommands, NOT_AVAILABLE, UNSUPPORTED_PLATFORM } from '../actions/build-commands.ts';
import type { CommandExecutor } from '../actions/executor.ts';
import { MEETING_SHORTCUTS, NO_MEETING_APP, buildMeetingCommands, meetingToggleBackends, parseZoomMeetingMenu, systemMeetingState } from './meeting.ts';

const script = (command: Command | undefined): string => (command?.args ?? []).filter((_, i, all) => all[i - 1] === '-e').join('\n');

describe('meeting actions', () => {
  it('build-commands delegates meeting actions here', () => {
    assert.deepEqual(buildCommands({ type: 'meeting', command: 'toggleMute', app: 'zoom' }, 'mac'), buildMeetingCommands({ type: 'meeting', command: 'toggleMute', app: 'zoom' }, 'mac'));
    assert.deepEqual(buildMeetingCommands({ type: 'meeting', command: 'leave' }, 'unsupported'), { ok: false, message: UNSUPPORTED_PLATFORM });
  });

  it('macOS Zoom: brings Zoom forward only if it is running, then sends ⌘⇧A', () => {
    const built = buildMeetingCommands({ type: 'meeting', command: 'toggleMute', app: 'zoom' }, 'mac');
    assert.ok(built.ok);
    if (!built.ok) return;
    assert.equal(built.commands.length, 1);
    const text = script(built.commands[0]);
    assert.match(text, /if \(not mdDone\) and mdRunning\("zoom\.us"\) then/);
    assert.match(text, /tell application "System Events" to keystroke "a" using \{command down, shift down\}/);
    assert.match(text, /return application appName is running/);
    assert.doesNotMatch(text, /mdRunning\("Microsoft Teams/);
    assert.ok(text.includes(`error "${NO_MEETING_APP}"`));
    assert.doesNotMatch(text, /\bopen\b|launch/, 'never starts an app');
  });

  it('macOS with no app: tries Zoom, then Teams, each with its own shortcut', () => {
    const built = buildMeetingCommands({ type: 'meeting', command: 'toggleVideo' }, 'mac');
    assert.ok(built.ok);
    const text = script(built.ok ? built.commands[0] : undefined);
    const zoom = text.indexOf('"zoom.us"');
    const teams = text.indexOf('"Microsoft Teams"');
    assert.ok(zoom > 0 && teams > zoom);
    assert.match(text, /keystroke "v" using \{command down, shift down\}/);
    assert.match(text, /keystroke "o" using \{command down, shift down\}/);
  });

  it('Meet: the shortcut goes to the frontmost window (the browser tab); it has no leave', () => {
    const mac = buildMeetingCommands({ type: 'meeting', command: 'raiseHand', app: 'meet' }, 'mac');
    assert.ok(mac.ok);
    assert.match(script(mac.ok ? mac.commands[0] : undefined), /keystroke "h" using \{control down, command down\}/);
    const win = buildMeetingCommands({ type: 'meeting', command: 'toggleMute', app: 'meet' }, 'windows');
    assert.ok(win.ok && win.commands[0]?.env['MD_KEYS'] === '^d');
    const leave = buildMeetingCommands({ type: 'meeting', command: 'leave', app: 'meet' }, 'mac');
    assert.ok(!leave.ok && leave.message.startsWith(NOT_AVAILABLE));
  });

  it('Windows: one PowerShell script; targets (process names + SendKeys) travel as JSON in the env', () => {
    const built = buildMeetingCommands({ type: 'meeting', command: 'leave' }, 'windows');
    assert.ok(built.ok);
    if (!built.ok) return;
    const command = built.commands[0]!;
    assert.equal(command.file, 'powershell.exe');
    assert.deepEqual(JSON.parse(command.env['MD_TARGETS'] ?? ''), [
      { p: ['Zoom'], k: '%q' },
      { p: ['ms-teams', 'Teams'], k: '^+h' },
    ]);
    assert.doesNotMatch(command.args.join(' '), /ms-teams|%q|\^\+h/, 'user-facing values are not in the script');
    const teams = buildMeetingCommands({ type: 'meeting', command: 'raiseHand', app: 'teams' }, 'windows');
    assert.ok(teams.ok && JSON.parse(teams.commands[0]?.env['MD_TARGETS'] ?? '')[0].k === '^+k');
  });

  it('every listed shortcut is a valid hotkey on its platform', () => {
    for (const [app, perPlatform] of Object.entries(MEETING_SHORTCUTS)) {
      for (const platform of ['mac', 'windows'] as const) {
        for (const [command, keys] of Object.entries(perPlatform[platform])) {
          const built = buildCommands({ type: 'hotkey', keys: [...(keys ?? [])] }, platform);
          assert.ok(built.ok, `${app} ${platform} ${command}`);
        }
      }
    }
  });
});

describe('meeting state', () => {
  it("reads Zoom's Meeting menu titles", () => {
    assert.deepEqual(parseZoomMeetingMenu(JSON.stringify(['Unmute Audio', 'Start Video', 'Raise Hand'])), { muted: true, cameraOn: false, handRaised: false });
    assert.deepEqual(parseZoomMeetingMenu(JSON.stringify(['Mute Audio', 'Stop Video', 'Lower Hand'])), { muted: false, cameraOn: true, handRaised: true });
    assert.equal(parseZoomMeetingMenu(''), undefined, 'Zoom not running');
    assert.equal(parseZoomMeetingMenu('["Preferences"]'), undefined, 'no meeting');
    assert.equal(parseZoomMeetingMenu('oops'), undefined);
  });

  it('is read on macOS only, without launching Zoom', async () => {
    const calls: Command[] = [];
    const reader = systemMeetingState('mac', async (c) => {
      calls.push(c);
      return { code: 0, stdout: '["Unmute Audio"]' };
    });
    assert.deepEqual(await reader?.(), { muted: true });
    assert.match(calls[0]?.args.join(' ') ?? '', /running\(\)/);
    assert.equal(systemMeetingState('windows', async () => ({ code: 0, stdout: '' })), undefined);
  });

  it('meeting toggles press the auto shortcut and read the matching field', async () => {
    const ran: Command[][] = [];
    const executor: CommandExecutor = {
      run: async (commands) => {
        ran.push(commands);
        return { ok: true };
      },
    };
    const backends = meetingToggleBackends('mac', executor, async () => ({ muted: true, cameraOn: false }));
    assert.equal(await backends.meetingMute?.read?.(), true);
    assert.equal(await backends.meetingCamera?.read?.(), false);
    assert.equal(await backends.meetingHand?.read?.(), undefined);
    assert.deepEqual(await backends.meetingMute?.press(true), { ok: true });
    assert.match(script(ran[0]?.[0]), /keystroke "a" using \{command down, shift down\}/);
    const stateless = meetingToggleBackends('windows', undefined, undefined);
    assert.equal(stateless.meetingHand?.read, undefined, 'unreadable → stateless key');
    assert.deepEqual(await stateless.meetingHand?.press(undefined), { ok: false, message: NOT_AVAILABLE });
  });
});
