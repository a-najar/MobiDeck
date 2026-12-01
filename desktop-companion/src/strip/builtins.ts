// Built-in strip entries: Esc, F1–F12, the control-strip controls and the emoji scrubber.
// Built-ins send a named icon (v1.3) and never an emoji glyph or a colour — except the emoji
// scrubber's own entries, which are emoji by nature.

import type { Action, MediaCommand } from '../actions/types.ts';
import type { IconName } from '../icons.ts';
import type { ControlId, ItemBuiltinId, SliderId, StripButtonConfig, StripScrubberConfig } from './config.ts';

export const STRIP_PREFIX = 'strip:';
export const FN_PREFIX = 'fn:';
export const ESCAPE_ID = `${STRIP_PREFIX}esc`;
export const FUNCTION_KEY_COUNT = 12;

export const ESCAPE_ACTION: Action = { type: 'hotkey', keys: ['escape'] };

/** fn:f1 … fn:f12 → hotkey f1 … f12; anything else → undefined. */
export function functionKeyAction(id: string): Action | undefined {
  const match = /^fn:f([1-9]|1[0-2])$/.exec(id);
  return match ? { type: 'hotkey', keys: [`f${match[1]}`] } : undefined;
}

export interface SliderFace {
  label: string;
  icon: IconName;
}

export const SLIDER_FACES: Readonly<Record<SliderId, SliderFace>> = {
  brightness: { label: 'Brightness', icon: 'brightness' },
  volume: { label: 'Volume', icon: 'volume' },
};

const MEDIA_BUTTONS: Readonly<Record<'mute' | 'playPause' | 'previous' | 'next', { label: string; icon: IconName; command: MediaCommand }>> = {
  mute: { label: 'Mute', icon: 'mute', command: 'mute' },
  playPause: { label: 'Play/Pause', icon: 'play-pause', command: 'playPause' },
  previous: { label: 'Previous', icon: 'previous', command: 'previous' },
  next: { label: 'Next', icon: 'next', command: 'next' },
};

/** ~24 common emoji; each entry types its emoji through the ordinary `text` action. */
export const EMOJI = [
  '😀', '😂', '😊', '😍', '😘', '😎', '🤔', '😅', '😢', '😭', '😡', '😮',
  '👍', '👎', '👏', '🙏', '🙌', '💪', '👋', '🎉', '❤️', '🔥', '✅', '💯',
];

export function emojiScrubber(): StripScrubberConfig {
  return {
    kind: 'scrubber',
    id: 'emoji',
    label: 'Emoji',
    icon: 'emoji',
    items: EMOJI.map((glyph) => ({ label: '', glyph, action: { type: 'text', text: glyph } })),
  };
}

/** A built-in placed in an app region or the control strip (non-slider). */
export function builtinItem(id: ItemBuiltinId | Exclude<ControlId, SliderId>): StripButtonConfig | StripScrubberConfig {
  if (id === 'emoji') return emojiScrubber();
  const face = MEDIA_BUTTONS[id];
  return { kind: 'button', id, label: face.label, icon: face.icon, action: { type: 'media', command: face.command } };
}

export function isSliderId(id: string): id is SliderId {
  return id === 'brightness' || id === 'volume';
}
