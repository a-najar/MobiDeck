import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { webcamView } from './webcam-model.ts';
import type { CameraStatus } from '../src/camera/service.ts';

const demand = (want: boolean) => ({ want, width: 1280, height: 720, fps: 30 });
const URL = 'http://127.0.0.1:7720/webcam';

function status(over: Partial<CameraStatus> = {}): CameraStatus {
  return {
    extensionConnected: false,
    extensionWants: false,
    demand: demand(false),
    windowOpen: false,
    streamViewers: 0,
    streamUrl: null,
    streaming: null,
    fps: 0,
    ...over,
  };
}

const values = (s: CameraStatus) => Object.fromEntries(webcamView(s)!.rows.map((r) => [r.label, r.value]));

describe('webcam card', () => {
  it('is hidden when the camera is off', () => {
    assert.equal(webcamView(undefined), undefined);
  });

  it('says the extension is off without treating it as an error', () => {
    const view = webcamView(status())!;
    assert.deepEqual([view.pill, view.tone], ['Extension off', 'idle']);
    assert.deepEqual(values(status()), {
      'Camera extension': 'Not running',
      'Mac apps': '—',
      'Webcam window': 'Closed',
      'Stream viewers': 'Off',
      Phone: 'None',
      'Frame rate': '—',
    });
  });

  it('is idle (not "extension off") while the local stream for OBS runs', () => {
    const view = webcamView(status({ streamUrl: URL }))!;
    assert.equal(view.pill, 'Idle');
    assert.equal(view.streamUrl, URL);
    assert.equal(values(status({ streamUrl: URL }))['Stream viewers'], '0');
  });

  it('shows when a Mac app is waiting for a phone', () => {
    const s = status({ extensionConnected: true, extensionWants: true, demand: demand(true) });
    assert.equal(webcamView(s)!.pill, 'Waiting for phone');
    assert.equal(values(s)['Mac apps'], 'Using the camera (1280×720 @ 30 fps)');
  });

  it('shows the Webcam window and stream viewers as demand, apart from the extension', () => {
    const s = status({ extensionConnected: true, demand: demand(true), windowOpen: true, streamViewers: 2, streamUrl: URL });
    const view = webcamView(s)!;
    assert.equal(view.pill, 'Waiting for phone');
    assert.equal(view.windowOpen, true);
    assert.equal(values(s)['Mac apps'], 'Not using the camera');
    assert.equal(values(s)['Webcam window'], 'Open');
    assert.equal(values(s)['Stream viewers'], '2');
  });

  it('shows the streaming phone, its camera and the frame rate', () => {
    const s = status({ extensionConnected: true, extensionWants: true, demand: demand(true), streaming: { deviceName: 'Pixel 9', facing: 'front' }, fps: 29 });
    const view = webcamView(s)!;
    assert.deepEqual([view.pill, view.tone], ['Streaming', 'ok']);
    assert.deepEqual([values(s)['Phone'], values(s)['Frame rate']], ['Pixel 9 (front camera)', '29 fps']);
  });

  it('is idle when connected and nobody uses the camera', () => {
    assert.equal(webcamView(status({ extensionConnected: true }))!.pill, 'Idle');
  });
});
