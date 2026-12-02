// mDNS / DNS-SD advertisement: _mobideck._tcp with TXT v, id, name (PROTOCOL.md).

import { Bonjour, type ServiceConfig } from 'bonjour-service';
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

/**
 * The host name our SRV record points at, and the only name we publish A/AAAA records for.
 *
 * It must NOT be the computer's own name. bonjour-service defaults to `os.hostname()`, so it
 * answered for e.g. `Ahmads-MacBook-Pro.local` alongside the OS's own responder (mDNSResponder
 * on macOS, the DNS client on Windows) with a different address set. macOS treats that as a
 * name conflict and renames the Mac (`…-2.local`, `…-3.local`, …) on every start; on Windows
 * `os.hostname()` has no `.local` at all, so phones could never resolve the SRV target. A name
 * of our own, stable per server, avoids both.
 */
export function mdnsHostName(serverId: string): string {
  const label = serverId.toLowerCase().replace(/[^a-z0-9]/g, '').slice(0, 12) || 'computer';
  return `mobideck-${label}.local`;
}

/** What bonjour-service publishes for one attempt: the record set phones resolve. */
export function serviceConfig(identity: ServerIdentity, port: number, attempt: number): ServiceConfig {
  return {
    name: instanceName(identity.serverName, attempt),
    type: SERVICE_TYPE,
    protocol: 'tcp',
    host: mdnsHostName(identity.serverId),
    port,
    txt: { v: '1', id: identity.serverId, name: identity.serverName },
  };
}

/**
 * A readable reason for an mDNS send failure. EHOSTUNREACH / EPERM on the multicast group is how
 * macOS's Local Network privacy blocks an app that has not been allowed (yet): every packet is
 * refused, so nothing is advertised, while connecting by IP still works.
 */
export function describeAdvertiseError(error: Error, platform: NodeJS.Platform): string {
  const code = (error as NodeJS.ErrnoException).code;
  if (platform === 'darwin' && (code === 'EHOSTUNREACH' || code === 'EPERM')) {
    return 'macOS is blocking MobiDeck from the local network, so phones cannot find this computer. Allow MobiDeck in System Settings > Privacy & Security > Local Network';
  }
  return error.message;
}

/**
 * Reports each distinct reason once. bonjour-service retries every announcement and answers
 * every query, so one blocked network otherwise logs the same failure dozens of times.
 */
export function reportOncePerReason(report: (reason: string) => void): (reason: string) => void {
  const seen = new Set<string>();
  return (reason) => {
    if (seen.has(reason)) return;
    seen.add(reason);
    report(reason);
  };
}

export function advertise(
  identity: ServerIdentity,
  port: number,
  onError: (error: Error) => void,
  platform: NodeJS.Platform = process.platform,
): { stop(): Promise<void> } {
  const report = reportOncePerReason((reason) => onError(new Error(reason)));
  const fail = (error: Error): void => report(describeAdvertiseError(error, platform));
  const bonjour = new Bonjour({}, fail);
  let stopped = false;
  let timer: NodeJS.Timeout | undefined;

  const publish = (attempt: number): void => {
    const service = bonjour.publish(serviceConfig(identity, port, attempt));
    service.on('error', fail);
    service.once('up', () => clearTimeout(timer));
    timer = setTimeout(() => {
      if (stopped) return;
      if (attempt < MAX_NAME_ATTEMPTS) publish(attempt + 1);
      else fail(new Error(`no free mDNS name after ${MAX_NAME_ATTEMPTS} attempts`));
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
