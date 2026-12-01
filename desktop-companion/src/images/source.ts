// Where a key's image comes from. PURE: turns the config's `image` field (plus the key's
// action, for the automatic app icon) into a source description; nothing is read here.

import { isAbsolute, join, resolve } from 'node:path';
import type { Action, Platform } from '../actions/types.ts';

export const APP_IMAGE_PREFIX = 'app:';
export const MAX_IMAGE_PATH = 1024;
/** Same cap as actions/validate.ts MAX_APP_LENGTH (kept local to avoid an import cycle). */
const MAX_IMAGE_APP = 256;
// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

/** Shape-only check of an `image` field (pure and synchronous: files are not looked at here). */
export function checkImageSpec(image: unknown): string | undefined {
  const expected = `must be a file path, "${APP_IMAGE_PREFIX}<application>" or null`;
  if (image === null) return undefined;
  if (typeof image !== 'string' || image.trim().length === 0) return expected;
  if (CONTROL_CHARS.test(image)) return `${expected} (no control characters)`;
  if (image.startsWith(APP_IMAGE_PREFIX)) {
    const app = image.slice(APP_IMAGE_PREFIX.length).trim();
    if (app.length === 0 || app.length > MAX_IMAGE_APP) return `"${APP_IMAGE_PREFIX}" must be followed by an application name of 1..${MAX_IMAGE_APP} chars`;
    return undefined;
  }
  if (image.length > MAX_IMAGE_PATH) return `path must be at most ${MAX_IMAGE_PATH} chars`;
  return undefined;
}

export type ImageSource =
  /** A picture file chosen by the user; `path` is absolute. */
  | { kind: 'file'; path: string }
  /** The icon of an installed application (name, bundle path or exe path). */
  | { kind: 'app'; app: string };

/** Stable identity of a source, used as the cache key and to dedupe identical sources. */
export function sourceId(source: ImageSource): string {
  return source.kind === 'file' ? `file:${source.path}` : `${APP_IMAGE_PREFIX}${source.app}`;
}

export interface SourceContext {
  platform: Platform;
  /** Directory of profile.json; relative image paths resolve against it. */
  profileDir: string;
  homeDir: string;
}

/**
 * - `"app:Spotify"`  → that app's icon
 * - `"~/x.png"`, `"/abs.png"`, `"rel.png"` → a user file
 * - `null`           → no image, not even the automatic one
 * - omitted          → the icon of the app a single `openApp` action opens (for this platform)
 */
export function imageSourceFor(image: string | null | undefined, action: Action | undefined, context: SourceContext): ImageSource | undefined {
  if (image === null) return undefined;
  if (image === undefined) {
    const app = action === undefined ? undefined : singleOpenApp(action, context.platform);
    return app === undefined ? undefined : { kind: 'app', app };
  }
  if (image.startsWith(APP_IMAGE_PREFIX)) return { kind: 'app', app: image.slice(APP_IMAGE_PREFIX.length).trim() };
  return { kind: 'file', path: resolveUserPath(image, context.profileDir, context.homeDir) };
}

export function resolveUserPath(raw: string, baseDir: string, homeDir: string): string {
  if (raw === '~') return homeDir;
  if (raw.startsWith('~/') || raw.startsWith('~\\')) return join(homeDir, raw.slice(2));
  return isAbsolute(raw) ? resolve(raw) : resolve(baseDir, raw);
}

/** The app opened by the action when, on this platform, it is exactly one `openApp`. */
export function singleOpenApp(action: Action | undefined, platform: Platform): string | undefined {
  if (action === undefined) return undefined; // v1.4 keys without an action (folder, back, toggle, live)
  if (action.type === undefined) {
    if (platform === 'unsupported') return undefined;
    const chosen = platform === 'mac' ? action.mac : action.windows;
    return chosen ? singleOpenApp(chosen, platform) : undefined;
  }
  return action.type === 'openApp' ? action.app : undefined;
}
