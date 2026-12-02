// The Kotlin companion ships these script constants as resources
// (MobiDeck/desktop/server/src/main/resources/mobideck/scripts/). This test keeps the two in step:
// change a script here, then copy it there byte for byte, or this fails. This file is the reference.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { MAC_MEDIA_KEY_JXA, MAC_TYPE_TEXT_JXA } from './actions/build-commands.ts';
import { WINDOWS_MEETING_SCRIPT } from './live/meeting.ts';
import { MAC_INPUT_HELPER_JXA } from './remote-input/mac-helper.ts';
import { WINDOWS_INPUT_HELPER_PS } from './remote-input/windows-helper.ts';

const SCRIPTS = fileURLToPath(new URL('../../desktop/server/src/main/resources/mobideck/scripts/', import.meta.url));

const expected: Record<string, string> = {
  'mac-type-text.js': MAC_TYPE_TEXT_JXA,
  'mac-media-key.js': MAC_MEDIA_KEY_JXA,
  'mac-input-helper.js': MAC_INPUT_HELPER_JXA,
  'windows-input-helper.ps1': WINDOWS_INPUT_HELPER_PS,
  'windows-meeting.ps1': WINDOWS_MEETING_SCRIPT,
};

describe('helper scripts shipped by the Kotlin companion', () => {
  for (const [file, script] of Object.entries(expected)) {
    it(`${file} matches the TypeScript constant byte for byte`, () => {
      assert.equal(readFileSync(SCRIPTS + file, 'utf8'), script);
    });
  }
});
