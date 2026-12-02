// The CLI clipboard adapters with a FAKE runner: the exact commands are checked, nothing runs.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { MAC_COPY, MAC_INFO, MAC_PASTE, WINDOWS_COPY, WINDOWS_PASTE, createCliRelayClipboard } from './os-clipboard.ts';
import type { ClipCommand } from './os-clipboard.ts';

function runner(outputs: Record<string, string>) {
  const calls: Array<{ command: ClipCommand; input?: string }> = [];
  const run = async (command: ClipCommand, input?: string): Promise<string> => {
    calls.push(input === undefined ? { command } : { command, input });
    return outputs[command.file + command.args.join(' ')] ?? '';
  };
  return { run, calls };
}

describe('CLI relay clipboard', () => {
  it('macOS: pbpaste / pbcopy with a UTF-8 locale; no text + an image → unsupported', async () => {
    const fake = runner({ '/usr/bin/pbpaste': 'héllo' });
    const clip = createCliRelayClipboard('mac', fake.run)!;
    assert.deepEqual(await clip.read(), { kind: 'text', text: 'héllo' });
    await clip.writeText('wörld');
    assert.deepEqual(fake.calls.map((c) => [c.command.file, c.input]), [['/usr/bin/pbpaste', undefined], ['/usr/bin/pbcopy', 'wörld']]);
    assert.equal(MAC_PASTE.env['LANG'], 'en_US.UTF-8');
    assert.equal(MAC_COPY.env['LC_ALL'], 'en_US.UTF-8');
    assert.equal(clip.writeImage, undefined, 'the CLI cannot write images');

    const image = createCliRelayClipboard('mac', runner({ [MAC_INFO.file + MAC_INFO.args.join(' ')]: '«class PNGf», 1234' }).run)!;
    assert.deepEqual(await image.read(), { kind: 'unsupported' });
    const empty = createCliRelayClipboard('mac', runner({}).run)!;
    assert.deepEqual(await empty.read(), { kind: 'empty' });
  });

  it('Windows: Get-Clipboard / Set-Clipboard through PowerShell, text via stdin', async () => {
    const fake = runner({ [WINDOWS_PASTE.file + WINDOWS_PASTE.args.join(' ')]: 'Tline1\r\nline2' });
    const clip = createCliRelayClipboard('windows', fake.run)!;
    assert.deepEqual(await clip.read(), { kind: 'text', text: 'line1\r\nline2' });
    await clip.writeText('x');
    assert.equal(fake.calls[1]!.command, WINDOWS_COPY);
    assert.equal(fake.calls[1]!.input, 'x');
    assert.match(WINDOWS_COPY.args.at(-1)!, /Set-Clipboard/);
    assert.match(WINDOWS_PASTE.args.at(-1)!, /Get-Clipboard -Raw/);
    assert.deepEqual(await createCliRelayClipboard('windows', runner({ [WINDOWS_PASTE.file + WINDOWS_PASTE.args.join(' ')]: 'I' }).run)!.read(), { kind: 'unsupported' });
    assert.deepEqual(await createCliRelayClipboard('windows', runner({}).run)!.read(), { kind: 'empty' });
    assert.equal(createCliRelayClipboard('unsupported'), undefined);
  });
});
