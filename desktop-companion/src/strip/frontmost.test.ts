import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { MAC_FRONTMOST_JXA, WINDOWS_FRONTMOST_SCRIPT, createFrontmostSource, frontmostCommand, isSelf, parseFrontmostLine } from './frontmost.ts';
import type { FrontmostApp } from './frontmost.ts';
import { createLineWatcher } from './line-process.ts';
import { fakeSpawner } from '../testing/strip-fakes.ts';

const silent = { warn() {} };
const safari = JSON.stringify({ name: 'Safari', bundleId: 'com.apple.Safari', path: '/Applications/Safari.app', pid: 11 });
const notes = JSON.stringify({ name: 'Notes', bundleId: 'com.apple.Notes', path: '/System/Applications/Notes.app', pid: 12 });

describe('frontmost app', () => {
  it('commands are constant scripts (macOS JXA loop, Windows PowerShell loop)', () => {
    assert.deepEqual(frontmostCommand('mac'), { file: '/usr/bin/osascript', args: ['-l', 'JavaScript', '-e', MAC_FRONTMOST_JXA], env: {} });
    assert.equal(frontmostCommand('windows')?.args.at(-1), WINDOWS_FRONTMOST_SCRIPT);
    assert.equal(frontmostCommand('unsupported'), undefined);
    assert.match(MAC_FRONTMOST_JXA, /frontmostApplication/);
    assert.match(MAC_FRONTMOST_JXA, /runUntilDate/); // spins the run loop so app switches are seen
    // Helpers end with MobiDeck, even after a crash.
    assert.match(MAC_FRONTMOST_JXA, /while \(!mdParentGone\(\)\)/);
    assert.match(WINDOWS_FRONTMOST_SCRIPT, /MD_PARENT_PID/);
    assert.equal(frontmostCommand('windows')?.env['MD_PARENT_PID'], String(process.pid));
    assert.match(WINDOWS_FRONTMOST_SCRIPT, /GetForegroundWindow/);
  });

  it('parses helper lines and rejects garbage', () => {
    assert.deepEqual(parseFrontmostLine(safari), { name: 'Safari', bundleId: 'com.apple.Safari', path: '/Applications/Safari.app', pid: 11 });
    assert.deepEqual(parseFrontmostLine('{"name":"Google Chrome","exe":"chrome","path":"C:\\\\x\\\\chrome.exe","pid":5}'), { name: 'Google Chrome', exe: 'chrome', path: 'C:\\x\\chrome.exe', pid: 5 });
    assert.deepEqual(parseFrontmostLine('{"exe":"foo"}'), { name: 'foo', exe: 'foo' });
    assert.equal(parseFrontmostLine('not json'), undefined);
    assert.equal(parseFrontmostLine('{"name":""}'), undefined);
    assert.equal(parseFrontmostLine('null'), undefined);
  });

  it('recognises MobiDeck itself by pid or bundle id', () => {
    assert.ok(isSelf({ name: 'Electron', pid: 42 }, 42));
    assert.ok(isSelf({ name: 'MobiDeck', bundleId: 'dev.youdroid.mobideck.companion' }, 1));
    assert.ok(!isSelf({ name: 'Safari', pid: 7 }, 42));
  });

  it('emits only on change, ignores MobiDeck (keeping the previous app), and stops cleanly', () => {
    const { spawner, procs } = fakeSpawner();
    const source = createFrontmostSource({ platform: 'mac', logger: silent, spawner, ignore: (app) => app.name === 'MobiDeck' });
    assert.ok(source);
    const seen: FrontmostApp[] = [];
    source.start((app) => seen.push(app));
    assert.equal(procs.length, 1);
    const proc = procs[0]!;
    proc.line(safari);
    proc.line(safari);
    proc.line('{"name":"MobiDeck","pid":1}');
    proc.line(safari); // back from MobiDeck to the same app: not a change
    proc.line('garbage');
    proc.line(notes);
    assert.deepEqual(seen.map((a) => a.name), ['Safari', 'Notes']);
    source.stop();
    assert.equal(proc.killed, true);
    proc.line(safari);
    assert.equal(seen.length, 2, 'no events after stop');
  });

  it('restarts a helper that dies while active, with backoff, and not after stop', async () => {
    const { spawner, procs } = fakeSpawner();
    const warnings: string[] = [];
    const watcher = createLineWatcher({ command: { file: 'x', args: [], env: {} }, spawner, onLine() {}, logger: { warn: (m) => warnings.push(m) }, name: 'Test', restartMs: 5 });
    watcher.start();
    procs[0]!.exit('exited with 1');
    assert.equal(procs.length, 1);
    await new Promise((r) => setTimeout(r, 30));
    assert.equal(procs.length, 2);
    assert.match(warnings[0] ?? '', /Test stopped \(exited with 1\)/);
    watcher.stop();
    procs[1]!.exit();
    await new Promise((r) => setTimeout(r, 30));
    assert.equal(procs.length, 2);
  });
});
