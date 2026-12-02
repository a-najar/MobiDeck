import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { join, resolve } from 'node:path';
import { checkOfferFiles, firstFreeName, isSingleFile, localComponent, numberedName, pathProblem, receivedFolderName, safeJoin, splitExtension } from './paths.ts';

describe('relay path rules', () => {
  it('accepts ordinary relative paths', () => {
    for (const path of ['a.txt', 'Photos/2024/IMG 0001.HEIC', 'ünïcødé/文件.pdf', '.bashrc', 'a..b', 'x'.repeat(255), `${'d/'.repeat(300)}f`.slice(0, 1023)]) {
      assert.equal(pathProblem(path), undefined, path);
    }
  });

  it('rejects every evil path in the table', () => {
    const evil: Array<[string, RegExp]> = [
      ['', /empty/],
      ['..', /"\."/],
      ['../etc/passwd', /"\."/],
      ['a/../../b', /"\."/],
      ['./a', /"\."/],
      ['a/./b', /"\."/],
      ['/etc/passwd', /absolute/],
      ['//server/share', /absolute/],
      ['C:', /colon/],
      ['C:/Windows/x', /colon/],
      ['C:\\Windows\\x', /backslash/],
      ['a\\..\\b', /backslash/],
      ['file.txt:stream', /colon/],
      ['a//b', /empty path component/],
      ['a/', /empty path component/],
      ['CON', /reserved/],
      ['con.txt', /reserved/],
      ['docs/NUL', /reserved/],
      ['aux.tar.gz', /reserved/],
      ['COM1', /reserved/],
      ['lpt9.log', /reserved/],
      ['bell\u0007', /control/],
      ['new\nline', /control/],
      ['tab\there', /control/],
      ['del\u007f', /control/],
      ['c1\u0085', /control/],
      ['lone\ud800surrogate', /Unicode/],
      ['x'.repeat(256), /component over 255/],
      ['é'.repeat(128), /component over 255/], // 256 bytes in UTF-8
      [`${'abcdefghi/'.repeat(103)}z`, /path over 1024/],
    ];
    for (const [path, why] of evil) assert.match(pathProblem(path) ?? 'ok', why, JSON.stringify(path));
  });

  it('checks an offer: counts, total, duplicates and file/folder clashes', () => {
    assert.deepEqual(checkOfferFiles([{ path: 'a', size: 1 }, { path: 'd/b', size: 2 }], 3), { ok: true });
    assert.equal(checkOfferFiles([{ path: 'a', size: 1 }], 2).ok, false);
    const many = Array.from({ length: 1001 }, (_, i) => ({ path: `f${i}`, size: 0 }));
    assert.deepEqual(checkOfferFiles(many, 0), { ok: false, reason: 'TOO_LARGE', message: 'more than 1000 files' });
    assert.equal((checkOfferFiles([{ path: 'big', size: 2 ** 31 + 1 }], 2 ** 31 + 1) as { reason: string }).reason, 'TOO_LARGE');
    assert.equal((checkOfferFiles([{ path: 'A.txt', size: 1 }, { path: 'a.TXT', size: 1 }], 2) as { reason: string }).reason, 'BAD_PATH');
    assert.equal((checkOfferFiles([{ path: 'café', size: 1 }, { path: 'cafe\u0301', size: 1 }], 2) as { reason: string }).reason, 'BAD_PATH');
    assert.equal((checkOfferFiles([{ path: 'a', size: 1 }, { path: 'a/b', size: 1 }], 2) as { reason: string }).reason, 'BAD_PATH');
    assert.equal((checkOfferFiles([{ path: '../x', size: 1 }], 1) as { reason: string }).reason, 'BAD_PATH');
    assert.equal(isSingleFile([{ path: 'a.txt', size: 1 }]), true);
    assert.equal(isSingleFile([{ path: 'dir/a.txt', size: 1 }]), false);
  });

  it('safeJoin keeps every result inside the root', () => {
    const root = resolve('/tmp/root');
    assert.equal(safeJoin(root, 'a/b.txt', 'mac'), join(root, 'a', 'b.txt'));
    for (const evil of ['../x', '/etc/passwd', 'a/../../x', 'C:\\x', '']) assert.equal(safeJoin(root, evil, 'mac'), undefined, evil);
  });
});

describe('received names', () => {
  it('splits extensions and numbers names before the extension', () => {
    assert.deepEqual(splitExtension('report.pdf'), ['report', '.pdf']);
    assert.deepEqual(splitExtension('.bashrc'), ['.bashrc', '']);
    assert.deepEqual(splitExtension('a.tar.gz'), ['a.tar', '.gz']);
    assert.equal(numberedName('report.pdf', 1), 'report.pdf');
    assert.equal(numberedName('report.pdf', 2), 'report (2).pdf');
    assert.equal(numberedName('Makefile', 3), 'Makefile (3)');
    assert.equal(numberedName('My.folder', 2, true), 'My.folder (2)');
  });

  it('firstFreeName never picks a taken name', async () => {
    const taken = new Set(['a.txt', 'a (2).txt', 'a (3).txt']);
    assert.equal(await firstFreeName('a.txt', async (c) => taken.has(c)), 'a (4).txt');
    assert.equal(await firstFreeName('b.txt', async (c) => taken.has(c)), 'b.txt');
  });

  it('folder name: "<computer> YYYY-MM-DD HH.MM", sanitised', () => {
    const at = new Date(2026, 11, 2, 9, 5);
    assert.equal(receivedFolderName('MacBook Pro', at), 'MacBook Pro 2026-12-02 09.05');
    assert.equal(receivedFolderName('../Ev/il:PC\u0007', at), 'Ev il PC 2026-12-02 09.05');
    assert.equal(receivedFolderName('', at), 'Computer 2026-12-02 09.05');
  });

  it('Windows-only characters become _ on Windows', () => {
    assert.equal(localComponent('what?.txt', 'mac'), 'what?.txt');
    assert.equal(localComponent('what?.txt', 'windows'), 'what_.txt');
    assert.equal(localComponent('a<b>"c|d*', 'windows'), 'a_b__c_d_');
    assert.equal(localComponent('trailing. ', 'windows'), 'trailing__');
  });
});
