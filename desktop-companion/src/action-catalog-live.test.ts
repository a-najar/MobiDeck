// v1.4 (track T1): the live, toggle and meeting entries of the action picker.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { actionCatalogView, buildCatalogKey } from './action-catalog.ts';
import type { BuildContext } from './action-catalog.ts';
import type { PlatformKey } from './profile-editor.ts';

function ctx(platform: PlatformKey): BuildContext {
  return { platform, findPickedPath: () => undefined };
}

describe('v1.4 live, toggle and meeting catalogue entries', () => {
  it('keep awake is now a toggle key whose state the desktop reads', () => {
    const built = buildCatalogKey('keep-awake', {}, ctx('mac'));
    assert.ok(built.ok);
    if (!built.ok) return;
    assert.deepEqual(built.key, { idBase: 'toggle-keep-awake', label: 'Keep awake', icon: 'coffee', toggle: { builtin: 'keepAwake', onLabel: 'Awake' } });
  });

  it('live entries build live keys (now playing also plays/pauses; Windows mail asks Outlook)', () => {
    const cpu = buildCatalogKey('live-cpu', {}, ctx('windows'));
    assert.ok(cpu.ok && cpu.key.live?.source === 'cpu' && cpu.key.action === undefined && cpu.key.idBase === 'live-cpu');
    const playing = buildCatalogKey('live-now-playing', { label: 'Song' }, ctx('mac'));
    assert.ok(playing.ok);
    if (playing.ok) {
      assert.deepEqual(playing.key, { idBase: 'live-song', label: 'Song', icon: 'music', live: { source: 'nowPlaying' }, action: { type: 'media', command: 'playPause' } });
    }
    const mail = buildCatalogKey('live-unread-mail', {}, ctx('windows'));
    assert.ok(mail.ok && mail.key.live?.app === 'Outlook');
    const macMail = buildCatalogKey('live-unread-mail', {}, ctx('mac'));
    assert.ok(macMail.ok && macMail.key.live?.app === undefined);
    for (const id of ['live-memory', 'live-battery', 'live-clock']) assert.ok(buildCatalogKey(id, {}, ctx('mac')).ok, id);
  });

  it('toggle entries carry the on look', () => {
    const mute = buildCatalogKey('toggle-mute', {}, ctx('mac'));
    assert.ok(mute.ok);
    if (mute.ok) assert.deepEqual(mute.key.toggle, { builtin: 'mute', onLabel: 'Muted', onIcon: 'mute' });
    const mic = buildCatalogKey('toggle-mic', {}, ctx('windows'));
    assert.ok(!mic.ok, 'mic mute is macOS only');
  });

  it('meeting entries cover Zoom, Teams and Meet with their documented shortcuts as hints', () => {
    const view = actionCatalogView('mac', 24).categories.find((c) => c.id === 'meeting');
    assert.ok(view);
    const ids = view.entries.map((e) => e.id);
    for (const id of [
      'meeting-mute', 'meeting-camera', 'meeting-hand', 'meeting-leave',
      'meeting-zoom-mute', 'meeting-zoom-camera', 'meeting-zoom-hand', 'meeting-zoom-leave',
      'meeting-teams-mute', 'meeting-teams-camera', 'meeting-teams-hand', 'meeting-teams-leave',
      'meeting-meet-mute', 'meeting-meet-camera', 'meeting-meet-hand',
    ]) {
      assert.ok(ids.includes(id), id);
    }
    assert.equal(ids.includes('meeting-meet-leave'), false, 'Meet has no leave shortcut');
    assert.equal(view.entries.find((e) => e.id === 'meeting-zoom-mute')?.hint, '⇧⌘A');
    const windows = actionCatalogView('windows', 24).categories.find((c) => c.id === 'meeting');
    assert.equal(windows?.entries.find((e) => e.id === 'meeting-teams-camera')?.hint, 'Ctrl+Shift+O');
    const zoom = buildCatalogKey('meeting-zoom-hand', {}, ctx('mac'));
    assert.ok(zoom.ok);
    if (zoom.ok) assert.deepEqual(zoom.key, { idBase: 'meeting-zoom-hand', label: 'Zoom Hand', icon: 'hand', action: { type: 'meeting', command: 'raiseHand', app: 'zoom' } });
    const mute = buildCatalogKey('meeting-mute', {}, ctx('windows'));
    assert.ok(mute.ok && mute.key.toggle && 'builtin' in mute.key.toggle && mute.key.toggle.builtin === 'meetingMute');
  });
});
