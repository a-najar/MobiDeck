// v1.5 webcam: the window's "Webcam" card. PURE (no Electron or DOM imports) so it is unit-tested,
// and its types are shared with the sandboxed renderer (type-only imports are erased).

import type { CameraStatus } from '../src/camera/service.ts';

export type WebcamTone = 'ok' | 'idle';

export interface WebcamRow {
  label: string;
  value: string;
}

export interface WebcamView {
  /** Short state for the card's pill. */
  pill: string;
  tone: WebcamTone;
  rows: WebcamRow[];
  /** The loopback page for OBS (Browser Source); null while the local stream isn't running. */
  streamUrl: string | null;
  windowOpen: boolean;
}

export type WebcamWindowResult = { ok: true } | { ok: false; message: string };

/** What the renderer gets as `window.mobideckWebcam` (preload.cts). */
export interface WebcamApi {
  get(): Promise<WebcamView | undefined>;
  onChange(listener: (view: WebcamView | undefined) => void): () => void;
  /** Opens (or brings forward) the "MobiDeck Webcam" window. */
  openWindow(): Promise<WebcamWindowResult>;
  /** Copies the stream page URL to the clipboard. */
  copyUrl(): Promise<boolean>;
}

/** undefined (no card) when the camera is off, i.e. not on macOS or MobiDeck isn't running. */
export function webcamView(status: CameraStatus | undefined): WebcamView | undefined {
  if (!status) return undefined;
  const { extensionConnected, extensionWants, demand, streaming, fps, windowOpen, streamViewers, streamUrl } = status;
  const size = `${demand.width}×${demand.height} @ ${demand.fps} fps`;
  const rows: WebcamRow[] = [
    { label: 'Camera extension', value: extensionConnected ? 'Connected' : 'Not running' },
    { label: 'Mac apps', value: !extensionConnected ? '—' : extensionWants ? `Using the camera (${size})` : 'Not using the camera' },
    { label: 'Webcam window', value: windowOpen ? 'Open' : 'Closed' },
    { label: 'Stream viewers', value: streamUrl === null ? 'Off' : String(streamViewers) },
    { label: 'Phone', value: streaming ? `${streaming.deviceName} (${streaming.facing} camera)` : 'None' },
    { label: 'Frame rate', value: streaming && demand.want ? `${fps} fps` : '—' },
  ];
  const view = (pill: string, tone: WebcamTone): WebcamView => ({ pill, tone, rows, streamUrl, windowOpen });
  if (streaming && demand.want) return view('Streaming', 'ok');
  if (demand.want) return view('Waiting for phone', 'idle');
  // Not an error: the extension is optional, and the local stream for OBS works without it.
  if (!extensionConnected && streamUrl === null) return view('Extension off', 'idle');
  return view('Idle', 'idle');
}
