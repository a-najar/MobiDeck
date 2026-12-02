import { describe, it, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { collectFiles } from './collect.ts';
import { nodeRelayFs } from './deps.ts';

const dirs: string[] = [];
afterEach(() => {
  for (const d of dirs.splice(0)) {
    try {
      chmodSync(join(d, 'Folder', 'secret.txt'), 0o600);
    } catch {
      // only some tests make it unreadable
    }
    rmSync(d, { recursive: true, force: true });
  }
});

function tree(): string {
  const root = mkdtempSync(join(tmpdir(), 'mobideck-collect-'));
  dirs.push(root);
  mkdirSync(join(root, 'Folder', 'sub', 'deeper'), { recursive: true });
  writeFileSync(join(root, 'Folder', 'a.txt'), 'aaa');
  writeFileSync(join(root, 'Folder', 'sub', 'b.bin'), Buffer.alloc(10));
  writeFileSync(join(root, 'Folder', 'sub', 'deeper', 'c'), '');
  writeFileSync(join(root, 'Folder', '.DS_Store'), 'junk');
  writeFileSync(join(root, 'single.pdf'), 'pdf');
  mkdirSync(join(root, 'Empty'));
  return root;
}

describe('collectFiles', () => {
  it('a folder becomes many files with relative paths; a file keeps its name; OS litter is skipped', async () => {
    const root = tree();
    const result = await collectFiles(nodeRelayFs, [join(root, 'Folder'), join(root, 'single.pdf')]);
    assert.ok(result.ok);
    if (!result.ok) return;
    assert.deepEqual(result.files.map((f) => [f.path, f.size]), [['Folder/a.txt', 3], ['Folder/sub/b.bin', 10], ['Folder/sub/deeper/c', 0], ['single.pdf', 3]]);
    assert.equal(result.total, 16);
    assert.equal(result.files[0]!.localPath, join(root, 'Folder', 'a.txt'));
  });

  it('skips symlinks (never followed) with a warning', async () => {
    const root = tree();
    symlinkSync('/etc', join(root, 'Folder', 'link-to-etc'));
    symlinkSync(join(root, 'single.pdf'), join(root, 'Folder', 'link.pdf'));
    const result = await collectFiles(nodeRelayFs, [join(root, 'Folder')]);
    assert.ok(result.ok);
    if (!result.ok) return;
    assert.ok(!result.files.some((f) => f.path.includes('link')));
    assert.equal(result.warnings.filter((w) => /link/.test(w)).length, 2);
    const direct = await collectFiles(nodeRelayFs, [join(root, 'Folder', 'link.pdf')]);
    assert.equal(direct.ok, false, 'a picked symlink is skipped too');
  });

  it('skips unreadable files with a warning', { skip: process.getuid?.() === 0 ? 'root can read everything' : false }, async () => {
    const root = tree();
    writeFileSync(join(root, 'Folder', 'secret.txt'), 'x');
    chmodSync(join(root, 'Folder', 'secret.txt'), 0o000);
    const result = await collectFiles(nodeRelayFs, [join(root, 'Folder')]);
    assert.ok(result.ok);
    if (!result.ok) return;
    assert.ok(!result.files.some((f) => f.path.endsWith('secret.txt')));
    assert.ok(result.warnings.some((w) => /secret\.txt.*cannot read/.test(w)));
  });

  it('nothing to send, names that break the path rules, and too many files', async () => {
    const root = tree();
    assert.deepEqual(await collectFiles(nodeRelayFs, [join(root, 'Empty')]), { ok: false, message: 'Nothing to send.', warnings: [] });
    writeFileSync(join(root, 'Folder', 'a:b'), 'x');
    const result = await collectFiles(nodeRelayFs, [join(root, 'Folder')]);
    assert.ok(result.ok && result.warnings.some((w) => /colon/.test(w)));
    const many = join(root, 'Many');
    mkdirSync(many);
    for (let i = 0; i < 1001; i++) writeFileSync(join(many, `f${i}`), '');
    const tooMany = await collectFiles(nodeRelayFs, [many]);
    assert.equal(tooMany.ok, false);
    if (!tooMany.ok) assert.match(tooMany.message, /more than 1000 files/);
  });
});
