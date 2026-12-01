// mDNS / DNS-SD advertisement: _mobideck._tcp with TXT v, id, name (PROTOCOL.md).

import { Bonjour } from 'bonjour-service';
import type { ServerIdentity } from './server-identity.ts';

export const SERVICE_TYPE = 'mobideck'; // bonjour-service adds the leading underscore and ._tcp

// A quick restart collides with our own previous announcement (the network caches it for a
// while), as does a second companion on the same machine. Standard mDNS practice is to pick a
// new instance name rather than give up. Phones show TXT `name` and key tokens by TXT `id`,
// so the suffix on the instance name is invisible to them.
//
// bonjour-service does NOT emit 'error' on a conflict: it console.logs an Error and silently
// stops the service. The only reliable signal is the absence of 'up' (emitted after a
// successful probe + announce, which takes ~1 s), so we time out and try the next name.
const MAX_NAME_ATTEMPTS = 10;
const ANNOUNCE_TIMEOUT_MS = 3_000;

export function instanceName(base: string, attempt: number): string {
  return attempt === 1 ? base : `${base} (${attempt})`;
}

export function advertise(identity: ServerIdentity, port: number, onError: (error: Error) => void): { stop(): Promise<void> } {
  const bonjour = new Bonjour({}, onError);
  let stopped = false;
  let timer: NodeJS.Timeout | undefined;

  const publish = (attempt: number): void => {
    const service = bonjour.publish({
      name: instanceName(identity.serverName, attempt),
      type: SERVICE_TYPE,
      protocol: 'tcp',
      port,
      txt: { v: '1', id: identity.serverId, name: identity.serverName },
    });
    service.on('error', onError);
    service.once('up', () => clearTimeout(timer));
    timer = setTimeout(() => {
      if (stopped) return;
      if (attempt < MAX_NAME_ATTEMPTS) publish(attempt + 1);
      else onError(new Error(`no free mDNS name after ${MAX_NAME_ATTEMPTS} attempts`));
    }, ANNOUNCE_TIMEOUT_MS);
  };
  publish(1);

  return {
    stop: () =>
      new Promise((resolve) => {
        stopped = true;
        clearTimeout(timer);
        bonjour.unpublishAll(() => {
          bonjour.destroy();
          resolve();
        });
      }),
  };
}
