import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { clipboardSettingsView, parseClipboardSettingsInput, withClipboardSettings } from './clipboard-model.ts';
import { DEFAULT_SETTINGS } from '../src/settings.ts';

describe('clipboard settings IPC (v1.4 T4)', () => {
  it('accepts exactly { enabled, maxItems } in range', () => {
    assert.deepEqual(parseClipboardSettingsInput({ enabled: true, maxItems: 8 }), { enabled: true, maxItems: 8 });
    assert.deepEqual(parseClipboardSettingsInput({ enabled: false, maxItems: 20 }), { enabled: false, maxItems: 20 });
    for (const bad of [
      undefined,
      null,
      [],
      'on',
      { enabled: 'true', maxItems: 8 },
      { enabled: true },
      { enabled: true, maxItems: 0 },
      { enabled: true, maxItems: 21 },
      { enabled: true, maxItems: 2.5 },
      { enabled: true, maxItems: 8, remoteInput: { enabled: true } },
    ]) {
      assert.equal(parseClipboardSettingsInput(bad), undefined, JSON.stringify(bad));
    }
  });

  it('replaces only the clipboard part of the machine settings', () => {
    const settings = { ...structuredClone(DEFAULT_SETTINGS), remoteInput: { enabled: true, pointerSpeed: 2 }, activeProfile: 'code' };
    const next = withClipboardSettings(settings, { enabled: true, maxItems: 3 });
    assert.deepEqual(next, { clipboardHistory: { enabled: true, maxItems: 3 }, remoteInput: { enabled: true, pointerSpeed: 2 }, activeProfile: 'code' });
    assert.equal(settings.clipboardHistory.enabled, false);
  });

  it('the view is off and unavailable while the companion is not running', () => {
    assert.deepEqual(clipboardSettingsView(undefined), { available: false, enabled: false, maxItems: 8, minItems: 1, maxItemsLimit: 20 });
    assert.equal(clipboardSettingsView({ ...structuredClone(DEFAULT_SETTINGS), clipboardHistory: { enabled: true, maxItems: 5 } }).enabled, true);
  });
});
