import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { encodeInputCommand, macKeyCode, macModifierFlags, parseHelperReply, windowsModifierKeys, windowsVirtualKey } from './commands.ts';
import { KEY_NAMES } from '../actions/keys.ts';
import { MAC_INPUT_HELPER_JXA, macInputHelperSpawn } from './mac-helper.ts';
import { WINDOWS_INPUT_HELPER_PS, windowsInputHelperSpawn } from './windows-helper.ts';

const line = (r: ReturnType<typeof encodeInputCommand>): string => {
  assert.equal(r.ok, true);
  return (r as { line: string }).line;
};

describe('encodeInputCommand', () => {
  it('encodes moves and scrolls as rounded integers', () => {
    assert.equal(line(encodeInputCommand({ kind: 'move', dx: 3.4, dy: -7.6 }, 'mac')), 'm 3 -8');
    assert.equal(line(encodeInputCommand({ kind: 'scroll', dx: 0, dy: 40 }, 'windows')), 's 0 40');
    assert.equal(line(encodeInputCommand({ kind: 'move', dx: -0.2, dy: Number.NaN }, 'mac')), 'm 0 0');
  });

  it('encodes buttons with whitelisted letters', () => {
    assert.equal(line(encodeInputCommand({ kind: 'button', button: 'left', down: true }, 'mac')), 'b l d');
    assert.equal(line(encodeInputCommand({ kind: 'button', button: 'right', down: false }, 'mac')), 'b r u');
    assert.equal(line(encodeInputCommand({ kind: 'button', button: 'middle', down: true }, 'windows')), 'b m d');
  });

  it('sends text only as base64, so nothing from the phone reaches script syntax', () => {
    const text = 'héllo "world"\n\t$(rm -rf) 👍🏽';
    const encoded = line(encodeInputCommand({ kind: 'text', text }, 'mac'));
    assert.match(encoded, /^t [A-Za-z0-9+/=]+$/);
    assert.equal(Buffer.from(encoded.slice(2), 'base64').toString('utf8'), text);
  });

  it('encodes mac keys as virtual key codes plus CGEvent flags', () => {
    assert.equal(line(encodeInputCommand({ kind: 'key', key: 'c', modifiers: ['cmd'] }, 'mac')), 'k 8 1048576');
    assert.equal(line(encodeInputCommand({ kind: 'key', key: 'enter', modifiers: [] }, 'mac')), 'k 36 0');
    assert.equal(line(encodeInputCommand({ kind: 'key', key: 'left', modifiers: ['shift', 'alt'] }, 'mac')), `k 123 ${0x20000 | 0x80000}`);
  });

  it('encodes windows keys as VK codes with modifier VKs', () => {
    assert.equal(line(encodeInputCommand({ kind: 'key', key: 'c', modifiers: ['ctrl'] }, 'windows')), 'k 67 17');
    assert.equal(line(encodeInputCommand({ kind: 'key', key: 'f24', modifiers: [] }, 'windows')), 'k 135 -');
    assert.equal(line(encodeInputCommand({ kind: 'key', key: 'tab', modifiers: ['alt', 'shift'] }, 'windows')), 'k 9 18,16');
  });

  it('refuses keys that do not exist on the platform', () => {
    const r = encodeInputCommand({ kind: 'key', key: 'f21', modifiers: [] }, 'mac');
    assert.equal(r.ok, false);
    assert.match((r as { message: string }).message, /does not exist on macOS/);
  });

  it('maps every hotkey key name on both platforms (except F21–F24 on macOS)', () => {
    for (const name of KEY_NAMES) {
      assert.notEqual(windowsVirtualKey(name), undefined, `windows ${name}`);
      if (/^f2[1-4]$/.test(name)) assert.equal(macKeyCode(name), undefined);
      else assert.notEqual(macKeyCode(name), undefined, `mac ${name}`);
    }
  });

  it('maps cmd and win to the same modifier', () => {
    assert.equal(macModifierFlags(['cmd', 'win']), 0x100000);
    assert.deepEqual(windowsModifierKeys(['cmd', 'win', 'ctrl']), [0x5b, 0x11]);
  });
});

describe('parseHelperReply', () => {
  it('parses ok, ax and err lines', () => {
    assert.deepEqual(parseHelperReply('ok'), { kind: 'ok', detail: '' });
    assert.deepEqual(parseHelperReply('ok dry move'), { kind: 'ok', detail: 'dry move' });
    assert.deepEqual(parseHelperReply('ax'), { kind: 'ax' });
    assert.deepEqual(parseHelperReply('err bad button'), { kind: 'err', message: 'bad button' });
    assert.equal(parseHelperReply('garbage').kind, 'err');
  });
});

describe('helper scripts', () => {
  it('mac helper is a constant JXA script with a dry-run switch that skips CGEventPost', () => {
    const spec = macInputHelperSpawn();
    assert.deepEqual(spec.args.slice(0, 3), ['-l', 'JavaScript', '-e']);
    assert.equal(spec.args[3], MAC_INPUT_HELPER_JXA);
    assert.deepEqual(spec.env, {});
    assert.deepEqual(macInputHelperSpawn({ dryRun: true }).env, { MD_INPUT_DRY_RUN: '1' });
    // The single place events are posted is guarded by DRY.
    assert.equal(MAC_INPUT_HELPER_JXA.match(/CGEventPost\(/g)?.length, 1);
    assert.match(MAC_INPUT_HELPER_JXA, /if \(DRY\) \{ posted\.push\(what\); return; \}\n  \$\.CGEventPost/);
    assert.match(MAC_INPUT_HELPER_JXA, /AXIsProcessTrusted/);
  });

  it('windows helper is a constant PowerShell script whose SendInput is skipped in dry run', () => {
    const spec = windowsInputHelperSpawn({ dryRun: true });
    assert.equal(spec.file, 'powershell.exe');
    assert.equal(spec.args.at(-1), WINDOWS_INPUT_HELPER_PS);
    assert.deepEqual(spec.env, { MD_INPUT_DRY_RUN: '1' });
    assert.match(WINDOWS_INPUT_HELPER_PS, /if \(Dry\) return true;\s*return SendInput/);
    assert.equal(WINDOWS_INPUT_HELPER_PS.match(/SendInput\(1/g)?.length, 1);
  });
});
