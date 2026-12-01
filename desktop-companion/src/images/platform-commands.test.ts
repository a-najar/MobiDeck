import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { MAC_APP_ICON_JXA, WINDOWS_APP_ICON_SCRIPT, WINDOWS_FILE_SCRIPT, imageCommands } from './platform-commands.ts';

// A hostile name/path: if any of this showed up in script source, it would be code.
const EVIL = `x"); do shell script "rm -rf ~" --'; Remove-Item -Recurse C:\\ #`;

function scriptsOf(plan: ReturnType<typeof imageCommands>): string {
  return (plan?.commands ?? []).map((c) => [c.file, ...c.args.filter((a) => a.length > 200)].join(' ')).join('\n');
}

describe('imageCommands', () => {
  it('mac app icon: constant JXA with the app in MD_APP, then sips -Z 256', () => {
    const plan = imageCommands({ kind: 'app', app: EVIL }, 'mac', '/tmp/w');
    assert.ok(plan);
    const [jxa, sips] = plan.commands;
    assert.deepEqual(jxa?.args, ['-l', 'JavaScript', '-e', MAC_APP_ICON_JXA]);
    assert.deepEqual(jxa?.env, { MD_APP: EVIL, MD_OUT: '/tmp/w/icon.png' });
    assert.equal(sips?.file, '/usr/bin/sips');
    assert.deepEqual(sips?.args, ['-Z', '256', '/tmp/w/icon.png', '--out', '/tmp/w/image.png']);
    assert.equal(plan.output, '/tmp/w/image.png');
    assert.ok(!scriptsOf(plan).includes('rm -rf'));
  });

  it('mac file: sips converts to PNG and scales to 256 with the path as its own argv entry', () => {
    const plan = imageCommands({ kind: 'file', path: `/Users/me/${EVIL}.png` }, 'mac', '/tmp/w');
    assert.deepEqual(plan?.commands[0]?.args, ['-s', 'format', 'png', '-Z', '256', `/Users/me/${EVIL}.png`, '--out', '/tmp/w/image.png']);
  });

  it('windows: constant PowerShell scripts, values only in env', () => {
    const app = imageCommands({ kind: 'app', app: EVIL }, 'windows', '/tmp/w');
    assert.equal(app?.commands[0]?.file, 'powershell.exe');
    assert.equal(app?.commands[0]?.args.at(-1), WINDOWS_APP_ICON_SCRIPT);
    assert.deepEqual(app?.commands[0]?.env, { MD_APP: EVIL, MD_OUT: '/tmp/w/image.png' });
    const file = imageCommands({ kind: 'file', path: EVIL }, 'windows', '/tmp/w');
    assert.equal(file?.commands[0]?.args.at(-1), WINDOWS_FILE_SCRIPT);
    assert.deepEqual(file?.commands[0]?.env, { MD_IN: EVIL, MD_OUT: '/tmp/w/image.png' });
    for (const script of [WINDOWS_APP_ICON_SCRIPT, WINDOWS_FILE_SCRIPT]) {
      assert.match(script, /\$env:MD_OUT/);
      assert.match(script, /ImageFormat\]::Png/);
    }
  });

  it('has no plan on unsupported platforms', () => {
    assert.equal(imageCommands({ kind: 'app', app: 'x' }, 'unsupported', '/tmp/w'), undefined);
  });
});
