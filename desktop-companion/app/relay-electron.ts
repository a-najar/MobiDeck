// v1.6 relay OS edges for the desktop app: Electron's clipboard (text and PNG images) and system
// notifications. Notifications never carry clipboard text or file contents (see receiver.ts).
//
// Electron 45's main-process clipboard is the asynchronous, W3C-shaped one (readText / read /
// writeText / write with ClipboardItem); there is no readImage/writeImage any more, so images go
// through `read()` / `write()` as "image/png" items.

import { ClipboardItem, Notification, clipboard } from 'electron';
import type { ClipContent, Notify, RelayClipboard } from '../src/relay/deps.ts';

const PNG = 'image/png';

/** Text if there is any, else an image as PNG, else empty. */
export const electronRelayClipboard: RelayClipboard = {
  async read(): Promise<ClipContent> {
    const text = await clipboard.readText();
    if (text.length > 0) return { kind: 'text', text };
    for (const item of await clipboard.read()) {
      if (!item.types.includes(PNG)) continue;
      const blob = await item.getType(PNG);
      if (blob instanceof Blob) return { kind: 'image', png: Buffer.from(await blob.arrayBuffer()) };
    }
    return { kind: 'empty' };
  },
  async writeText(text) {
    await clipboard.writeText(text);
  },
  async writeImage(png) {
    await clipboard.write([new ClipboardItem({ [PNG]: new Blob([new Uint8Array(png)], { type: PNG }) })]);
  },
};

export function electronNotifier(log: (message: string) => void): Notify {
  return (notice) => {
    log(`${notice.title}: ${notice.body}`);
    if (!Notification.isSupported()) return;
    new Notification({ title: notice.title, body: notice.body }).show();
  };
}
