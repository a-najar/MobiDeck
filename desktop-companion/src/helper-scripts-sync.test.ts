// The Kotlin companion ships these script constants as resources
// (MobiDeck/desktop/server/src/main/resources/mobideck/scripts/). This test keeps the two in step:
// change a script here, then copy it there byte for byte, or this fails. This file is the reference.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { MAC_MEDIA_KEY_JXA, MAC_TYPE_TEXT_JXA, WINDOWS_SENDKEYS_SCRIPT, WINDOWS_START_APP_SCRIPT } from './actions/build-commands.ts';
import { WINDOWS_CLIPBOARD_SCRIPT } from './clipboard/os-reader.ts';
import { WINDOWS_APP_ICON_SCRIPT, WINDOWS_FILE_SCRIPT } from './images/platform-commands.ts';
import { MAC_ZOOM_MENU_JXA, WINDOWS_MEETING_SCRIPT } from './live/meeting.ts';
import { MAC_NOW_PLAYING_JXA } from './live/sources/now-playing.ts';
import { MAC_UNREAD_JXA, WINDOWS_OUTLOOK_UNREAD } from './live/sources/unread-mail.ts';
import { MAC_INPUT_HELPER_JXA } from './remote-input/mac-helper.ts';
import { WINDOWS_INPUT_HELPER_PS } from './remote-input/windows-helper.ts';
import { WINDOWS_FRONTMOST_SCRIPT } from './strip/frontmost.ts';
import { WINDOWS_LEVELS_SCRIPT, WINDOWS_SET_BRIGHTNESS, WINDOWS_SET_VOLUME } from './strip/levels.ts';

const SCRIPTS = fileURLToPath(new URL('../../desktop/server/src/main/resources/mobideck/scripts/', import.meta.url));

const expected: Record<string, string> = {
  'mac-type-text.js': MAC_TYPE_TEXT_JXA,
  'mac-media-key.js': MAC_MEDIA_KEY_JXA,
  'mac-input-helper.js': MAC_INPUT_HELPER_JXA,
  'windows-input-helper.ps1': WINDOWS_INPUT_HELPER_PS,
  'windows-meeting.ps1': WINDOWS_MEETING_SCRIPT,
  // Live keys (phase 3): read-only scripts; the app name travels in MD_APP, never in the source.
  'mac-now-playing.js': MAC_NOW_PLAYING_JXA,
  'mac-unread-mail.js': MAC_UNREAD_JXA,
  'mac-zoom-menu.js': MAC_ZOOM_MENU_JXA,
  // Windows (phase 7, WIN-EDGES): every PowerShell constant the Kotlin companion runs (-EncodedCommand).
  'windows-sendkeys.ps1': WINDOWS_SENDKEYS_SCRIPT,
  'windows-start-app.ps1': WINDOWS_START_APP_SCRIPT,
  'windows-levels.ps1': WINDOWS_LEVELS_SCRIPT,
  'windows-set-volume.ps1': WINDOWS_SET_VOLUME,
  'windows-set-brightness.ps1': WINDOWS_SET_BRIGHTNESS,
  'windows-frontmost.ps1': WINDOWS_FRONTMOST_SCRIPT,
  'windows-clipboard.ps1': WINDOWS_CLIPBOARD_SCRIPT,
  'windows-app-icon.ps1': WINDOWS_APP_ICON_SCRIPT,
  'windows-image-file.ps1': WINDOWS_FILE_SCRIPT,
  'windows-outlook-unread.ps1': WINDOWS_OUTLOOK_UNREAD,
};

describe('helper scripts shipped by the Kotlin companion', () => {
  for (const [file, script] of Object.entries(expected)) {
    it(`${file} matches the TypeScript constant byte for byte`, () => {
      assert.equal(readFileSync(SCRIPTS + file, 'utf8'), script);
    });
  }
});
