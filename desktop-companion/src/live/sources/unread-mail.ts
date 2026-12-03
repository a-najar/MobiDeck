// Unread mail count, asked of the mail app ONLY while it is already running (never launched).
// macOS: Mail or Microsoft Outlook through JXA (inbox unread count). Windows: classic Outlook
// through its running COM object (UNTESTED on a real PC). Anything else: not available.

import type { Platform } from '../../actions/types.ts';
import type { KeyStateUpdate } from '../../keystate/hub.ts';
import type { OutputRunner } from '../process.ts';
import { jxa, powershell } from '../process.ts';

/** Reads the count for `app` (the key's `live.app`). undefined = app not running / unreadable. */
export type UnreadMailReader = (app: string | undefined) => Promise<number | undefined>;

/** Config names we know how to ask, mapped to the application name (macOS). */
const MAC_MAIL_APPS: Readonly<Record<string, string>> = {
  mail: 'Mail',
  'apple mail': 'Mail',
  outlook: 'Microsoft Outlook',
  'microsoft outlook': 'Microsoft Outlook',
};

export function macMailApp(app: string | undefined): string | undefined {
  return MAC_MAIL_APPS[(app ?? 'Mail').trim().toLowerCase()];
}

// The app name comes from the env (and from the table above), never from script source.
export const MAC_UNREAD_JXA = `function run() {
  var name = ObjC.unwrap($.NSProcessInfo.processInfo.environment.objectForKey('MD_APP'));
  var app;
  try { app = Application(name); if (!app.running()) return ''; } catch (e) { return ''; }
  return String(app.inbox.unreadCount());
}`;

export const WINDOWS_OUTLOOK_UNREAD =
  "try { $o = [Runtime.InteropServices.Marshal]::GetActiveObject('Outlook.Application') } catch { exit 0 }; " +
  '$o.Session.GetDefaultFolder(6).UnReadItemCount';

/** Parses a bare non-negative integer. Pure. */
export function parseCount(text: string): number | undefined {
  const t = text.trim();
  return /^\d{1,7}$/.test(t) ? Number(t) : undefined;
}

export function systemUnreadMail(platform: Platform, run: OutputRunner): UnreadMailReader | undefined {
  if (platform === 'mac') {
    return async (app) => {
      const name = macMailApp(app);
      if (!name) return undefined;
      const out = await run(jxa(MAC_UNREAD_JXA, { MD_APP: name }));
      return out.code === 0 ? parseCount(out.stdout) : undefined;
    };
  }
  if (platform === 'windows') {
    return async (app) => {
      if (app !== undefined && !/^(microsoft )?outlook$/i.test(app.trim())) return undefined;
      const out = await run(powershell(WINDOWS_OUTLOOK_UNREAD));
      return out.code === 0 ? parseCount(out.stdout) : undefined;
    };
  }
  return undefined;
}

export function unreadMailOverride(id: string, count: number | undefined, available: boolean): KeyStateUpdate {
  if (!available) return { id, caption: 'Not available' };
  if (count === undefined) return { id, caption: 'Not running' };
  return { id, caption: count === 0 ? 'No unread' : `${count} unread`, badge: count };
}
