import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { TABS, TAB_NAMES, adjacentTab, isTabName, landingTab, tabForShortcut, tabTitle, visibleTabs } from './renderer/app-tabs-model.ts';
import { ICON_PATHS } from './renderer/icons.ts';

const keys = (key: string, mods: Partial<{ metaKey: boolean; ctrlKey: boolean; altKey: boolean; shiftKey: boolean }> = {}) => ({
  key,
  metaKey: false,
  ctrlKey: false,
  altKey: false,
  shiftKey: false,
  ...mods,
});

describe('window tabs', () => {
  it('has six tabs in a fixed order, each with a known icon', () => {
    assert.deepEqual(
      TABS.map((t) => t.name),
      [...TAB_NAMES],
    );
    assert.deepEqual(
      TABS.map((t) => t.label),
      ['Deck', 'Touch strip', 'Phones', 'Transfer', 'Webcam', 'Settings'],
    );
    for (const tab of TABS) assert.ok(tab.icon in ICON_PATHS, tab.icon);
  });

  it('recognises tab names', () => {
    assert.equal(isTabName('phones'), true);
    assert.equal(isTabName('sidebar'), false);
    assert.equal(isTabName(undefined), false);
  });

  it('lands on Phones without paired phones, on Deck with them, and waits while starting', () => {
    assert.equal(landingTab('running', 0), 'phones');
    assert.equal(landingTab('running', 2), 'deck');
    assert.equal(landingTab('port-in-use', 0), 'phones');
    assert.equal(landingTab('starting', 0), undefined);
    assert.equal(landingTab('starting', 3), undefined);
  });

  it('hides the Webcam tab off macOS', () => {
    assert.deepEqual(visibleTabs(true), [...TAB_NAMES]);
    assert.deepEqual(visibleTabs(false), ['deck', 'strip', 'phones', 'transfer', 'settings']);
  });

  it('moves with the arrow keys, wrapping, and jumps with Home / End', () => {
    const all = visibleTabs(true);
    assert.equal(adjacentTab('deck', all, 'ArrowRight'), 'strip');
    assert.equal(adjacentTab('deck', all, 'ArrowLeft'), 'settings');
    assert.equal(adjacentTab('settings', all, 'ArrowRight'), 'deck');
    assert.equal(adjacentTab('phones', all, 'Home'), 'deck');
    assert.equal(adjacentTab('phones', all, 'End'), 'settings');
  });

  it('skips the hidden Webcam tab', () => {
    const noWebcam = visibleTabs(false);
    assert.equal(adjacentTab('transfer', noWebcam, 'ArrowRight'), 'settings');
    assert.equal(adjacentTab('settings', noWebcam, 'ArrowLeft'), 'transfer');
  });

  it('falls back to the first tab when the current one is not visible', () => {
    assert.equal(adjacentTab('webcam', visibleTabs(false), 'ArrowRight'), 'deck');
    assert.equal(adjacentTab('deck', [] as string[], 'ArrowRight'), 'deck');
  });

  it('maps ⌘1…⌘6 on macOS and Ctrl+1…Ctrl+6 elsewhere', () => {
    const mac = visibleTabs(true);
    assert.equal(tabForShortcut(keys('1', { metaKey: true }), true, 'phones', mac), 'deck');
    assert.equal(tabForShortcut(keys('6', { metaKey: true }), true, 'deck', mac), 'settings');
    assert.equal(tabForShortcut(keys('1', { ctrlKey: true }), true, 'deck', mac), undefined);
    const win = visibleTabs(false);
    assert.equal(tabForShortcut(keys('3', { ctrlKey: true }), false, 'deck', win), 'phones');
    assert.equal(tabForShortcut(keys('3', { metaKey: true }), false, 'deck', win), undefined);
  });

  it('never renumbers: the Webcam shortcut does nothing where the tab is hidden', () => {
    assert.equal(tabForShortcut(keys('5', { ctrlKey: true }), false, 'deck', visibleTabs(false)), undefined);
    assert.equal(tabForShortcut(keys('6', { ctrlKey: true }), false, 'deck', visibleTabs(false)), 'settings');
  });

  it('ignores other keys and modifier mixes', () => {
    const mac = visibleTabs(true);
    assert.equal(tabForShortcut(keys('1'), true, 'deck', mac), undefined);
    assert.equal(tabForShortcut(keys('7', { metaKey: true }), true, 'deck', mac), undefined);
    assert.equal(tabForShortcut(keys('1', { metaKey: true, shiftKey: true }), true, 'deck', mac), undefined);
    assert.equal(tabForShortcut(keys('1', { metaKey: true, altKey: true }), true, 'deck', mac), undefined);
    assert.equal(tabForShortcut(keys('Tab'), true, 'deck', mac), undefined);
  });

  it('cycles with Ctrl+Tab and Ctrl+Shift+Tab on every platform', () => {
    assert.equal(tabForShortcut(keys('Tab', { ctrlKey: true }), true, 'deck', visibleTabs(true)), 'strip');
    assert.equal(tabForShortcut(keys('Tab', { ctrlKey: true, shiftKey: true }), true, 'deck', visibleTabs(true)), 'settings');
    assert.equal(tabForShortcut(keys('Tab', { ctrlKey: true }), false, 'transfer', visibleTabs(false)), 'settings');
  });

  it('puts the shortcut in the tooltip', () => {
    assert.equal(tabTitle('deck', true), 'Deck (⌘1)');
    assert.equal(tabTitle('settings', false), 'Settings (Ctrl+6)');
    assert.equal(tabTitle('strip', true), 'Touch strip (⌘2)');
  });
});
