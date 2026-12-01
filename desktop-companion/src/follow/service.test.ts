import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { validateProfileConfig } from '../config.ts';
import type { ProfileConfig } from '../config.ts';
import type { ShowPageMessage } from '../protocol.ts';
import { FakeFrontmost } from '../testing/strip-fakes.ts';
import { createFollowAppService, pageForApp } from './service.ts';
import { createFrontmostHub } from './shared-frontmost.ts';

const SAFARI = { name: 'Safari', bundleId: 'com.apple.Safari', path: '/Applications/Safari.app' };
const CODE = { name: 'Code', bundleId: 'com.microsoft.VSCode', path: '/Applications/Visual Studio Code.app' };
const NOTES = { name: 'Notes', bundleId: 'com.apple.Notes' };
const CHROME_WIN = { name: 'Google Chrome', exe: 'chrome', path: 'C:\\Program Files\\Google\\Chrome\\chrome.exe' };

function profile(followApps?: unknown): ProfileConfig {
  const r = validateProfileConfig({
    name: 'Follow',
    columns: 3,
    rows: 2,
    pages: [
      { id: 'main', name: 'Main', keys: [{ id: 'f', slot: 0, label: 'Folder', folder: 'tools' }] },
      { id: 'browser', name: 'Browser', keys: [] },
      { id: 'code', name: 'Code', keys: [] },
      { id: 'tools', name: 'Tools', hidden: true, keys: [{ id: 'b', slot: 0, label: 'Back', back: true }] },
    ],
    ...(followApps === undefined ? {} : { followApps }),
  });
  assert.ok(r.ok, r.ok ? '' : JSON.stringify(r.errors));
  return r.config;
}

const MAPPED = { apps: [{ match: 'safari', page: 'browser' }, { match: 'com.microsoft.vscode', page: 'code' }, { match: 'chrome.exe', page: 'tools' }] };

/** `null`: a profile without a followApps block. */
function setup(followApps: unknown = MAPPED) {
  const frontmost = new FakeFrontmost();
  const service = createFollowAppService({ frontmost });
  const hints: ShowPageMessage[] = [];
  service.subscribe((m) => hints.push(m));
  service.setProfile(profile(followApps === null ? undefined : followApps));
  return { frontmost, service, hints };
}

describe('pageForApp', () => {
  const config = profile({ ...MAPPED, defaultPage: 'main' }).followApps;
  it('matches by name, bundle id or exe, case-insensitively; first entry wins', () => {
    assert.equal(pageForApp(config, SAFARI), 'browser');
    assert.equal(pageForApp(config, CODE), 'code');
    assert.equal(pageForApp(config, CHROME_WIN), 'tools', 'hidden pages are valid targets');
    const both = profile({ apps: [{ match: 'Safari', page: 'browser' }, { match: 'com.apple.safari', page: 'code' }] }).followApps;
    assert.equal(pageForApp(both, SAFARI), 'browser');
  });
  it('falls back to defaultPage, or nothing', () => {
    assert.equal(pageForApp(config, NOTES), 'main');
    assert.equal(pageForApp(profile(MAPPED).followApps, NOTES), undefined);
    assert.equal(pageForApp(undefined, SAFARI), undefined);
    assert.equal(pageForApp(profile({ ...MAPPED, enabled: false }).followApps, SAFARI), undefined);
  });
});

describe('follow-app service', () => {
  it('watches only while held, and emits showPage for mapped apps', () => {
    const { frontmost, service, hints } = setup();
    assert.equal(frontmost.active, false, 'no phone → no watcher');
    service.hold('phones', true);
    assert.equal(frontmost.active, true);
    frontmost.emit(SAFARI);
    assert.deepEqual(hints, [{ type: 'showPage', pageId: 'browser', reason: 'app', app: 'Safari' }]);
    service.hold('phones', false);
    assert.equal(frontmost.active, false);
    service.close();
  });

  it('never repeats the same hint, and stays put for unmapped apps', () => {
    const { frontmost, service, hints } = setup();
    service.hold('phones', true);
    frontmost.emit(SAFARI);
    frontmost.emit(NOTES); // unmapped, no default → nothing
    frontmost.emit(SAFARI); // same page as the last hint → nothing
    frontmost.emit(CODE);
    frontmost.emit(SAFARI);
    assert.deepEqual(hints.map((h) => h.pageId), ['browser', 'code', 'browser']);
    service.close();
  });

  it('defaultPage catches every other app', () => {
    const { frontmost, service, hints } = setup({ ...MAPPED, defaultPage: 'main' });
    service.hold('phones', true);
    frontmost.emit(SAFARI);
    frontmost.emit(NOTES);
    frontmost.emit({ name: 'Mail' }); // also main → no repeat
    assert.deepEqual(hints.map((h) => h.pageId), ['browser', 'main']);
    service.close();
  });

  it('does not watch when disabled or when there is nothing to map', () => {
    for (const followApps of [{ ...MAPPED, enabled: false }, { apps: [] }, null]) {
      const { frontmost, service } = setup(followApps);
      service.hold('phones', true);
      assert.equal(frontmost.active, false, JSON.stringify(followApps));
      service.close();
    }
  });

  it('follows profile changes: enabling starts the watcher, disabling stops it', () => {
    const { frontmost, service, hints } = setup({ ...MAPPED, enabled: false });
    service.hold('phones', true);
    assert.equal(frontmost.active, false);
    service.setProfile(profile(MAPPED));
    assert.equal(frontmost.active, true);
    frontmost.emit(CODE);
    service.setProfile(profile({ ...MAPPED, enabled: false }));
    assert.equal(frontmost.active, false);
    assert.deepEqual(hints.map((h) => h.pageId), ['code']);
    service.close();
  });

  it('forgets the last hint when the last phone leaves', () => {
    const { frontmost, service, hints } = setup();
    service.hold('phones', true);
    frontmost.emit(SAFARI);
    service.hold('phones', false);
    service.hold('phones', true);
    frontmost.emit(SAFARI);
    assert.deepEqual(hints.map((h) => h.pageId), ['browser', 'browser']);
    service.close();
  });

  it('clips the app name to 64 chars and leaves out an empty one', () => {
    const { frontmost, service, hints } = setup({ apps: [{ match: 'com.example.long', page: 'code' }, { match: 'com.example.blank', page: 'browser' }] });
    service.hold('phones', true);
    frontmost.emit({ name: 'x'.repeat(80), bundleId: 'com.example.long' });
    frontmost.emit({ name: '  ', bundleId: 'com.example.blank' });
    assert.equal(hints[0]?.app, 'x'.repeat(64));
    assert.equal('app' in (hints[1] ?? {}), false);
    service.close();
  });

  it('unsubscribe and close stop delivery', () => {
    const frontmost = new FakeFrontmost();
    const service = createFollowAppService({ frontmost });
    const hints: string[] = [];
    const off = service.subscribe((m) => hints.push(m.pageId));
    service.setProfile(profile(MAPPED));
    service.hold('phones', true);
    off();
    frontmost.emit(SAFARI);
    service.close();
    assert.equal(frontmost.active, false);
    assert.deepEqual(hints, []);
  });

  it('works without a frontmost source (unsupported OS)', () => {
    const service = createFollowAppService();
    service.setProfile(profile(MAPPED));
    service.hold('phones', true);
    service.close();
  });
});

describe('shared frontmost hub', () => {
  it('runs one real watcher while any subscriber is started and fans out', () => {
    const real = new FakeFrontmost();
    const hub = createFrontmostHub(real);
    const a = hub.subscriber()!;
    const b = hub.subscriber()!;
    const seenA: string[] = [];
    const seenB: string[] = [];
    a.start((app) => seenA.push(app.name));
    b.start((app) => seenB.push(app.name));
    assert.equal(real.starts, 1, 'one helper process, not two');
    real.emit(SAFARI);
    a.stop();
    assert.equal(real.active, true, 'still needed by b');
    real.emit(CODE);
    b.stop();
    assert.equal(real.active, false);
    assert.deepEqual(seenA, ['Safari']);
    assert.deepEqual(seenB, ['Safari', 'Code']);
  });

  it('replays the known app to a late subscriber, asynchronously', async () => {
    const real = new FakeFrontmost();
    const hub = createFrontmostHub(real);
    const strip = hub.subscriber()!;
    strip.start(() => {});
    real.emit(SAFARI);
    const late = hub.subscriber()!;
    const seen: string[] = [];
    late.start((app) => seen.push(app.name));
    assert.deepEqual(seen, [], 'never synchronously from start()');
    await Promise.resolve();
    assert.deepEqual(seen, ['Safari']);
  });

  it('skips a replay that is stale or no longer wanted', async () => {
    const real = new FakeFrontmost();
    const hub = createFrontmostHub(real);
    hub.subscriber()!.start(() => {});
    real.emit(SAFARI);
    const seen: string[] = [];
    const late = hub.subscriber()!;
    late.start((app) => seen.push(app.name));
    real.emit(CODE); // newer than the pending replay
    const stopped = hub.subscriber()!;
    const none: string[] = [];
    stopped.start((app) => none.push(app.name));
    stopped.stop();
    await Promise.resolve();
    assert.deepEqual(seen, ['Code']);
    assert.deepEqual(none, []);
  });

  it('hands out no subscribers without a real source', () => {
    assert.equal(createFrontmostHub(undefined).subscriber(), undefined);
  });

  it('a hub-fed follow service jumps to the current app when a phone connects', async () => {
    const real = new FakeFrontmost();
    const hub = createFrontmostHub(real);
    hub.subscriber()!.start(() => {}); // the strip, already watching (e.g. the window's preview)
    real.emit(CODE);
    const service = createFollowAppService({ frontmost: hub.subscriber()! });
    const hints: string[] = [];
    service.subscribe((m) => hints.push(m.pageId));
    service.setProfile(profile(MAPPED));
    service.hold('phones', true);
    assert.deepEqual(hints, []);
    await Promise.resolve();
    assert.deepEqual(hints, ['code']);
    service.close();
  });
});
