import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { appNameFromExecutable, findResponsibleApp, parsePsLine } from './responsible-app.ts';
import type { ProcessInfo } from './responsible-app.ts';

describe('appNameFromExecutable', () => {
  it('extracts the bundle name of an app executable', () => {
    assert.equal(appNameFromExecutable('/Applications/Android Studio.app/Contents/MacOS/studio'), 'Android Studio');
    assert.equal(appNameFromExecutable('/System/Applications/Utilities/Terminal.app/Contents/MacOS/Terminal'), 'Terminal');
    assert.equal(appNameFromExecutable('/Applications/MobiDeck.app/Contents/MacOS/MobiDeck'), 'MobiDeck');
  });

  it('uses the outermost bundle for nested helper apps', () => {
    const helper = '/Applications/Visual Studio Code.app/Contents/Frameworks/Code Helper (Plugin).app/Contents/MacOS/Code Helper (Plugin)';
    assert.equal(appNameFromExecutable(helper), 'Visual Studio Code');
  });

  it('ignores non-app executables and files inside a bundle that are not in Contents/MacOS', () => {
    assert.equal(appNameFromExecutable('/bin/zsh'), undefined);
    assert.equal(appNameFromExecutable('/opt/homebrew/bin/node'), undefined);
    assert.equal(appNameFromExecutable('/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home/bin/java'), undefined);
    assert.equal(appNameFromExecutable('-zsh'), undefined);
  });
});

describe('parsePsLine', () => {
  it('parses "ppid comm" with spaces in the path', () => {
    assert.deepEqual(parsePsLine('  1234 /Applications/Android Studio.app/Contents/MacOS/studio\n'), {
      ppid: 1234,
      comm: '/Applications/Android Studio.app/Contents/MacOS/studio',
    });
    assert.deepEqual(parsePsLine('1 /sbin/launchd'), { ppid: 1, comm: '/sbin/launchd' });
  });

  it('rejects empty or malformed lines', () => {
    assert.equal(parsePsLine(''), undefined);
    assert.equal(parsePsLine('   '), undefined);
    assert.equal(parsePsLine('abc /bin/zsh'), undefined);
  });
});

describe('findResponsibleApp', () => {
  const table = (rows: Record<number, ProcessInfo>) => (pid: number) => rows[pid];

  it('walks node → zsh → IDE', () => {
    const lookup = table({
      500: { ppid: 400, comm: '/bin/zsh' },
      400: { ppid: 300, comm: '/Applications/Android Studio.app/Contents/MacOS/studio' },
      300: { ppid: 1, comm: '/sbin/launchd' },
    });
    assert.equal(findResponsibleApp('/opt/homebrew/bin/node', 500, lookup), 'Android Studio');
  });

  it('prefers our own bundle when running as the packaged app', () => {
    assert.equal(findResponsibleApp('/Applications/MobiDeck.app/Contents/MacOS/MobiDeck', 500, () => assert.fail('no walk needed')), 'MobiDeck');
  });

  it('returns undefined when no ancestor is an app (ssh, launchd) or a pid vanishes', () => {
    const lookup = table({
      500: { ppid: 400, comm: '/bin/zsh' },
      400: { ppid: 1, comm: '/usr/sbin/sshd' },
    });
    assert.equal(findResponsibleApp('/usr/local/bin/node', 500, lookup), undefined);
    assert.equal(findResponsibleApp('/usr/local/bin/node', 777, lookup), undefined);
  });

  it('stops on cycles and depth', () => {
    assert.equal(findResponsibleApp('/n', 5, () => ({ ppid: 5, comm: '/bin/sh' })), undefined);
    let calls = 0;
    const endless = (pid: number) => {
      calls++;
      return { ppid: pid + 1, comm: '/bin/sh' };
    };
    assert.equal(findResponsibleApp('/n', 2, endless, 10), undefined);
    assert.equal(calls, 10);
  });
});
