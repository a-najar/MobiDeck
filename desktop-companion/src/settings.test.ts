import { describe, it, after } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DEFAULT_SETTINGS, loadSettings, saveSettings, validateSettings } from './settings.ts';

describe('machine settings (v1.4)', () => {
  const dir = mkdtempSync(join(tmpdir(), 'mobideck-settings-'));
  after(() => rmSync(dir, { recursive: true, force: true }));

  it('privacy-sensitive features are OFF by default', () => {
    assert.equal(DEFAULT_SETTINGS.clipboardHistory.enabled, false);
    assert.equal(DEFAULT_SETTINGS.remoteInput.enabled, false);
    assert.deepEqual(loadSettings(dir), { settings: { clipboardHistory: { enabled: false, maxItems: 8 }, remoteInput: { enabled: false, pointerSpeed: 1 } }, errors: [] });
  });

  it('validates every field', () => {
    assert.deepEqual(validateSettings({ clipboardHistory: { enabled: true, maxItems: 20 }, remoteInput: { enabled: true, pointerSpeed: 2.5 }, activeProfile: 'code' }), {
      ok: true,
      settings: { clipboardHistory: { enabled: true, maxItems: 20 }, remoteInput: { enabled: true, pointerSpeed: 2.5 }, activeProfile: 'code' },
    });
    for (const bad of [
      [],
      { clipboardHistory: { enabled: 'yes' } },
      { clipboardHistory: { maxItems: 0 } },
      { clipboardHistory: { maxItems: 21 } },
      { remoteInput: { pointerSpeed: 10 } },
      { remoteInput: 'on' },
      { activeProfile: 'has space' },
    ]) {
      assert.equal(validateSettings(bad).ok, false, JSON.stringify(bad));
    }
  });

  it('an invalid file falls back to the defaults (never silently enables anything) and reports errors', () => {
    const sub = mkdtempSync(join(dir, 'bad-'));
    writeFileSync(join(sub, 'settings.json'), JSON.stringify({ clipboardHistory: { enabled: true, maxItems: 99 } }));
    const loaded = loadSettings(sub);
    assert.equal(loaded.settings.clipboardHistory.enabled, false);
    assert.ok(loaded.errors.length > 0);
    writeFileSync(join(sub, 'settings.json'), '{');
    assert.equal(loadSettings(sub).settings.remoteInput.enabled, false);
  });

  it('saves privately and round-trips', () => {
    const settings = { clipboardHistory: { enabled: true, maxItems: 3 }, remoteInput: { enabled: false, pointerSpeed: 1 } };
    saveSettings(dir, settings);
    assert.deepEqual(loadSettings(dir), { settings, errors: [] });
    assert.equal(statSync(join(dir, 'settings.json')).mode & 0o777, 0o600);
  });
});
