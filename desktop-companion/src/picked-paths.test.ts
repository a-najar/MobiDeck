import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { createPickedPaths } from './picked-paths.ts';

describe('picked paths allow-list', () => {
  it('finds exactly the remembered path until it expires', () => {
    let t = 0;
    const paths = createPickedPaths(() => t, 1000);
    paths.remember({ path: '/Users/me/a.pdf', isDirectory: false });
    assert.deepEqual(paths.find('/Users/me/a.pdf'), { path: '/Users/me/a.pdf', isDirectory: false });
    assert.equal(paths.find('/Users/me/A.pdf'), undefined);
    assert.equal(paths.find('/Users/me/a.pdf/'), undefined);
    t = 1001;
    assert.equal(paths.find('/Users/me/a.pdf'), undefined);
  });

  it('keeps only the most recent few', () => {
    const paths = createPickedPaths(() => 0, 1000, 2);
    for (const p of ['/a', '/b', '/c']) paths.remember({ path: p, isDirectory: true });
    assert.equal(paths.find('/a'), undefined);
    assert.ok(paths.find('/b'));
    assert.ok(paths.find('/c'));
  });
});
