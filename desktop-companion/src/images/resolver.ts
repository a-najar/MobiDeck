// Resolves every key's image for a profile: source → normalized PNG → sha256 → in-memory store.
// The loader (which spawns sips/osascript/PowerShell) is injected so tests never spawn anything.

import { execFile } from 'node:child_process';
import { mkdtemp, readFile, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { Command, Platform } from '../actions/types.ts';
import type { ProfileConfig } from '../config.ts';
import { checkKeyImage, sha256Hex } from './png.ts';
import { imageCommands } from './platform-commands.ts';
import { imageSourceFor, sourceId } from './source.ts';
import type { ImageSource } from './source.ts';
import { stripImageWants } from '../strip/compose.ts';

/** Images referenced by the current profile: key id (or strip image key) → hash, and hash → PNG bytes. */
export interface ProfileImages {
  readonly byKey: ReadonlyMap<string, string>;
  readonly byHash: ReadonlyMap<string, Buffer>;
}

export const NO_IMAGES: ProfileImages = { byKey: new Map(), byHash: new Map() };

export interface ImageLoader {
  /** Returns PNG bytes of at most 256×256 px. Rejects with a short, readable reason. */
  load(source: ImageSource): Promise<Buffer>;
}

const IMAGE_COMMAND_TIMEOUT_MS = 15_000;

export type CommandRunner = (command: Command) => Promise<void>;

export const runImageCommand: CommandRunner = (command) =>
  new Promise((resolve, reject) => {
    execFile(
      command.file,
      command.args,
      { env: { ...process.env, ...command.env }, timeout: IMAGE_COMMAND_TIMEOUT_MS, windowsHide: true, maxBuffer: 256 * 1024 },
      (error, _stdout, stderr) => {
        if (!error) return resolve();
        reject(new Error(describeImageFailure(String(stderr ?? ''), error)));
      },
    );
  });

/** Turns tool stderr into one short line, e.g. "Application not found: Foo". Exported for tests. */
export function describeImageFailure(stderr: string, error: Error & { code?: unknown; killed?: boolean }): string {
  if (error.code === 'ENOENT') return 'required system tool not found';
  if (error.killed) return 'timed out';
  const line = stderr.split(/\r?\n/).map((l) => l.trim()).find((l) => l.length > 0);
  if (!line) return 'conversion failed';
  // osascript: "…: execution error: Error: Error: Application not found: Foo (-2700)"
  const jxa = /execution error: (?:Error: )*(.*?)(?: \(-?\d+\))?$/.exec(line);
  return (jxa?.[1] ?? line).slice(0, 160);
}

/** Runs the platform's conversion commands in a private temp dir (0700) and always cleans up. */
export function createProcessImageLoader(platform: Platform, run: CommandRunner = runImageCommand): ImageLoader {
  return {
    async load(source) {
      const workDir = await mkdtemp(join(tmpdir(), 'mobideck-img-'));
      try {
        const plan = imageCommands(source, platform, workDir);
        if (!plan) throw new Error('images are not supported on this platform');
        for (const command of plan.commands) await run(command);
        return await readFile(plan.output);
      } finally {
        await rm(workDir, { recursive: true, force: true });
      }
    },
  };
}

export interface ImageResolverOptions {
  loader: ImageLoader;
  platform: Platform;
  /** Directory of profile.json, for relative image paths. */
  profileDir: string;
  homeDir: string;
  logger: { warn(message: string): void };
  /** mtime (ms) of a path, or undefined if it doesn't exist. Injectable for tests. */
  mtime?: (path: string) => Promise<number | undefined>;
  concurrency?: number;
}

export interface ImageResolver {
  resolve(config: ProfileConfig): Promise<ProfileImages>;
}

interface CacheEntry {
  mtime: number | undefined;
  bytes: Buffer;
  hash: string;
}

type Outcome = { ok: true; bytes: Buffer; hash: string } | { ok: false; reason: string };

const defaultMtime = async (path: string): Promise<number | undefined> => {
  try {
    return (await stat(path)).mtimeMs;
  } catch {
    return undefined;
  }
};

/**
 * Successful results are cached by (source, mtime of the file or app bundle), so a profile
 * reload only converts images that are new or changed. App names (not paths) have no file to
 * stat; their icons are cached for the life of the process. Failures are not cached.
 */
export function createImageResolver(options: ImageResolverOptions): ImageResolver {
  const { loader, logger } = options;
  const mtimeOf = options.mtime ?? defaultMtime;
  const concurrency = Math.max(1, options.concurrency ?? 4);
  let cache = new Map<string, CacheEntry>();

  const loadSource = async (source: ImageSource): Promise<{ outcome: Outcome; entry?: [string, CacheEntry] }> => {
    const id = sourceId(source);
    const statPath = source.kind === 'file' ? source.path : isPathLike(source.app) ? source.app : undefined;
    const mtime = statPath === undefined ? undefined : await mtimeOf(statPath);
    if (source.kind === 'file' && mtime === undefined) return { outcome: { ok: false, reason: `file not found: ${source.path}` } };
    const cached = cache.get(id);
    if (cached && cached.mtime === mtime) return { outcome: { ok: true, bytes: cached.bytes, hash: cached.hash }, entry: [id, cached] };
    try {
      const bytes = await loader.load(source);
      const problem = checkKeyImage(bytes);
      if (problem) return { outcome: { ok: false, reason: problem } };
      const entry: CacheEntry = { mtime, bytes, hash: sha256Hex(bytes) };
      return { outcome: { ok: true, bytes, hash: entry.hash }, entry: [id, entry] };
    } catch (error) {
      return { outcome: { ok: false, reason: (error as Error).message || 'conversion failed' } };
    }
  };

  return {
    async resolve(config) {
      const context = { platform: options.platform, profileDir: options.profileDir, homeDir: options.homeDir };
      const wanted: Array<{ keyId: string; source: ImageSource; explicit: boolean }> = [];
      for (const page of config.pages) {
        for (const key of page.keys) {
          const source = imageSourceFor(key.image, key.action, context);
          if (source) wanted.push({ keyId: key.id, source, explicit: key.image !== undefined });
        }
      }
      // v1.2: Touch strip buttons, under their strip image keys (never valid key ids).
      for (const want of stripImageWants(config.touchStrip)) {
        const source = imageSourceFor(want.image, want.action, context);
        if (source) wanted.push({ keyId: want.key, source, explicit: want.image !== undefined });
      }

      // One conversion per distinct source, at most `concurrency` processes at a time.
      const unique = [...new Map(wanted.map((w) => [sourceId(w.source), w.source])).entries()];
      const results = new Map<string, Awaited<ReturnType<typeof loadSource>>>();
      let next = 0;
      const worker = async (): Promise<void> => {
        while (next < unique.length) {
          const [id, source] = unique[next++] as [string, ImageSource];
          results.set(id, await loadSource(source));
        }
      };
      await Promise.all(Array.from({ length: Math.min(concurrency, unique.length) }, worker));

      const nextCache = new Map<string, CacheEntry>();
      const byKey = new Map<string, string>();
      const byHash = new Map<string, Buffer>();
      for (const { keyId, source, explicit } of wanted) {
        const result = results.get(sourceId(source));
        if (!result) continue;
        if (result.entry) nextCache.set(...result.entry);
        if (result.outcome.ok) {
          byKey.set(keyId, result.outcome.hash);
          byHash.set(result.outcome.hash, result.outcome.bytes);
        } else {
          const what = explicit ? `image "${source.kind === 'app' ? `app:${source.app}` : source.path}"` : `the icon of "${source.kind === 'app' ? source.app : source.path}"`;
          logger.warn(`Key "${keyId}": could not load ${what} (${result.outcome.reason}); it is shown without an image.`);
        }
      }
      // Keep only what the current profile uses, so the cache can't grow without bound.
      cache = nextCache;
      return { byKey, byHash };
    },
  };
}

function isPathLike(app: string): boolean {
  return app.startsWith('/') || /^[A-Za-z]:[\\/]/.test(app) || app.startsWith('\\\\');
}
