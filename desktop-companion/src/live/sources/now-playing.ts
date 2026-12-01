// Now playing (macOS): asks Spotify and Music, but ONLY when they are already running — JXA's
// `Application(name).running()` never launches an app, and a missing app is just "not playing".
// No private MediaRemote framework. Artwork: Spotify gives an https URL on its own CDN (fetched
// with a size cap), Music hands over the raw picture (written to a private temp file); both go
// through the normal image loader, so phones get a ≤ 256 px PNG served by getImage.
// Windows: not available (no dependency-free reader of the system media session).

import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { Platform } from '../../actions/types.ts';
import { MAC_ENV_PRELUDE } from '../../actions/build-commands.ts';
import type { KeyStateUpdate } from '../../keystate/hub.ts';
import type { ImageLoader } from '../../images/resolver.ts';
import { checkKeyImage, sha256Hex } from '../../images/png.ts';
import type { OutputRunner } from '../process.ts';
import { appleScript, jxa } from '../process.ts';

export interface NowPlaying {
  app: 'Spotify' | 'Music';
  playing: boolean;
  title: string;
  artist: string;
  /** Spotify only. */
  artworkUrl?: string;
}

export interface NowPlayingReader {
  /** undefined = nothing is playing or paused (or no player is running). */
  read(): Promise<NowPlaying | undefined>;
  /** PNG ≤ 256 px of the track's artwork, or undefined. */
  artwork(track: NowPlaying): Promise<Buffer | undefined>;
}

export const MAC_NOW_PLAYING_JXA = `function run() {
  function info(name) {
    var app;
    try { app = Application(name); if (!app.running()) return null; } catch (e) { return null; }
    try {
      var state = String(app.playerState());
      if (state === 'stopped') return null;
      var t = app.currentTrack;
      var out = { app: name, playing: state === 'playing', title: String(t.name() || ''), artist: String(t.artist() || '') };
      if (name === 'Spotify') { try { out.artworkUrl = String(t.artworkUrl() || ''); } catch (e) {} }
      return out;
    } catch (e) { return null; }
  }
  var spotify = info('Spotify');
  var music = info('Music');
  var pick = spotify && spotify.playing ? spotify : music && music.playing ? music : spotify || music;
  return pick ? JSON.stringify(pick) : '';
}`;

/** Writes the current Music track's artwork to MD_OUT. Music must already be running (checked first). */
export const MAC_MUSIC_ARTWORK_SCRIPT: readonly string[] = [
  ...MAC_ENV_PRELUDE,
  'set outPath to mdEnv("MD_OUT")',
  'set musicApp to "Music"',
  'if application musicApp is running then',
  'using terms from application "Music"',
  'tell application musicApp to set artData to raw data of artwork 1 of current track',
  'end using terms from',
  'set outFile to open for access (POSIX file outPath) with write permission',
  'try',
  'write artData to outFile',
  'end try',
  'close access outFile',
  'end if',
];

const MAX_FIELD = 256;

/** Parses the JXA output. Pure; anything unexpected → undefined. */
export function parseNowPlaying(text: string): NowPlaying | undefined {
  const trimmed = text.trim();
  if (!trimmed) return undefined;
  let raw: unknown;
  try {
    raw = JSON.parse(trimmed);
  } catch {
    return undefined;
  }
  if (typeof raw !== 'object' || raw === null) return undefined;
  const r = raw as Record<string, unknown>;
  if ((r['app'] !== 'Spotify' && r['app'] !== 'Music') || typeof r['playing'] !== 'boolean') return undefined;
  const text_ = (v: unknown): string => (typeof v === 'string' ? v.slice(0, MAX_FIELD) : '');
  const track: NowPlaying = { app: r['app'], playing: r['playing'], title: text_(r['title']), artist: text_(r['artist']) };
  const url = text_(r['artworkUrl']);
  if (url && isSpotifyArtworkUrl(url)) track.artworkUrl = url;
  return track;
}

/** Only https on Spotify's image CDN: the URL comes from another app, so it is not trusted blindly. */
export function isSpotifyArtworkUrl(url: string): boolean {
  try {
    const u = new URL(url);
    return u.protocol === 'https:' && (u.hostname === 'i.scdn.co' || u.hostname.endsWith('.scdn.co') || u.hostname.endsWith('.spotifycdn.com'));
  } catch {
    return false;
  }
}

/** Identity of a track's artwork, so it is fetched once per track. */
export function artworkKey(track: NowPlaying): string {
  return `${track.app}\u0000${track.title}\u0000${track.artist}\u0000${track.artworkUrl ?? ''}`;
}

const MAX_ARTWORK_DOWNLOAD = 2 * 1024 * 1024;
const ARTWORK_TIMEOUT_MS = 5000;

export type Fetcher = (url: string, init: { signal: AbortSignal }) => Promise<{ ok: boolean; arrayBuffer(): Promise<ArrayBuffer> }>;

export function systemNowPlaying(platform: Platform, run: OutputRunner, loader: ImageLoader | undefined, fetcher: Fetcher = fetch): NowPlayingReader | undefined {
  if (platform !== 'mac') return undefined;
  const toPng = async (write: (path: string) => Promise<boolean>): Promise<Buffer | undefined> => {
    if (!loader) return undefined;
    const dir = await mkdtemp(join(tmpdir(), 'mobideck-art-'));
    try {
      const path = join(dir, 'artwork');
      if (!(await write(path))) return undefined;
      const png = await loader.load({ kind: 'file', path });
      return checkKeyImage(png) ? undefined : png;
    } catch {
      return undefined;
    } finally {
      await rm(dir, { recursive: true, force: true });
    }
  };
  return {
    async read() {
      const out = await run(jxa(MAC_NOW_PLAYING_JXA));
      return out.code === 0 ? parseNowPlaying(out.stdout) : undefined;
    },
    artwork(track) {
      if (track.app === 'Music') {
        return toPng(async (path) => (await run(appleScript(MAC_MUSIC_ARTWORK_SCRIPT, { MD_OUT: path }))).code === 0);
      }
      const url = track.artworkUrl;
      if (!url) return Promise.resolve(undefined);
      return toPng(async (path) => {
        const response = await fetcher(url, { signal: AbortSignal.timeout(ARTWORK_TIMEOUT_MS) });
        if (!response.ok) return false;
        const bytes = Buffer.from(await response.arrayBuffer());
        if (bytes.length === 0 || bytes.length > MAX_ARTWORK_DOWNLOAD) return false;
        await writeFile(path, bytes, { mode: 0o600 });
        return true;
      });
    },
  };
}

/**
 * Turns readings into overrides, fetching artwork once per track. The returned function is the
 * source's tick; `artwork: false` on the key skips pictures.
 */
export function createNowPlayingSource(reader: NowPlayingReader | undefined) {
  let lastKey: string | undefined;
  let lastArt: { hash: string; bytes: Buffer } | undefined;
  return async (id: string, withArtwork: boolean): Promise<KeyStateUpdate> => {
    if (!reader) return { id, caption: 'Not available' };
    const track = await reader.read();
    if (!track) return { id, caption: 'Not playing' };
    const update: KeyStateUpdate = {
      id,
      label: track.title || track.app,
      caption: track.playing ? track.artist || track.app : `Paused${track.artist ? ` · ${track.artist}` : ''}`,
      icon: track.playing ? 'music' : 'pause',
    };
    if (withArtwork) {
      const key = artworkKey(track);
      if (key !== lastKey) {
        lastKey = key;
        const bytes = await reader.artwork(track);
        lastArt = bytes ? { hash: sha256Hex(bytes), bytes } : undefined;
      }
      if (lastArt) {
        update.image = lastArt.hash;
        update.imageBytes = lastArt.bytes;
      }
    }
    return update;
  };
}
