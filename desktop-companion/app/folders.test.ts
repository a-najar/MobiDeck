import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { folderKeyFor, folderPath, navigationKind } from './renderer/folders.ts';
import type { DeckView } from './model.ts';

function deck(): DeckView {
  return {
    revision: 'r',
    name: 'T',
    columns: 3,
    rows: 2,
    canAddApps: true,
    limits: { maxLabel: 24, maxPageName: 32, maxPages: 20 },
    strip: { enabled: true, escape: true, functionKeys: true, controls: [], allControls: [], customApps: [] },
    follow: { enabled: true },
    pages: [
      { id: 'main', name: 'Main', keys: [{ id: 'f', slot: 0, label: 'Tools', kind: 'other', folder: 'tools' }] },
      { id: 'tools', name: 'Tools', hidden: true, keys: [{ id: 'b', slot: 0, label: 'Back', kind: 'other', back: true }, { id: 'g', slot: 1, label: 'Git', kind: 'other', folder: 'git' }] },
      { id: 'git', name: 'Git', hidden: true, keys: [] },
      { id: 'loop', name: 'Loop', hidden: true, keys: [{ id: 'self', slot: 0, label: 'Loop', kind: 'other', folder: 'loop' }] },
    ],
  };
}

describe('window: folder helpers', () => {
  it('finds the key that opens a folder', () => {
    assert.equal(folderKeyFor(deck(), 'git')?.key.id, 'g');
    assert.equal(folderKeyFor(deck(), 'main'), undefined);
  });

  it('builds the breadcrumb through nested folders and survives cycles', () => {
    assert.deepEqual(folderPath(deck(), 'git'), ['Main', 'Tools', 'Git']);
    assert.deepEqual(folderPath(deck(), 'main'), ['Main']);
    assert.deepEqual(folderPath(deck(), 'loop'), ['Loop']);
  });

  it('describes navigation keys', () => {
    const [main, tools] = deck().pages;
    assert.match(navigationKind(main!.keys[0]!) ?? '', /folder/);
    assert.match(navigationKind(tools!.keys[0]!) ?? '', /Leaves/);
    assert.equal(navigationKind({ id: 'x', slot: 0, label: 'x', kind: 'app' }), undefined);
  });
});
