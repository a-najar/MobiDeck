// v1.5 camera: what the WebSocket server and the desktop window talk to. Sits between the phones
// (who streams, which camera) and the consumers of the video, and keeps the read-only status the
// window's "Webcam" card shows.
//
// Consumers, any of which makes the phone stream (the demand is their union):
//  - the macOS Camera Extension, through the loopback relay (its own size and rate);
//  - the desktop's Webcam window (OBS Window Capture), while it is open;
//  - viewers of the loopback MJPEG stream (OBS Browser Source), while at least one is connected.
// Local consumers ask for LOCAL_CAMERA_DEMAND; when the extension asks too, its format wins.

import type { CameraDemand, CameraFacing } from '../protocol.ts';
import type { CameraRelayClient } from './relay-client.ts';

export interface CameraSource {
  deviceName: string;
  facing: CameraFacing;
}

/** A consumer on this Mac other than the extension. */
export type LocalCameraConsumer = 'window' | 'viewer';

/** What local consumers (Webcam window, stream viewers) ask the phone for. */
export const LOCAL_CAMERA_DEMAND: Readonly<CameraDemand> = Object.freeze({ want: true, width: 1280, height: 720, fps: 30 });

/** Everything the window shows. No secrets, no frame data. */
export interface CameraStatus {
  extensionConnected: boolean;
  /** The effective demand phones follow (the union of all consumers). */
  demand: CameraDemand;
  /** True while the extension itself asks for video. */
  extensionWants: boolean;
  /** True while the desktop's Webcam window is open. */
  windowOpen: boolean;
  /** Clients connected to the loopback MJPEG stream (the Webcam window's own page counts). */
  streamViewers: number;
  /** The loopback page for OBS, or null while the stream server isn't listening. */
  streamUrl: string | null;
  streaming: CameraSource | null;
  /** Frames accepted from the streaming phone in the last second. */
  fps: number;
}

/** The latest phone frame, for consumers that join mid-stream. */
export interface LatestFrame {
  jpeg: Buffer;
  /** When it arrived (the service's clock, ms). */
  at: number;
}

/** What the loopback MJPEG server needs from the service. */
export interface CameraFeed {
  /** Each accepted JPEG, as the phone sent it. */
  subscribeFrames(listener: (jpeg: Buffer) => void): () => void;
  /** The last frame while a phone streams; undefined when none does. */
  latestFrame(): LatestFrame | undefined;
  /** Registers a local consumer (adds demand). The returned release is idempotent. */
  addLocalConsumer(kind: LocalCameraConsumer): () => void;
}

export interface CameraService extends CameraFeed {
  /** The effective demand: the union of the extension and local consumers. */
  demand(): CameraDemand;
  /** Demand changes, for the server to turn into `cameraDemand` messages. */
  subscribeDemand(listener: (demand: CameraDemand) => void): () => void;
  /** Status changes for the window (at most about once per second while frames flow). */
  subscribeStatus(listener: () => void): () => void;
  /** The phone that now streams (replaces any previous one). */
  streamStarted(source: CameraSource): void;
  streamStopped(): void;
  /** One accepted JPEG frame from the streaming phone. False if no consumer took it. */
  frame(jpeg: Buffer): boolean;
  /** The loopback stream page for the window's card (null: not listening). */
  setStreamUrl(url: string | null): void;
  status(): CameraStatus;
  close(): void;
}

const sameDemand = (a: CameraDemand, b: CameraDemand): boolean =>
  a.want === b.want && a.width === b.width && a.height === b.height && a.fps === b.fps;

/** The extension's format when it asks; otherwise LOCAL_CAMERA_DEMAND while anything local watches. */
export function unionDemand(extension: CameraDemand, localConsumers: number): CameraDemand {
  if (extension.want || localConsumers <= 0) return { ...extension }; // unchanged when only the extension counts
  return { ...LOCAL_CAMERA_DEMAND };
}

const FPS_WINDOW_MS = 1000;

export function createCameraService(relay: CameraRelayClient, now: () => number = Date.now): CameraService {
  const demandListeners = new Set<(demand: CameraDemand) => void>();
  const statusListeners = new Set<() => void>();
  const frameListeners = new Set<(jpeg: Buffer) => void>();
  const local: Record<LocalCameraConsumer, number> = { window: 0, viewer: 0 };
  let streaming: CameraSource | null = null;
  let latest: LatestFrame | undefined;
  let streamUrl: string | null = null;
  const forwardedAt: number[] = [];
  let lastReportedFps = 0;
  let lastFpsReportAt = Number.NEGATIVE_INFINITY;

  const localCount = (): number => local.window + local.viewer;
  const effectiveDemand = (): CameraDemand => unionDemand(relay.demand(), localCount());
  let lastDemand = effectiveDemand();

  const fps = (): number => {
    const t = now();
    while (forwardedAt.length > 0 && (forwardedAt[0] as number) <= t - FPS_WINDOW_MS) forwardedAt.shift();
    return forwardedAt.length;
  };

  const emitStatus = (): void => {
    lastReportedFps = fps();
    lastFpsReportAt = now();
    for (const listener of [...statusListeners]) listener();
  };

  /** Re-derives the union; tells the server only about real changes, the window always. */
  const refresh = (): void => {
    const next = effectiveDemand();
    const changed = !sameDemand(next, lastDemand);
    lastDemand = next;
    if (changed) for (const listener of [...demandListeners]) listener({ ...next });
    emitStatus();
  };

  const unsubscribeRelay = relay.subscribe(refresh);

  return {
    demand: effectiveDemand,
    subscribeDemand(listener) {
      demandListeners.add(listener);
      return () => demandListeners.delete(listener);
    },
    subscribeStatus(listener) {
      statusListeners.add(listener);
      return () => statusListeners.delete(listener);
    },
    subscribeFrames(listener) {
      frameListeners.add(listener);
      return () => frameListeners.delete(listener);
    },
    latestFrame: () => (streaming && latest ? { ...latest } : undefined),
    addLocalConsumer(kind) {
      local[kind]++;
      refresh();
      let released = false;
      return () => {
        if (released) return;
        released = true;
        local[kind]--;
        refresh();
      };
    },
    streamStarted(source) {
      if (streaming?.deviceName === source.deviceName && streaming.facing === source.facing) return;
      streaming = { ...source };
      relay.setSource(source.deviceName);
      emitStatus();
    },
    streamStopped() {
      if (!streaming) return;
      streaming = null;
      latest = undefined;
      forwardedAt.length = 0;
      relay.setSource(null);
      emitStatus();
    },
    frame(jpeg) {
      // The extension only gets frames while it asks for them, exactly as before local consumers.
      const sentToExtension = relay.demand().want ? relay.sendFrame(jpeg) : false;
      const locals = localCount() > 0;
      latest = { jpeg, at: now() };
      for (const listener of [...frameListeners]) listener(jpeg);
      const delivered = sentToExtension || locals;
      if (delivered) forwardedAt.push(now());
      // The window's frame rate: refreshed about once a second, and only when it changed.
      if (now() - lastFpsReportAt >= FPS_WINDOW_MS && fps() !== lastReportedFps) emitStatus();
      return delivered;
    },
    setStreamUrl(url) {
      if (url === streamUrl) return;
      streamUrl = url;
      emitStatus();
    },
    status: () => ({
      extensionConnected: relay.connected,
      demand: effectiveDemand(),
      extensionWants: relay.demand().want,
      windowOpen: local.window > 0,
      streamViewers: local.viewer,
      streamUrl,
      streaming: streaming ? { ...streaming } : null,
      fps: streaming ? fps() : 0,
    }),
    close() {
      unsubscribeRelay();
      demandListeners.clear();
      statusListeners.clear();
      frameListeners.clear();
      relay.close();
    },
  };
}
