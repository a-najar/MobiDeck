// v1.5: the sidebar's "Webcam" card. Shows whether the macOS Camera Extension is connected and
// whether a Mac app wants the camera, the Webcam window and stream viewers (the OBS route), which
// phone streams and the frame rate; opens the "MobiDeck Webcam" window and copies the stream URL.
// Hidden when the camera is off (not macOS). Data comes from `window.mobideckWebcam` (preload.cts).

import type { WebcamApi, WebcamView } from '../webcam-model.ts';

declare global {
  interface Window {
    mobideckWebcam: WebcamApi;
  }
}

function byId<T extends HTMLElement = HTMLElement>(id: string): T {
  const node = document.getElementById(id);
  if (!node) throw new Error(`#${id} missing`);
  return node as T;
}

let messageTimer: ReturnType<typeof setTimeout> | undefined;

function say(text: string): void {
  const message = byId('wc-message');
  message.textContent = text;
  message.hidden = false;
  if (messageTimer !== undefined) clearTimeout(messageTimer);
  messageTimer = setTimeout(() => (message.hidden = true), 4000);
}

function render(view: WebcamView | undefined): void {
  const card = byId('webcam');
  card.hidden = view === undefined;
  if (!view) return;
  const pill = byId('wc-pill');
  pill.textContent = view.pill;
  pill.className = view.tone === 'ok' ? 'pill ok' : 'pill';
  byId('wc-rows').replaceChildren(
    ...view.rows.flatMap((row) => {
      const label = document.createElement('dt');
      label.textContent = row.label;
      const value = document.createElement('dd');
      value.textContent = row.value; // textContent: phone names are user data, never HTML
      return [label, value];
    }),
  );
  byId<HTMLButtonElement>('wc-window').disabled = view.streamUrl === null;
  byId('wc-stream').hidden = view.streamUrl === null;
  const url = byId<HTMLInputElement>('wc-url');
  if (view.streamUrl !== null && url.value !== view.streamUrl) url.value = view.streamUrl;
}

export function initWebcam(): void {
  const api = window.mobideckWebcam;
  api.onChange(render);
  void api.get().then(render);
  byId('wc-window').addEventListener('click', () => {
    void api.openWindow().then((result) => {
      if (!result.ok) say(result.message);
    });
  });
  byId('wc-copy').addEventListener('click', () => {
    void api.copyUrl().then((copied) => say(copied ? 'Copied the stream URL.' : 'The local stream is not running.'));
  });
  byId('wc-url').addEventListener('focus', (event) => (event.target as HTMLInputElement).select());
}
