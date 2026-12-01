// v1.4 deck import (PROTOCOL.md "Deck file"). A shared deck is someone else's config, so:
//
// 1. previewImport() only VALIDATES (size, JSON, profile schema, every image hash — bundle.ts)
//    and lists every shell / openApp action. Nothing is written and nothing is run.
// 2. commitImport() writes the images to <dataDir>/images/<sha256>.png and the profile as a NEW,
//    inactive deck. If the deck has shell / openApp actions it refuses unless the user explicitly
//    confirmed them in the window (`acceptRisky`).
// Importing never switches decks, never touches settings.json and never executes an action.

import { chmodSync, mkdirSync, renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { formatErrors } from '../config.ts';
import { DIR_MODE, FILE_MODE } from '../storage.ts';
import { BUNDLE_IMAGE_PREFIX, DECK_LIMITS, forEachImageField, parseDeckBundle } from './bundle.ts';
import type { DeckBundle, RiskyAction } from './bundle.ts';
import type { ProfileStore, StoreResult } from './store.ts';

export const IMPORTED_IMAGES_DIR = 'images';

export interface ImportPreview {
  name: string;
  pages: number;
  keys: number;
  images: number;
  /** Every shell / openApp action; the user must confirm these before the deck is saved. */
  risky: RiskyAction[];
}

export type PreviewResult = { ok: true; bundle: DeckBundle; preview: ImportPreview } | { ok: false; message: string };

export function previewImport(text: string): PreviewResult {
  const parsed = parseDeckBundle(text);
  if (!parsed.ok) return { ok: false, message: `This is not a valid MobiDeck deck file:\n${formatErrors(parsed.errors.slice(0, 20))}` };
  const { bundle } = parsed;
  return {
    ok: true,
    bundle,
    preview: {
      name: bundle.config.name,
      pages: bundle.config.pages.length,
      keys: bundle.config.pages.reduce((n, page) => n + page.keys.length, 0),
      images: bundle.images.size,
      risky: bundle.risky,
    },
  };
}

export interface CommitOptions {
  store: ProfileStore;
  dataDir: string;
  /** True only after the user saw and confirmed every risky action in the window. */
  acceptRisky: boolean;
  /** Name for the new deck (defaults to the name in the file). */
  name?: string;
}

export function commitImport(bundle: DeckBundle, options: CommitOptions): StoreResult<string> {
  if (bundle.risky.length > 0 && !options.acceptRisky) {
    return { ok: false, message: `This deck runs ${bundle.risky.length} command(s) or app(s). Confirm them before importing.` };
  }
  if (bundle.images.size > DECK_LIMITS.maxImages) return { ok: false, message: 'Too many images.' };

  const imagesDir = join(options.dataDir, IMPORTED_IMAGES_DIR);
  if (bundle.images.size > 0) {
    mkdirSync(imagesDir, { recursive: true, mode: DIR_MODE });
    chmodSync(imagesDir, DIR_MODE);
    for (const [hash, bytes] of bundle.images) writeImage(join(imagesDir, `${hash}.png`), bytes);
  }

  // Image paths are relative to the data dir, where every deck's images resolve from.
  const profile = structuredClone(bundle.profileJson);
  forEachImageField(profile, (holder, field) => {
    const value = holder[field];
    if (typeof value === 'string' && value.startsWith(BUNDLE_IMAGE_PREFIX)) {
      holder[field] = `${IMPORTED_IMAGES_DIR}/${value.slice(BUNDLE_IMAGE_PREFIX.length)}.png`;
    }
  });
  return options.store.add(options.name ?? bundle.config.name, profile);
}

function writeImage(path: string, bytes: Buffer): void {
  const tmp = `${path}.${process.pid}.tmp`;
  writeFileSync(tmp, bytes, { mode: FILE_MODE });
  chmodSync(tmp, FILE_MODE);
  renameSync(tmp, path);
}
