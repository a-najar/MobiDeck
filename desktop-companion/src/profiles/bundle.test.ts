import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { encodeRgbaPng, sha256Hex } from '../images/png.ts';
import { parseDeckBundle, validateDeckBundle } from './bundle.ts';

const png = encodeRgbaPng(2, 2, Buffer.alloc(16, 200));
const hash = sha256Hex(png);

function bundle(profileExtra: Record<string, unknown> = {}, images: Record<string, string> = { [hash]: png.toString('base64') }) {
  return {
    format: 'mobideck-deck',
    version: 1,
    exportedAt: '2026-12-01T10:00:00Z',
    profile: {
      name: 'Shared',
      columns: 2,
      rows: 1,
      pages: [
        {
          id: 'main',
          name: 'Main',
          keys: [
            { id: 'pic', slot: 0, label: 'Pic', image: `bundle:${hash}`, action: { type: 'shell', command: 'echo hi' } },
            { id: 'app', slot: 1, label: 'App', action: { type: 'multi', actions: [{ type: 'openApp', app: 'Notes' }] } },
          ],
        },
      ],
      ...profileExtra,
    },
    images,
  };
}

describe('deck file (v1.4)', () => {
  it('accepts a valid deck, verifies images and lists risky actions', () => {
    const r = validateDeckBundle(bundle());
    assert.ok(r.ok, r.ok ? '' : JSON.stringify(r.errors));
    assert.deepEqual([...r.bundle.images.keys()], [hash]);
    assert.deepEqual(r.bundle.risky, [
      { path: 'pages[0].keys[0].action', kind: 'shell', detail: 'echo hi' },
      { path: 'pages[0].keys[1].action.actions[0]', kind: 'openApp', detail: 'Notes' },
    ]);
    assert.equal(parseDeckBundle(JSON.stringify(bundle())).ok, true);
  });

  it('rejects wrong format/version, tampered or missing images, and invalid profiles', () => {
    const cases: unknown[] = [
      { ...bundle(), format: 'other' },
      { ...bundle(), version: 2 },
      bundle({}, { [hash]: Buffer.from('not the png').toString('base64') }),
      bundle({}, {}),
      bundle({}, { NOTAHASH: png.toString('base64') }),
      bundle({ columns: 99 }),
      { ...bundle(), profile: 'x' },
      [],
    ];
    for (const c of cases) assert.equal(validateDeckBundle(c).ok, false, JSON.stringify(c).slice(0, 120));
    assert.equal(parseDeckBundle('{').ok, false);
    assert.equal(parseDeckBundle(' '.repeat(8 * 1024 * 1024 + 1)).ok, false);
  });
});
