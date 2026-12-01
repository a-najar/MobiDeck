import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { watchConfigFile } from './config.ts';
import type { ProfileConfig } from './config.ts';

const valid = (label: string) =>
  JSON.stringify({
    name: 'W',
    columns: 1,
    rows: 1,
    pages: [{ id: 'p', name: 'P', keys: [{ id: 'k', slot: 0, label, action: { type: 'text', text: 'x' } }] }],
  });

function waitFor(predicate: () => boolean, timeoutMs = 3000): Promise<void> {
  return new Promise((resolve, reject) => {
    const start = Date.now();
    const tick = (): void => {
      if (predicate()) return resolve();
      if (Date.now() - start > timeoutMs) return reject(new Error('condition not met in time'));
      setTimeout(tick, 20);
    };
    tick();
  });
}

describe('watchConfigFile', () => {
  it('reloads valid edits and ignores invalid ones (keeping the last good config)', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'mobideck-watch-'));
    const path = join(dir, 'profile.json');
    writeFileSync(path, valid('one'));
    const loaded: ProfileConfig[] = [];
    const errors: string[] = [];
    const watcher = watchConfigFile(path, (c) => loaded.push(c), { info() {}, error: (m) => errors.push(m) }, 20);
    try {
      // macOS FSEvents arms asynchronously; a write in the same tick as watch() can be missed.
      await new Promise((r) => setTimeout(r, 150));
      writeFileSync(path, '{ broken');
      await waitFor(() => errors.length === 1);
      writeFileSync(path, JSON.stringify({ ...JSON.parse(valid('x')), columns: 99 }));
      await waitFor(() => errors.length === 2);
      assert.equal(loaded.length, 0);
      writeFileSync(path, valid('two'));
      await waitFor(() => loaded.length === 1);
      assert.equal(loaded[0]?.pages[0]?.keys[0]?.label, 'two');
    } finally {
      watcher.close();
      rmSync(dir, { recursive: true, force: true });
    }
  });
});
