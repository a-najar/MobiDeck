// The real reader's commands are only BUILT and checked here (dry run) and fed canned output
// through a fake runner. Nothing reads this computer's clipboard.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  MAC_CLIPBOARD_JXA,
  MAC_CONCEALED_TYPES,
  WINDOWS_CLIPBOARD_SCRIPT,
  WINDOWS_CONCEALED_FORMATS,
  clipboardCommand,
  createOsClipboardReader,
  parseClipboardOutput,
} from './os-reader.ts';
import type { Command } from '../actions/types.ts';

describe('OS clipboard reader (dry run)', () => {
  it('macOS: a constant JXA script; the change count travels in the environment', () => {
    const command = clipboardCommand('mac', 41);
    assert.equal(command.file, '/usr/bin/osascript');
    assert.deepEqual(command.args, ['-l', 'JavaScript', '-e', MAC_CLIPBOARD_JXA]);
    assert.deepEqual(command.env, { MD_MAX: '2000', MD_SINCE: '41' });
    assert.equal(clipboardCommand('mac', undefined).env['MD_SINCE'], '');
    for (const type of MAC_CONCEALED_TYPES) assert.ok(MAC_CLIPBOARD_JXA.includes(JSON.stringify(type)));
    assert.ok(MAC_CLIPBOARD_JXA.includes('org.nspasteboard.ConcealedType'));
    assert.ok(MAC_CLIPBOARD_JXA.includes('changeCount'));
    // Read-only: never writes the pasteboard or posts events.
    assert.ok(!/setString|clearContents|CGEventPost|writeObjects/.test(MAC_CLIPBOARD_JXA));
  });

  it('Windows: a constant PowerShell script that skips excluded-from-history formats', () => {
    const command = clipboardCommand('windows', 5);
    assert.equal(command.file, 'powershell.exe');
    assert.deepEqual(command.args.slice(0, 4), ['-NoProfile', '-NonInteractive', '-STA', '-Command']);
    assert.equal(command.args[4], WINDOWS_CLIPBOARD_SCRIPT);
    assert.deepEqual(command.env, { MD_MAX: '2000' });
    for (const format of WINDOWS_CONCEALED_FORMATS) assert.ok(WINDOWS_CLIPBOARD_SCRIPT.includes(`'${format}'`));
    assert.ok(!/SetText|SetDataObject|Clear\(\)|SendKeys/.test(WINDOWS_CLIPBOARD_SCRIPT));
  });

  it('parses the helper output strictly', () => {
    assert.deepEqual(parseClipboardOutput('{"changeCount":3,"text":"hi"}\n'), { changeCount: 3, text: 'hi' });
    assert.deepEqual(parseClipboardOutput('{"changeCount":3}'), { changeCount: 3 });
    assert.deepEqual(parseClipboardOutput('{"changeCount":3,"concealed":true,"text":"leak"}'), { changeCount: 3, concealed: true });
    assert.deepEqual(parseClipboardOutput('{"tooLong":true}'), { tooLong: true });
    assert.deepEqual(parseClipboardOutput(`{"text":"${'x'.repeat(2001)}"}`), { tooLong: true });
    assert.deepEqual(parseClipboardOutput('{"text":"hé 👍"}'), { text: 'hé 👍' });
    assert.deepEqual(parseClipboardOutput('{}'), {});
    for (const bad of ['', 'not json', '[]', 'null', '{"changeCount":"3"}', '{"changeCount":1.5}']) assert.equal(parseClipboardOutput(bad), undefined, bad);
  });

  it('the reader runs the command through the injected runner only', async () => {
    const seen: Command[] = [];
    const reader = createOsClipboardReader('mac', async (command) => {
      seen.push(command);
      return '{"changeCount":7,"text":"copied"}';
    });
    assert.ok(reader);
    assert.equal(reader.pollIntervalMs, 1000);
    assert.deepEqual(await reader.poll!(6), { changeCount: 7, text: 'copied' });
    assert.equal(await reader.readText(), 'copied');
    assert.equal(seen.length, 2);
    assert.equal(seen[0]!.env['MD_SINCE'], '6');
    assert.equal(seen[1]!.env['MD_SINCE'], '');
  });

  it('readText never returns concealed text; bad output is an error', async () => {
    const reader = createOsClipboardReader('windows', async () => '{"concealed":true}')!;
    assert.equal(reader.pollIntervalMs, 2000);
    assert.equal(await reader.readText(), undefined);
    const broken = createOsClipboardReader('mac', async () => 'garbage')!;
    await assert.rejects(() => broken.poll!(undefined));
  });

  it('has no reader on unsupported platforms', () => {
    assert.equal(createOsClipboardReader('unsupported', async () => '{}'), undefined);
  });
});
