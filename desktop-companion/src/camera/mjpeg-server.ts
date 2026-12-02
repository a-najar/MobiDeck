// v1.5 webcam, "OBS route": the phone's video as a local MJPEG stream, so OBS (Browser Source or
// Window Capture of the Webcam window) can turn it into a virtual camera for Zoom, Meet, FaceTime.
//
//   GET /webcam.mjpg  multipart/x-mixed-replace; each part is one phone JPEG exactly as received
//   GET /webcam       a black page that shows the stream letterboxed (OBS Browser Source, 1280×720)
//
// Loopback only: binds 127.0.0.1 (never 0.0.0.0) and answers 403 to any non-loopback Host header,
// so a web page can't reach it through DNS rebinding. At most MAX_STREAM_VIEWERS streams at once
// (503 beyond). A viewer that can't keep up loses frames; nothing is ever queued for it. Every
// connected stream viewer is camera demand. While no fresh frame exists (no phone, or none for
// over STALE_FRAME_MS) viewers get a calm placeholder JPEG about once a second.

import { createHash } from 'node:crypto';
import { createServer } from 'node:http';
import type { IncomingMessage, Server, ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';
import type { Logger } from '../server.ts';
import type { CameraFeed } from './service.ts';

export const DEFAULT_WEBCAM_HTTP_PORT = 7720;
export const WEBCAM_HTTP_HOST = '127.0.0.1';
export const MAX_STREAM_VIEWERS = 4;
/** A frame older than this counts as "no video" and the placeholder is shown instead. */
export const STALE_FRAME_MS = 1_500;
/** How often a viewer without fresh video gets the placeholder again. */
export const PLACEHOLDER_INTERVAL_MS = 1_000;
/** Once a viewer's write queue holds more than this, its frames are dropped until it drains. */
export const MAX_QUEUED_VIEWER_BYTES = 1024 * 1024;
export const STREAM_PATH = '/webcam.mjpg';
export const PAGE_PATH = '/webcam';
const BOUNDARY = 'mobideckframe';

/** MOBIDECK_WEBCAM_HTTP_PORT overrides 7720. */
export function webcamHttpPortFromEnv(env: NodeJS.ProcessEnv = process.env): number {
  const raw = env['MOBIDECK_WEBCAM_HTTP_PORT'];
  const port = raw === undefined ? DEFAULT_WEBCAM_HTTP_PORT : Number(raw);
  return Number.isInteger(port) && port >= 1 && port <= 65535 ? port : DEFAULT_WEBCAM_HTTP_PORT;
}

export interface WebcamHttpTimers {
  setInterval(callback: () => void, ms: number): unknown;
  clearInterval(handle: unknown): void;
}

const realTimers: WebcamHttpTimers = {
  setInterval: (callback, ms) => {
    const handle = setInterval(callback, ms);
    handle.unref();
    return handle;
  },
  clearInterval: (handle) => clearInterval(handle as NodeJS.Timeout),
};

export interface WebcamHttpOptions {
  feed: CameraFeed;
  /** The JPEG shown while there is no video. */
  placeholderJpeg: Buffer;
  logger: Logger;
  /** Default 7720; tests pass 0 (ephemeral). */
  port?: number;
  now?: () => number;
  timers?: WebcamHttpTimers;
  maxViewers?: number;
  maxQueuedBytes?: number;
}

export interface WebcamHttpServer {
  readonly port: number;
  /** http://127.0.0.1:<port>/webcam (the page for OBS Browser Source). */
  readonly pageUrl: string;
  readonly streamUrl: string;
  viewers(): number;
  /** Frames skipped for backed-up viewers since start (diagnostics and tests). */
  droppedFrames(): number;
  close(): Promise<void>;
}

/** Host header values that can only come from this machine (DNS-rebinding guard). */
export function isLoopbackHost(host: string | undefined, port: number): boolean {
  if (!host) return false;
  const value = host.trim().toLowerCase();
  for (const name of ['127.0.0.1', 'localhost']) {
    if (value === name || value === `${name}:${port}`) return true;
  }
  return false;
}

export function webcamPageHtml(port: number): { html: string; csp: string } {
  const style =
    'html,body{margin:0;height:100%;background:#000;overflow:hidden;-webkit-app-region:drag;cursor:default}' +
    'img{display:block;width:100vw;height:100vh;object-fit:contain;background:#000;-webkit-user-drag:none;user-select:none}';
  const origin = `http://${WEBCAM_HTTP_HOST}:${port}`;
  const styleHash = createHash('sha256').update(style).digest('base64');
  const csp = `default-src 'none'; img-src ${origin}; style-src 'sha256-${styleHash}'; base-uri 'none'; form-action 'none'`;
  const html =
    '<!doctype html><html lang="en"><head><meta charset="utf-8">' +
    '<meta name="viewport" content="width=device-width, initial-scale=1">' +
    `<title>MobiDeck Webcam</title><style>${style}</style></head>` +
    `<body><img src="${origin}${STREAM_PATH}" alt="MobiDeck webcam"></body></html>`;
  return { html, csp };
}

interface Viewer {
  res: ServerResponse;
  /** When this viewer last got a placeholder (so it gets one about once a second while idle). */
  placeholderAt: number;
  release(): void;
}

export async function startWebcamHttpServer(options: WebcamHttpOptions): Promise<WebcamHttpServer> {
  const { feed, placeholderJpeg, logger } = options;
  const now = options.now ?? Date.now;
  const timers = options.timers ?? realTimers;
  const maxViewers = options.maxViewers ?? MAX_STREAM_VIEWERS;
  const maxQueued = options.maxQueuedBytes ?? MAX_QUEUED_VIEWER_BYTES;
  const viewers = new Set<Viewer>();
  let dropped = 0;
  let boundPort = options.port ?? DEFAULT_WEBCAM_HTTP_PORT;

  const fresh = (): Buffer | undefined => {
    const latest = feed.latestFrame();
    return latest && now() - latest.at <= STALE_FRAME_MS ? latest.jpeg : undefined;
  };

  /** Writes one multipart part, or skips it while the viewer is backed up. */
  const sendPart = (viewer: Viewer, jpeg: Buffer): boolean => {
    const { res } = viewer;
    if (res.destroyed || res.writableEnded) return false;
    if (res.writableLength > maxQueued) {
      // Backed up: this viewer misses the frame; nothing more is queued for it.
      dropped++;
      return false;
    }
    res.cork();
    res.write(`--${BOUNDARY}\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.length}\r\n\r\n`);
    res.write(jpeg);
    res.write('\r\n');
    res.uncork();
    return true;
  };

  const sendPlaceholder = (viewer: Viewer): void => {
    viewer.placeholderAt = now();
    sendPart(viewer, placeholderJpeg);
  };

  const unsubscribeFrames = feed.subscribeFrames((jpeg) => {
    for (const viewer of viewers) sendPart(viewer, jpeg);
  });

  const ticker = timers.setInterval(() => {
    if (fresh()) return;
    const t = now();
    for (const viewer of viewers) if (t - viewer.placeholderAt >= PLACEHOLDER_INTERVAL_MS - 50) sendPlaceholder(viewer);
  }, Math.min(PLACEHOLDER_INTERVAL_MS, 250));

  const plain = (res: ServerResponse, status: number, text: string, extra: Record<string, string> = {}): void => {
    res.writeHead(status, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff', ...extra });
    res.end(`${text}\n`);
  };

  const serveStream = (req: IncomingMessage, res: ServerResponse): void => {
    if (viewers.size >= maxViewers) return plain(res, 503, `At most ${maxViewers} viewers at once.`, { 'Retry-After': '5' });
    res.writeHead(200, {
      'Content-Type': `multipart/x-mixed-replace; boundary=${BOUNDARY}`,
      'Cache-Control': 'no-store, no-cache, must-revalidate',
      Pragma: 'no-cache',
      Connection: 'close',
      'X-Content-Type-Options': 'nosniff',
    });
    if (req.method === 'HEAD') return void res.end();
    res.socket?.setNoDelay(true);
    const release = feed.addLocalConsumer('viewer');
    const viewer: Viewer = {
      res,
      placeholderAt: Number.NEGATIVE_INFINITY,
      release: () => {
        if (!viewers.delete(viewer)) return;
        release();
      },
    };
    viewers.add(viewer);
    res.on('close', viewer.release);
    res.on('error', viewer.release);
    // Show something right away: the latest frame if there is fresh video, else the placeholder.
    const first = fresh();
    if (first) sendPart(viewer, first);
    else sendPlaceholder(viewer);
  };

  const server: Server = createServer((req, res) => {
    if (!isLoopbackHost(req.headers.host, boundPort)) return plain(res, 403, 'Forbidden.');
    if (req.method !== 'GET' && req.method !== 'HEAD') return plain(res, 405, 'Method not allowed.', { Allow: 'GET, HEAD' });
    const path = (req.url ?? '/').split('?')[0];
    if (path === STREAM_PATH) return serveStream(req, res);
    if (path === PAGE_PATH || path === `${PAGE_PATH}/`) {
      const page = webcamPageHtml(boundPort);
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Content-Security-Policy': page.csp,
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
        'Referrer-Policy': 'no-referrer',
      });
      return void res.end(req.method === 'HEAD' ? undefined : page.html);
    }
    plain(res, 404, 'Not found.');
  });
  server.on('clientError', (_error, socket) => socket.destroy());

  try {
    await new Promise<void>((resolve, reject) => {
      server.once('error', reject);
      server.listen({ port: boundPort, host: WEBCAM_HTTP_HOST, exclusive: true }, () => {
        server.off('error', reject);
        resolve();
      });
    });
  } catch (error) {
    timers.clearInterval(ticker);
    unsubscribeFrames();
    throw error;
  }
  boundPort = (server.address() as AddressInfo).port;
  const base = `http://${WEBCAM_HTTP_HOST}:${boundPort}`;
  logger.info(`Webcam: local stream for OBS at ${base}${PAGE_PATH} (loopback only).`);

  let closing: Promise<void> | undefined;
  return {
    port: boundPort,
    pageUrl: `${base}${PAGE_PATH}`,
    streamUrl: `${base}${STREAM_PATH}`,
    viewers: () => viewers.size,
    droppedFrames: () => dropped,
    close() {
      closing ??= new Promise<void>((resolve) => {
        timers.clearInterval(ticker);
        unsubscribeFrames();
        for (const viewer of [...viewers]) {
          viewer.release();
          viewer.res.destroy();
        }
        server.close(() => resolve());
        server.closeAllConnections();
      });
      return closing;
    },
  };
}
