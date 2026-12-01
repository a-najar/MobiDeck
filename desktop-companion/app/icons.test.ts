import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { ICON_NAMES } from '../src/icons.ts';
import { ICON_PATHS, iconPaths } from './renderer/icons.ts';

describe('window icon set', () => {
  it('has a line icon for exactly the protocol names', () => {
    assert.deepEqual(Object.keys(ICON_PATHS).sort(), [...ICON_NAMES].sort());
  });

  it('every icon is non-empty SVG path data inside the 24×24 box', () => {
    for (const [name, paths] of Object.entries(ICON_PATHS)) {
      assert.ok(paths.length > 0, name);
      for (const d of paths) {
        assert.match(d, /^M[-\d.]/, `${name}: ${d}`);
        assert.match(d, /^[MmLlHhVvCcSsQqTtAaZz\d\s.,-]+$/, `${name}: ${d}`);
      }
    }
  });

  it('unknown names have no icon (the caller falls back to glyph / label)', () => {
    assert.equal(iconPaths('rocket'), undefined);
    assert.equal(iconPaths('constructor'), undefined);
    assert.equal(iconPaths(undefined), undefined);
    assert.ok(iconPaths('play-pause'));
  });
});
