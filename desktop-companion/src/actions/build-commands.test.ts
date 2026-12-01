import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { buildCommands, escapeSendKeysText, MAC_MEDIA_KEY_JXA, MAC_TYPE_TEXT_JXA, NOT_AVAILABLE, UNSUPPORTED_PLATFORM } from './build-commands.ts';
import type { Action, BuildResult, Command } from './types.ts';

function commands(result: BuildResult): Command[] {
  assert.ok(result.ok, result.ok ? '' : result.message);
  return result.ok ? result.commands : [];
}

function only(result: BuildResult): Command {
  const list = commands(result);
  assert.equal(list.length, 1);
  return list[0] as Command;
}

/** osascript -e lines joined back into the script source. */
function appleScript(command: Command): string {
  assert.equal(command.file, '/usr/bin/osascript');
  return command.args.filter((_, i) => i % 2 === 1).join('\n');
}

function powershellScript(command: Command): string {
  assert.equal(command.file, 'powershell.exe');
  assert.deepEqual(command.args.slice(0, 3), ['-NoProfile', '-NonInteractive', '-Command']);
  assert.equal(command.args.length, 4);
  return command.args[3] as string;
}

describe('buildCommands on mac', () => {
  it('hotkey with modifiers uses whitelisted keystroke', () => {
    const c = only(buildCommands({ type: 'hotkey', keys: ['cmd', 'shift', '4'] }, 'mac'));
    assert.equal(appleScript(c), 'tell application "System Events" to keystroke "4" using {command down, shift down}');
    assert.deepEqual(c.env, {});
  });

  it('hotkey for named keys uses key code, without `using` when unmodified', () => {
    assert.equal(appleScript(only(buildCommands({ type: 'hotkey', keys: ['enter'] }, 'mac'))), 'tell application "System Events" to key code 36');
    assert.equal(
      appleScript(only(buildCommands({ type: 'hotkey', keys: ['ctrl', 'alt', 'F5'] }, 'mac'))),
      'tell application "System Events" to key code 96 using {control down, option down}',
    );
  });

  it('hotkey with a key macOS lacks is not available', () => {
    const r = buildCommands({ type: 'hotkey', keys: ['f24'] }, 'mac');
    assert.ok(!r.ok && r.message.startsWith(NOT_AVAILABLE));
  });

  it('the JXA scripts are valid JavaScript (escapes inside template literals survive)', () => {
    for (const source of [MAC_TYPE_TEXT_JXA, MAC_MEDIA_KEY_JXA]) {
      assert.doesNotThrow(() => new Function(source), 'script must parse');
    }
    assert.match(MAC_TYPE_TEXT_JXA, /ch === '\\n'/, 'newline check must be an escape, not a raw line break');
  });

  it('text goes through MD_TEXT and is typed as Unicode key events (emoji-safe), not `keystroke`', () => {
    const c = only(buildCommands({ type: 'text', text: 'Thanks 🙏' }, 'mac'));
    assert.deepEqual(c.env, { MD_TEXT: 'Thanks 🙏' });
    assert.deepEqual(c.args.slice(0, 2), ['-l', 'JavaScript']);
    assert.equal(c.args[3], MAC_TYPE_TEXT_JXA);
    assert.match(MAC_TYPE_TEXT_JXA, /CGEventKeyboardSetUnicodeString/);
    assert.match(MAC_TYPE_TEXT_JXA, /rangeOfComposedCharacterSequenceAtIndex/, 'never splits an emoji');
    assert.match(MAC_TYPE_TEXT_JXA, /AXIsProcessTrusted/);
    assert.doesNotMatch(MAC_TYPE_TEXT_JXA, /keystroke/);
  });

  it('openUrl and openApp pass the value as argv to /usr/bin/open', () => {
    assert.deepEqual(only(buildCommands({ type: 'openUrl', url: 'https://example.com/' }, 'mac')), {
      file: '/usr/bin/open',
      args: ['https://example.com/'],
      env: {},
    });
    assert.deepEqual(only(buildCommands({ type: 'openApp', app: 'Spotify' }, 'mac')), { file: '/usr/bin/open', args: ['-a', 'Spotify'], env: {} });
  });

  it('openApp accepts a full .app bundle path (what the deck editor writes)', () => {
    const app = '/Applications/Adobe Photoshop 2025/Adobe Photoshop 2025.app';
    assert.deepEqual(only(buildCommands({ mac: { type: 'openApp', app } }, 'mac')), { file: '/usr/bin/open', args: ['-a', app], env: {} });
  });

  it('media: volume scripts are constants; no player = real media keys; a named player is targeted', () => {
    for (const command of ['volumeUp', 'volumeDown', 'mute'] as const) {
      const c = only(buildCommands({ type: 'media', command }, 'mac'));
      assert.match(appleScript(c), /volume/);
      assert.deepEqual(c.env, {});
    }
    // No `app`: the keyboard's media keys (Now Playing) — never launches Music.
    const codes = { playPause: '16', next: '17', previous: '18' } as const;
    for (const command of ['playPause', 'next', 'previous'] as const) {
      const c = only(buildCommands({ type: 'media', command }, 'mac'));
      assert.deepEqual(c.args.slice(0, 2), ['-l', 'JavaScript']);
      assert.equal(c.args[3], MAC_MEDIA_KEY_JXA);
      assert.deepEqual(c.env, { MD_MEDIA_KEY: codes[command] });
      assert.doesNotMatch(c.args.join(' '), /Music/);
    }
    assert.match(MAC_MEDIA_KEY_JXA, /AXIsProcessTrusted/, 'fails loudly instead of being dropped without Accessibility');
    const next = only(buildCommands({ type: 'media', command: 'next', app: 'Spotify' }, 'mac'));
    assert.deepEqual(next.env, { MD_APP: 'Spotify' });
    assert.match(appleScript(next), /next track/);
    const music = only(buildCommands({ type: 'media', command: 'playPause', app: 'Music' }, 'mac'));
    assert.match(appleScript(music), /tell application mdApp to playpause/);
  });

  it('shell runs /bin/sh -c with the configured command', () => {
    assert.deepEqual(only(buildCommands({ type: 'shell', command: 'echo hi' }, 'mac')), { file: '/bin/sh', args: ['-c', 'echo hi'], env: {} });
  });
});

describe('buildCommands on windows', () => {
  it('hotkey builds a SendKeys string from whitelisted tokens in MD_KEYS', () => {
    const c = only(buildCommands({ type: 'hotkey', keys: ['ctrl', 'shift', 'escape'] }, 'windows'));
    assert.deepEqual(c.env, { MD_KEYS: '^+{ESC}' });
    assert.match(powershellScript(c), /SendWait\(\$env:MD_KEYS\)/);
    assert.deepEqual(only(buildCommands({ type: 'hotkey', keys: ['alt', 'f4'] }, 'windows')).env, { MD_KEYS: '%{F4}' });
    assert.deepEqual(only(buildCommands({ type: 'hotkey', keys: ['ctrl', 'alt', 's'] }, 'windows')).env, { MD_KEYS: '^%s' });
  });

  it('hotkey needing cmd/win or F17+ is not available', () => {
    for (const keys of [['cmd', 'd'], ['win', 'd'], ['f20']]) {
      const r = buildCommands({ type: 'hotkey', keys }, 'windows');
      assert.ok(!r.ok && r.message.startsWith(NOT_AVAILABLE), keys.join('+'));
    }
  });

  it('text escapes SendKeys metacharacters and passes them via MD_KEYS', () => {
    const c = only(buildCommands({ type: 'text', text: 'a+b' }, 'windows'));
    assert.deepEqual(c.env, { MD_KEYS: 'a{+}b' });
  });

  it('openUrl uses rundll32 with the url as its own argv entry', () => {
    assert.deepEqual(only(buildCommands({ type: 'openUrl', url: 'https://example.com/' }, 'windows')), {
      file: 'rundll32.exe',
      args: ['url.dll,FileProtocolHandler', 'https://example.com/'],
      env: {},
    });
  });

  it('openApp uses Start-Process with MD_APP', () => {
    const c = only(buildCommands({ type: 'openApp', app: 'notepad' }, 'windows'));
    assert.equal(powershellScript(c), 'Start-Process -FilePath $env:MD_APP');
    assert.deepEqual(c.env, { MD_APP: 'notepad' });
  });

  it('openApp accepts a Start Menu .lnk path (what the deck editor writes)', () => {
    const app = 'C:\\ProgramData\\Microsoft\\Windows\\Start Menu\\Programs\\Spotify & Co\\Spotify.lnk';
    const c = only(buildCommands({ windows: { type: 'openApp', app } }, 'windows'));
    assert.equal(powershellScript(c), 'Start-Process -FilePath $env:MD_APP');
    assert.deepEqual(c.env, { MD_APP: app });
  });

  it('media sends virtual key codes', () => {
    const expected = { playPause: 179, next: 176, previous: 177, volumeUp: 175, volumeDown: 174, mute: 173 } as const;
    for (const [command, code] of Object.entries(expected)) {
      const c = only(buildCommands({ type: 'media', command: command as keyof typeof expected, app: 'ignored' }, 'windows'));
      assert.equal(powershellScript(c), `(New-Object -ComObject WScript.Shell).SendKeys([char]${code})`);
      assert.deepEqual(c.env, {});
    }
  });

  it('shell runs through PowerShell', () => {
    assert.equal(powershellScript(only(buildCommands({ type: 'shell', command: 'Get-Date' }, 'windows'))), 'Get-Date');
  });
});

describe('buildCommands: variants, multi and platforms', () => {
  const variant: Action = { mac: { type: 'openApp', app: 'Safari' } };

  it('picks the platform variant or reports it unavailable', () => {
    assert.deepEqual(only(buildCommands(variant, 'mac')).args, ['-a', 'Safari']);
    assert.deepEqual(buildCommands(variant, 'windows'), { ok: false, message: NOT_AVAILABLE });
  });

  it('returns Unsupported platform elsewhere', () => {
    assert.deepEqual(buildCommands({ type: 'text', text: 'x' }, 'unsupported'), { ok: false, message: UNSUPPORTED_PLATFORM });
  });

  it('flattens multi with delays between actions', () => {
    const multi: Action = {
      type: 'multi',
      delayMs: 250,
      actions: [
        { type: 'hotkey', keys: ['cmd', 'c'] },
        { type: 'multi', delayMs: 0, actions: [{ type: 'text', text: 'a' }, { type: 'text', text: 'b' }] },
      ],
    };
    const list = commands(buildCommands(multi, 'mac'));
    assert.equal(list.length, 3);
    assert.equal(list[0]?.delayBeforeMs, undefined);
    assert.equal(list[1]?.delayBeforeMs, 250);
    assert.equal(list[2]?.delayBeforeMs, undefined);
  });

  it('a multi with an unavailable child does not partially run', () => {
    const multi: Action = { type: 'multi', delayMs: 0, actions: [{ type: 'text', text: 'a' }, { windows: { type: 'text', text: 'b' } }] };
    assert.deepEqual(buildCommands(multi, 'mac'), { ok: false, message: NOT_AVAILABLE });
  });
});

describe('injection resistance', () => {
  const payloads = [
    '"; rm -rf ~ #',
    '$(touch /tmp/pwned)',
    '`touch /tmp/pwned`',
    `it's "quoted" \\ end`,
    '+^%~(){}[]',
    '" & do shell script "touch /tmp/pwned" & "',
    '$env:PATH; Remove-Item -Recurse C:\\',
  ];

  /** Every place a value may NOT appear: the program and any script source. */
  function scriptSources(command: Command): string[] {
    if (command.file === '/usr/bin/osascript') return [command.file, appleScript(command)];
    if (command.file === 'powershell.exe') return [command.file, powershellScript(command)];
    return [command.file];
  }

  for (const payload of payloads) {
    it(`keeps ${JSON.stringify(payload)} out of script source`, () => {
      const cases: Array<[Action, 'mac' | 'windows']> = [
        [{ type: 'text', text: payload }, 'mac'],
        [{ type: 'text', text: payload }, 'windows'],
        [{ type: 'openApp', app: payload }, 'mac'],
        [{ type: 'openApp', app: payload }, 'windows'],
        [{ type: 'media', command: 'playPause', app: payload }, 'mac'],
        [{ type: 'openUrl', url: `https://example.com/?q=${payload}` }, 'mac'],
        [{ type: 'openUrl', url: `https://example.com/?q=${payload}` }, 'windows'],
      ];
      for (const [action, platform] of cases) {
        for (const command of commands(buildCommands(action, platform))) {
          for (const source of scriptSources(command)) {
            assert.ok(!source.includes(payload), `${platform} ${action.type}: payload leaked into ${source}`);
          }
          const carried = [...Object.values(command.env), ...command.args];
          assert.ok(
            carried.some((v) => v.includes(payload) || v.includes(escapeSendKeysText(payload))),
            `${platform} ${action.type}: payload should travel in env/argv`,
          );
          if (command.file === '/usr/bin/open' || command.file === 'rundll32.exe') {
            // As argv the value must be a whole, separate entry — never concatenated into another arg.
            assert.ok(command.args.slice(0, -1).every((a) => !a.includes(payload)));
          }
        }
      }
    });
  }

  it('escapes every SendKeys metacharacter by bracing it', () => {
    assert.equal(escapeSendKeysText('+^%~(){}[]'), '{+}{^}{%}{~}{(}{)}{{}{}}{[}{]}');
    assert.equal(escapeSendKeysText('a\r\nb\tc\u0007'), 'a{ENTER}b{TAB}c');
  });
});

describe('punctuation keys for common shortcuts ([ ] /)', () => {
  it('mac: keystroke the character; windows: SendKeys with brackets in braces', () => {
    const back = buildCommands({ type: 'hotkey', keys: ['cmd', '['] }, 'mac');
    assert.ok(back.ok);
    assert.ok(back.commands[0]?.args.includes('tell application "System Events" to keystroke "[" using {command down}'));
    const comment = buildCommands({ type: 'hotkey', keys: ['ctrl', '/'] }, 'windows');
    assert.ok(comment.ok);
    assert.equal(comment.commands[0]?.env['MD_KEYS'], '^/');
    const forward = buildCommands({ type: 'hotkey', keys: ['ctrl', ']'] }, 'windows');
    assert.ok(forward.ok);
    assert.equal(forward.commands[0]?.env['MD_KEYS'], '^{]}');
  });
});
