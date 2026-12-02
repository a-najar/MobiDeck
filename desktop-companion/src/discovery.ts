// mDNS / DNS-SD advertisement: _mobideck._tcp with TXT v, id, name (PROTOCOL.md).

import { networkInterfaces, type NetworkInterfaceInfo } from 'node:os';
import { Bonjour, type Service, type ServiceConfig } from 'bonjour-service';
import type { ServerIdentity } from './server-identity.ts';

type ServiceRecord = ReturnType<Service['records']>[number];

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
    // Both phones connect over IPv4 only; scope-less fe80:: answers only confuse resolvers.
    disableIPv6: true,
  };
}

/**
 * Adapters a phone on the Wi-Fi can't reach: hypervisor / container bridges (WSL and Hyper-V
 * `vEthernet`, VirtualBox, VMware, Docker, libvirt, UTM/Parallels/Internet Sharing `bridge*`) and
 * tunnels / Apple peer links (VPNs, Tailscale, ZeroTier, AWDL). Matched on the interface name.
 */
const UNREACHABLE_ADAPTER =
  /^(vethernet|virtualbox|vboxnet|vmware|vmnet|docker|br-|veth|virbr|bridge|utun|tun|tap|wg|tailscale|zt|awdl|llw|anpi|ipsec|ppp)/i;

/**
 * The IPv4 addresses to answer with for our host name. bonjour-service would publish every
 * non-loopback address in `os.networkInterfaces()` order, and Android resolves to just one of them
 * (the first IPv4): a WSL `vEthernet` 172.x address listed first made the computer show under
 * "Nearby computers" but time out on connect. Link-local (169.254.x) is dropped too. If filtering
 * leaves nothing (unusual adapter names), every candidate is kept rather than going silent.
 */
export function advertisedIPv4Addresses(
  interfaces: NodeJS.Dict<NetworkInterfaceInfo[]> = networkInterfaces(),
): string[] {
  const candidates = Object.entries(interfaces).flatMap(([name, addrs]) =>
    (addrs ?? [])
      .filter((a) => a.family === 'IPv4' && !a.internal && a.mac !== '00:00:00:00:00:00')
      .map((a) => ({ name, address: a.address })),
  );
  const reachable = candidates.filter(
    ({ name, address }) => !UNREACHABLE_ADAPTER.test(name) && !address.startsWith('169.254.'),
  );
  return (reachable.length > 0 ? reachable : candidates).map(({ address }) => address);
}

/** [records] with its A/AAAA records replaced by one A record per [addresses] for [host]. */
export function withAddressRecords(records: ServiceRecord[], host: string, addresses: string[]): ServiceRecord[] {
  return [
    ...records.filter((r) => r.type !== 'A' && r.type !== 'AAAA'),
    ...addresses.map((address): ServiceRecord => ({ name: host, type: 'A', ttl: 120, data: address })),
  ];
}

/** The part of multicast-dns the start-up probe needs. */
export interface MulticastSender {
  query(question: { questions: { name: string; type: string }[] }, callback: (error?: Error | null) => void): void;
  on(event: 'warning', listener: (error: Error) => void): void;
}

/**
 * Sends one query for our own service type right away, so a refused multicast send is reported at
 * start-up. bonjour-service ignores send errors of its probes and announcements (and still emits
 * 'up'), so without this macOS Local Network blocking surfaced only once some host queried us.
 */
export function probeMulticast(mdns: MulticastSender, fail: (error: Error) => void): void {
  // Socket errors carry an errno code; undecodable packets from other hosts (no code) are not ours to report.
  mdns.on('warning', (error) => {
    if ((error as NodeJS.ErrnoException).code) fail(error);
  });
  mdns.query({ questions: [{ name: `_${SERVICE_TYPE}._tcp.local`, type: 'PTR' }] }, (error) => {
    if (error) fail(error);
  });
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
  // `server` is private in bonjour-service's typings but is its multicast-dns wrapper at runtime.
  const mdns = (bonjour as unknown as { server?: { mdns?: MulticastSender } }).server?.mdns;
  if (mdns) probeMulticast(mdns, fail);
  let stopped = false;
  let timer: NodeJS.Timeout | undefined;

  const publish = (attempt: number): void => {
    const config = serviceConfig(identity, port, attempt);
    const host = mdnsHostName(identity.serverId);
    const service = bonjour.publish(config);
    // Probing waits up to 250 ms before the first packet and records() is read at announce time,
    // so replacing it here, right after publish(), applies to every packet the service sends.
    const allRecords = service.records.bind(service);
    service.records = () => withAddressRecords(allRecords(), host, advertisedIPv4Addresses());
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
