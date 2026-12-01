// v1.4 deck export (PROTOCOL.md "Deck file"): one profile + its key images in a single JSON file.
//
// - Every image FILE reference becomes "bundle:<sha256>" with the PNG embedded, so the deck
//   works on another computer and no local path (which may contain a user name) leaves this one.
// - "app:<name>" references stay as they are: the importing computer draws its own app icon.
// - An image that can't be loaded is dropped from the key (with a warning) rather than
//   exporting its path.
// - Machine settings (clipboard history, remote input, the active deck) are never included:
//   only the profile is exported.

import { checkKeyImage, sha256Hex } from '../images/png.ts';
import { APP_IMAGE_PREFIX } from '../images/source.ts';
import { BUNDLE_IMAGE_PREFIX, DECK_FORMAT, DECK_LIMITS, DECK_VERSION, forEachImageField } from './bundle.ts';

export interface ExportDeps {
  /** PNG bytes for an image path as written in profile.json (relative / ~ / absolute). */
  loadImage(spec: string): Promise<Buffer>;
  now?: () => Date;
}

export type ExportResult = { ok: true; text: string; images: number; warnings: string[] } | { ok: false; message: string };

export async function exportDeck(profileJson: Record<string, unknown>, deps: ExportDeps): Promise<ExportResult> {
  const profile = structuredClone(profileJson);
  const warnings: string[] = [];
  const images = new Map<string, string>(); // hash → base64
  const bySpec = new Map<string, string | undefined>(); // spec → hash (undefined: failed)

  const refs: Array<{ holder: Record<string, unknown>; field: string; path: string; spec: string }> = [];
  forEachImageField(profile, (holder, field, path) => {
    const value = holder[field];
    if (typeof value !== 'string' || value.startsWith(APP_IMAGE_PREFIX)) return;
    if (value.startsWith(BUNDLE_IMAGE_PREFIX)) {
      delete holder[field]; // a stale bundle reference: it has no bytes here
      return;
    }
    refs.push({ holder, field, path, spec: value });
  });

  for (const ref of refs) {
    if (!bySpec.has(ref.spec)) {
      try {
        const bytes = await deps.loadImage(ref.spec);
        const problem = checkKeyImage(bytes);
        if (problem) throw new Error(problem);
        const hash = sha256Hex(bytes);
        images.set(hash, Buffer.from(bytes).toString('base64'));
        bySpec.set(ref.spec, hash);
      } catch (error) {
        bySpec.set(ref.spec, undefined);
        warnings.push(`${ref.path}: image left out (${(error as Error).message})`);
      }
    }
    const hash = bySpec.get(ref.spec);
    if (hash === undefined) delete ref.holder[ref.field];
    else ref.holder[ref.field] = `${BUNDLE_IMAGE_PREFIX}${hash}`;
  }

  if (images.size > DECK_LIMITS.maxImages) {
    return { ok: false, message: `This deck has ${images.size} different images; a deck file holds at most ${DECK_LIMITS.maxImages}.` };
  }
  const deck = {
    format: DECK_FORMAT,
    version: DECK_VERSION,
    exportedAt: (deps.now ?? (() => new Date()))().toISOString(),
    profile,
    images: Object.fromEntries(images),
  };
  const text = `${JSON.stringify(deck, null, 2)}\n`;
  if (Buffer.byteLength(text, 'utf8') > DECK_LIMITS.maxFileBytes) {
    return { ok: false, message: `The deck file would be larger than ${DECK_LIMITS.maxFileBytes / (1024 * 1024)} MiB; use fewer or smaller key images.` };
  }
  return { ok: true, text, images: images.size, warnings };
}

/** "Streaming Setup" → "streaming-setup.mobideck.json". */
export function deckFileName(name: string): string {
  const base = name
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/[^A-Za-z0-9 _-]+/g, '')
    .trim()
    .replace(/\s+/g, '-')
    .slice(0, 48);
  return `${base.length > 0 ? base : 'deck'}.mobideck.json`;
}
