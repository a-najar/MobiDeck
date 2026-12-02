import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { LOCAL_CAMERA_DEMAND, createCameraService, unionDemand } from './service.ts';
import type { CameraRelayClient } from './relay-client.ts';
import type { CameraDemand } from '../protocol.ts';

/** A fake relay: records sources and frames, lets the test set the demand. */
function fakeRelay() {
  const listeners = new Set<() => void>();
  const state = { connected: true, demand: { want: false, width: 1280, height: 720, fps: 30 } as CameraDemand, accept: true };
  const sources: Array<string | null> = [];
  const frames: Buffer[] = [];
  let closed = false;
  const relay: CameraRelayClient = {
    get connected() {
      return state.connected;
    },
    demand: () => ({ ...state.demand }),
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    setSource: (name) => void sources.push(name),
    sendFrame(jpeg) {
      if (!state.accept) return false;
      frames.push(jpeg);
      return true;
    },
    start() {},
    close() {
      closed = true;
    },
  };
  const set = (next: Partial<typeof state>): void => {
    Object.assign(state, next);
    for (const l of listeners) l();
  };
  return { relay, set, sources, frames, isClosed: () => closed };
}

describe('camera service', () => {
  it('passes demand changes on (only real changes) and reports status', () => {
    const fake = fakeRelay();
    const service = createCameraService(fake.relay);
    const demands: CameraDemand[] = [];
    let statusChanges = 0;
    service.subscribeDemand((d) => demands.push(d));
    service.subscribeStatus(() => statusChanges++);
    fake.set({ demand: { want: true, width: 1280, height: 720, fps: 30 } });
    fake.set({ demand: { want: true, width: 1280, height: 720, fps: 30 } }); // same again
    fake.set({ connected: false, demand: { want: false, width: 1280, height: 720, fps: 30 } });
    assert.deepEqual(demands.map((d) => d.want), [true, false]);
    assert.equal(statusChanges, 3); // the connection change is a status change too
    assert.deepEqual(service.status(), {
      extensionConnected: false,
      demand: { want: false, width: 1280, height: 720, fps: 30 },
      extensionWants: false,
      windowOpen: false,
      streamViewers: 0,
      streamUrl: null,
      streaming: null,
      fps: 0,
    });
  });

  it('names the streaming phone to the extension and clears it when the stream stops', () => {
    const fake = fakeRelay();
    const service = createCameraService(fake.relay);
    service.streamStarted({ deviceName: 'Pixel 9', facing: 'back' });
    service.streamStarted({ deviceName: 'Pixel 9', facing: 'back' }); // unchanged
    service.streamStarted({ deviceName: 'Pixel 9', facing: 'front' });
    assert.deepEqual(service.status().streaming, { deviceName: 'Pixel 9', facing: 'front' });
    service.streamStopped();
    service.streamStopped();
    assert.deepEqual(fake.sources, ['Pixel 9', 'Pixel 9', null]);
    assert.equal(service.status().streaming, null);
  });

  it('counts forwarded frames per second and reports the rate about once a second', () => {
    const fake = fakeRelay();
    let t = 0;
    fake.set({ demand: { want: true, width: 1280, height: 720, fps: 30 } });
    const service = createCameraService(fake.relay, () => t);
    let statusChanges = 0;
    service.subscribeStatus(() => statusChanges++);
    service.streamStarted({ deviceName: 'Pixel 9', facing: 'back' });
    const before = statusChanges;
    for (let i = 0; i < 30; i++) {
      t = 1000 + i * 33;
      assert.equal(service.frame(Buffer.from([0xff, 0xd8])), true);
    }
    assert.equal(service.status().fps, 30);
    assert.ok(statusChanges - before <= 2, `rate reported at most ~1/s (${statusChanges - before})`);
    fake.set({ accept: false });
    t = 3000;
    assert.equal(service.frame(Buffer.from([0xff, 0xd8])), false); // dropped frames don't count
    assert.equal(service.status().fps, 0);
  });

  it('the demand is the union of the extension, the Webcam window and stream viewers', () => {
    const fake = fakeRelay();
    const service = createCameraService(fake.relay);
    const demands: CameraDemand[] = [];
    service.subscribeDemand((d) => demands.push(d));
    assert.equal(service.demand().want, false);

    const closeWindow = service.addLocalConsumer('window');
    assert.deepEqual(service.demand(), { ...LOCAL_CAMERA_DEMAND });
    const viewerA = service.addLocalConsumer('viewer');
    const viewerB = service.addLocalConsumer('viewer');
    assert.deepEqual([service.status().windowOpen, service.status().streamViewers], [true, 2]);
    assert.equal(demands.length, 1, 'more local consumers are not a new demand');

    // The extension asks for its own format: it takes precedence over the local default.
    fake.set({ demand: { want: true, width: 1920, height: 1080, fps: 24 } });
    assert.deepEqual(service.demand(), { want: true, width: 1920, height: 1080, fps: 24 });
    assert.equal(service.status().extensionWants, true);
    // The extension stops; local consumers still want the default.
    fake.set({ demand: { want: false, width: 1920, height: 1080, fps: 24 } });
    assert.deepEqual(service.demand(), { ...LOCAL_CAMERA_DEMAND });

    closeWindow();
    closeWindow(); // idempotent
    viewerA();
    assert.equal(service.demand().want, true);
    viewerB();
    assert.equal(service.demand().want, false);
    assert.deepEqual(
      demands.map((d) => `${d.want}:${d.width}x${d.height}@${d.fps}`),
      ['true:1280x720@30', 'true:1920x1080@24', 'true:1280x720@30', 'false:1920x1080@24'],
    );
    assert.deepEqual([service.status().windowOpen, service.status().streamViewers], [false, 0]);
  });

  it('unionDemand: the extension wins when it asks, local default otherwise, else unchanged', () => {
    const ext = { want: true, width: 640, height: 480, fps: 15 };
    assert.deepEqual(unionDemand(ext, 0), ext);
    assert.deepEqual(unionDemand(ext, 3), ext);
    assert.deepEqual(unionDemand({ ...ext, want: false }, 1), { want: true, width: 1280, height: 720, fps: 30 });
    assert.deepEqual(unionDemand({ ...ext, want: false }, 0), { ...ext, want: false });
  });

  it('frames go to the extension only while it asks, and to local consumers while any watch', () => {
    const fake = fakeRelay();
    let t = 0;
    const service = createCameraService(fake.relay, () => t);
    const local: Buffer[] = [];
    service.subscribeFrames((jpeg) => local.push(jpeg));
    service.streamStarted({ deviceName: 'Pixel 9', facing: 'back' });
    const release = service.addLocalConsumer('viewer');
    const a = Buffer.from([0xff, 0xd8, 1]);
    assert.equal(service.frame(a), true);
    assert.equal(fake.frames.length, 0, 'the extension did not ask');
    assert.equal(local.length, 1);
    assert.equal(local[0], a, 'the same buffer, never re-encoded');
    t = 40;
    assert.deepEqual(service.latestFrame(), { jpeg: a, at: 0 });
    fake.set({ demand: { want: true, width: 1280, height: 720, fps: 30 } });
    assert.equal(service.frame(a), true);
    assert.equal(fake.frames.length, 1);
    release();
    service.streamStopped();
    assert.equal(service.latestFrame(), undefined, 'no phone: no latest frame');
  });

  it('shows the stream URL in the status', () => {
    const fake = fakeRelay();
    const service = createCameraService(fake.relay);
    let changes = 0;
    service.subscribeStatus(() => changes++);
    service.setStreamUrl('http://127.0.0.1:7720/webcam');
    service.setStreamUrl('http://127.0.0.1:7720/webcam');
    assert.equal(service.status().streamUrl, 'http://127.0.0.1:7720/webcam');
    assert.equal(changes, 1);
  });

  it('close() closes the relay', () => {
    const fake = fakeRelay();
    createCameraService(fake.relay).close();
    assert.equal(fake.isClosed(), true);
  });
});
