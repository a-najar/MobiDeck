import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import { createImageResolver, createProcessImageLoader, describeImageFailure } from './resolver.ts';
import type { ImageLoader } from './resolver.ts';
import { encodeRgbaPng, sha256Hex } from './png.ts';
import { sourceId } from './source.ts';
import type { ImageSource } from './source.ts';
import { validateProfileConfig } from '../config.ts';
import type { ProfileConfig } from '../config.ts';
import type { Command } from '../actions/types.ts';

function profile(keys: Array<Record<string, unknown>>): ProfileConfig {
  const r = validateProfileConfig({ name: 'T', columns: 4, rows: 2, pages: [{ id: 'p', name: 'P', keys }] });
  assert.ok(r.ok, JSON.stringify(r.ok ? '' : r.errors));
  return r.config;
}

const pngFor = (seed: number) => encodeRgbaPng(2, 2, new Uint8Array(16).fill(seed));

/** Fake loader: one distinct PNG per source; records every call. */
function fakeLoader(fail: Record<string, string> = {}): ImageLoader & { calls: string[] } {
  const calls: string[] = [];
  const seeds = new Map<string, number>();
  return {
    calls,
    async load(source: ImageSource) {
      const id = sourceId(source);
      calls.push(id);
      if (fail[id]) throw new Error(fail[id]);
      if (!seeds.has(id)) seeds.set(id, seeds.size + 1);
      return pngFor(seeds.get(id)!);
    },
  };
}

const keys = [
  { id: 'spotify', slot: 0, label: 'S', action: { type: 'openApp', app: 'Spotify' } },
  { id: 'spotify2', slot: 1, label: 'S2', image: 'app:Spotify', action: { type: 'text', text: 'x' } },
  { id: 'file', slot: 2, label: 'F', image: '~/icons/obs.png', action: { type: 'text', text: 'x' } },
  { id: 'none', slot: 3, label: 'N', image: null, action: { type: 'openApp', app: 'Notes' } },
  { id: 'plain', slot: 4, label: 'P', action: { type: 'hotkey', keys: ['cmd', 'c'] } },
];

function setup(fail: Record<string, string> = {}, mtimes: Record<string, number> = { '/home/me/icons/obs.png': 1 }) {
  const loader = fakeLoader(fail);
  const warnings: string[] = [];
  const resolver = createImageResolver({
    loader,
    platform: 'mac',
    profileDir: '/home/me/.mobideck',
    homeDir: '/home/me',
    logger: { warn: (m) => warnings.push(m) },
    mtime: async (path) => mtimes[path],
  });
  return { loader, warnings, resolver, mtimes };
}

describe('createImageResolver', () => {
  it('uses the icon of a full .app / .lnk path written by the deck editor, cached by its mtime', async () => {
    const app = '/Applications/Adobe X/X.app';
    const { loader, resolver, mtimes } = setup({}, { [app]: 5 });
    const config = profile([{ id: 'x', slot: 0, label: 'X', action: { mac: { type: 'openApp', app } } }]);
    const first = await resolver.resolve(config);
    assert.ok(first.byKey.get('x'));
    await resolver.resolve(config);
    assert.deepEqual(loader.calls, [`app:${app}`]);
    mtimes[app] = 6; // app updated → icon re-extracted
    await resolver.resolve(config);
    assert.equal(loader.calls.length, 2);
  });

  it('resolves explicit, file and automatic openApp images; dedupes identical sources', async () => {
    const { loader, resolver, warnings } = setup();
    const images = await resolver.resolve(profile(keys));
    assert.deepEqual([...images.byKey.keys()].sort(), ['file', 'spotify', 'spotify2']);
    assert.equal(images.byKey.get('spotify'), images.byKey.get('spotify2'));
    assert.equal(images.byHash.size, 2);
    for (const [hash, bytes] of images.byHash) assert.equal(sha256Hex(bytes), hash);
    assert.deepEqual(loader.calls.sort(), ['app:Spotify', 'file:/home/me/icons/obs.png']);
    assert.deepEqual(warnings, []);
  });

  it('omits failed images with one warning per key and never throws', async () => {
    const { resolver, warnings } = setup({ 'app:Spotify': 'Application not found: Spotify' }, {});
    const images = await resolver.resolve(profile(keys));
    assert.equal(images.byKey.size, 0);
    assert.equal(warnings.length, 3);
    assert.match(warnings.find((w) => w.includes('"spotify"')) ?? '', /icon of "Spotify" \(Application not found: Spotify\)/);
    assert.match(warnings.find((w) => w.includes('"spotify2"')) ?? '', /image "app:Spotify"/);
    assert.match(warnings.find((w) => w.includes('"file"')) ?? '', /file not found: \/home\/me\/icons\/obs\.png/);
  });

  it('rejects loader output that is not a valid key image', async () => {
    const warnings: string[] = [];
    const resolver = createImageResolver({
      loader: { load: async () => encodeRgbaPng(300, 1, new Uint8Array(1200)) },
      platform: 'mac',
      profileDir: '/p',
      homeDir: '/h',
      logger: { warn: (m) => warnings.push(m) },
    });
    const images = await resolver.resolve(profile([keys[1]!]));
    assert.equal(images.byKey.size, 0);
    assert.match(warnings[0] ?? '', /more than 256×256/);
  });

  it('caches by (source, mtime): a reload reconverts only what changed', async () => {
    const { loader, resolver, mtimes } = setup();
    await resolver.resolve(profile(keys));
    loader.calls.length = 0;
    await resolver.resolve(profile(keys));
    assert.deepEqual(loader.calls, [], 'nothing reconverted');
    mtimes['/home/me/icons/obs.png'] = 2;
    await resolver.resolve(profile(keys));
    assert.deepEqual(loader.calls, ['file:/home/me/icons/obs.png']);
  });

  it('does not cache failures', async () => {
    const fail: Record<string, string> = { 'app:Spotify': 'not yet installed' };
    const { loader, resolver } = setup(fail);
    await resolver.resolve(profile([keys[0]!]));
    delete fail['app:Spotify'];
    const images = await resolver.resolve(profile([keys[0]!]));
    assert.equal(images.byKey.size, 1);
    assert.deepEqual(loader.calls, ['app:Spotify', 'app:Spotify']);
  });

  it('limits concurrent conversions', async () => {
    let running = 0;
    let peak = 0;
    const resolver = createImageResolver({
      loader: {
        async load() {
          running++;
          peak = Math.max(peak, running);
          await new Promise((r) => setTimeout(r, 5));
          running--;
          return pngFor(running + 1);
        },
      },
      platform: 'mac',
      profileDir: '/p',
      homeDir: '/h',
      logger: { warn() {} },
      concurrency: 2,
    });
    const many = Array.from({ length: 6 }, (_, i) => ({ id: `k${i}`, slot: i, label: '', image: `app:App${i}`, action: { type: 'text', text: 'x' } }));
    await resolver.resolve(profile(many));
    assert.equal(peak, 2);
  });
});

describe('createProcessImageLoader', () => {
  it('runs the platform commands in a private temp dir, returns the output and cleans up', async () => {
    const seen: Command[] = [];
    let workDir = '';
    const loader = createProcessImageLoader('mac', async (command) => {
      seen.push(command);
      const out = command.env['MD_OUT'] ?? command.args.at(-1)!;
      workDir = dirname(out);
      writeFileSync(out, pngFor(9));
    });
    const bytes = await loader.load({ kind: 'app', app: 'Finder' });
    assert.deepEqual(bytes, pngFor(9));
    assert.equal(seen.length, 2);
    assert.equal(seen[0]?.env['MD_APP'], 'Finder');
    assert.match(workDir, /mobideck-img-/);
    assert.equal(existsSync(workDir), false, 'temp dir removed');
  });

  it('cleans up when a command fails and reports unsupported platforms', async () => {
    let workDir = '';
    const loader = createProcessImageLoader('mac', async (command) => {
      workDir = dirname(command.args.at(-1)!);
      throw new Error('boom');
    });
    await assert.rejects(loader.load({ kind: 'file', path: '/x.png' }), /boom/);
    assert.equal(existsSync(workDir), false);
    await assert.rejects(createProcessImageLoader('unsupported', async () => {}).load({ kind: 'app', app: 'x' }), /not supported/);
  });
});

describe('describeImageFailure', () => {
  it('shortens osascript errors and maps spawn problems', () => {
    const stderr = 'execution error: Error: Error: Application not found: Foo (-2700)\n';
    assert.equal(describeImageFailure(stderr, new Error('x')), 'Application not found: Foo');
    assert.equal(describeImageFailure('', Object.assign(new Error('x'), { code: 'ENOENT' })), 'required system tool not found');
    assert.equal(describeImageFailure('', Object.assign(new Error('x'), { killed: true })), 'timed out');
    assert.equal(describeImageFailure('\n  Error 13: Cannot open file\nmore', new Error('x')), 'Error 13: Cannot open file');
    assert.equal(describeImageFailure('', new Error('x')), 'conversion failed');
  });
});
