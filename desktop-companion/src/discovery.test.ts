import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { hostname } from 'node:os';
import type { NetworkInterfaceInfo } from 'node:os';
import {
  advertisedIPv4Addresses,
  describeAdvertiseError,
  instanceName,
  mdnsHostName,
  probeMulticast,
  reportOncePerReason,
  serviceConfig,
  withAddressRecords,
  type MulticastSender,
} from './discovery.ts';

// The conflict/retry path itself needs a real multicast network, so it is verified manually
// (start two companions; `dns-sd -B _mobideck._tcp` must list "Name" and "Name (2)").
describe('mDNS instance names', () => {
  it('keeps the plain name first, then numbers retries', () => {
    assert.equal(instanceName('Studio Mac', 1), 'Studio Mac');
    assert.equal(instanceName('Studio Mac', 2), 'Studio Mac (2)');
  });
});

describe('mDNS host name', () => {
  it('is a .local name of our own, derived from the server id', () => {
    assert.equal(mdnsHostName('3F2A9C10-77B4-4E8E-9D1A-0123456789AB'), 'mobideck-3f2a9c1077b4.local');
  });

  it('falls back to a fixed label when the id has nothing usable', () => {
    assert.equal(mdnsHostName('***'), 'mobideck-computer.local');
  });
});

describe('advertised service', () => {
  const identity = { serverId: 'srv-1', serverName: 'Studio Mac' };

  // Phones (shared/core DiscoveredDesktops) browse _mobideck._tcp and read TXT `name` + `id`.
  it('is _mobideck._tcp with the TXT keys phones read', () => {
    const config = serviceConfig(identity, 7710, 1);
    assert.equal(config.type, 'mobideck');
    assert.equal(config.protocol, 'tcp');
    assert.equal(config.port, 7710);
    assert.equal(config.name, 'Studio Mac');
    assert.deepEqual(config.txt, { v: '1', id: 'srv-1', name: 'Studio Mac' });
  });

  // Publishing A records for the computer's own name made macOS rename the Mac on a conflict.
  it('never claims the computer\'s own host name', () => {
    const config = serviceConfig(identity, 7710, 1);
    assert.equal(config.host, 'mobideck-srv1.local');
    assert.notEqual(config.host, hostname());
  });

  it('keeps the TXT name unsuffixed on a retry', () => {
    const config = serviceConfig(identity, 7710, 3);
    assert.equal(config.name, 'Studio Mac (3)');
    assert.deepEqual(config.txt, { v: '1', id: 'srv-1', name: 'Studio Mac' });
  });
});

describe('advertise errors', () => {
  const sendError = (code: string): Error => Object.assign(new Error(`send ${code} 224.0.0.251:5353`), { code });

  it('explains macOS Local Network privacy for a refused multicast send', () => {
    const reason = describeAdvertiseError(sendError('EHOSTUNREACH'), 'darwin');
    assert.match(reason, /Privacy & Security > Local Network/);
    assert.match(describeAdvertiseError(sendError('EPERM'), 'darwin'), /Local Network/);
  });

  it('passes other errors through', () => {
    assert.equal(describeAdvertiseError(sendError('EHOSTUNREACH'), 'win32'), 'send EHOSTUNREACH 224.0.0.251:5353');
    assert.equal(describeAdvertiseError(new Error('boom'), 'darwin'), 'boom');
  });

  it('reports each reason once', () => {
    const reported: string[] = [];
    const report = reportOncePerReason((reason) => reported.push(reason));
    report('blocked');
    report('blocked');
    report('other');
    report('blocked');
    assert.deepEqual(reported, ['blocked', 'other']);
  });
});

describe('advertised addresses', () => {
  const v4 = (address: string, mac = 'aa:bb:cc:dd:ee:ff', internal = false): NetworkInterfaceInfo => ({
    address, netmask: '255.255.255.0', family: 'IPv4', mac, internal, cidr: `${address}/24`,
  });
  const v6 = (address: string): NetworkInterfaceInfo => ({
    address, netmask: 'ffff:ffff:ffff:ffff::', family: 'IPv6', mac: 'aa:bb:cc:dd:ee:ff', internal: false, cidr: `${address}/64`, scopeid: 4,
  });

  // Android resolves to the first IPv4 only: a WSL adapter listed first made connect time out.
  it('drops hypervisor, container and tunnel adapters, keeping the Wi-Fi / Ethernet address', () => {
    const addresses = advertisedIPv4Addresses({
      'vEthernet (WSL)': [v4('172.28.160.1')],
      'VirtualBox Host-Only Network': [v4('192.168.56.1')],
      docker0: [v4('172.17.0.1')],
      bridge100: [v4('192.168.64.1')],
      utun3: [v4('100.101.102.103')],
      'Wi-Fi': [v4('192.168.1.20'), v6('fe80::1')],
      lo0: [v4('127.0.0.1', '00:00:00:00:00:00', true)],
    });
    assert.deepEqual(addresses, ['192.168.1.20']);
  });

  it('drops link-local addresses', () => {
    assert.deepEqual(advertisedIPv4Addresses({ en5: [v4('169.254.10.2')], en0: [v4('10.0.0.5')] }), ['10.0.0.5']);
  });

  it('keeps every candidate rather than going silent when only odd adapters exist', () => {
    assert.deepEqual(advertisedIPv4Addresses({ 'vEthernet (Default Switch)': [v4('172.20.0.1')] }), ['172.20.0.1']);
  });

  it('turns IPv6 off for the service', () => {
    assert.equal(serviceConfig({ serverId: 'srv-1', serverName: 'Mac' }, 7710, 1).disableIPv6, true);
  });

  it('replaces the address records and keeps the service records', () => {
    const records = withAddressRecords(
      [
        { name: '_mobideck._tcp.local', type: 'PTR', ttl: 28800, data: 'Mac._mobideck._tcp.local' },
        { name: 'Mac._mobideck._tcp.local', type: 'SRV', ttl: 120, data: { port: 7710, target: 'mobideck-srv1.local' } },
        { name: 'mobideck-srv1.local', type: 'A', ttl: 120, data: '172.28.160.1' },
        { name: 'mobideck-srv1.local', type: 'AAAA', ttl: 120, data: 'fe80::1' },
      ],
      'mobideck-srv1.local',
      ['192.168.1.20'],
    );
    assert.deepEqual(records.map((r) => r.type), ['PTR', 'SRV', 'A']);
    assert.deepEqual(records[2], { name: 'mobideck-srv1.local', type: 'A', ttl: 120, data: '192.168.1.20' });
  });
});

describe('start-up multicast probe', () => {
  const fakeMdns = (sendError?: Error) => {
    const warnings: ((error: Error) => void)[] = [];
    const queries: string[] = [];
    const mdns: MulticastSender = {
      query: (q, callback) => {
        queries.push(q.questions[0]!.name);
        callback(sendError);
      },
      on: (_event, listener) => warnings.push(listener),
    };
    return { mdns, warnings, queries };
  };

  // bonjour-service drops probe/announce send errors, so a blocked Mac logged nothing until queried.
  it('reports a refused send at start-up, before any phone browses', () => {
    const blocked = Object.assign(new Error('send EHOSTUNREACH 224.0.0.251:5353'), { code: 'EHOSTUNREACH' });
    const { mdns, queries } = fakeMdns(blocked);
    const failures: Error[] = [];
    probeMulticast(mdns, (e) => failures.push(e));
    assert.deepEqual(queries, ['_mobideck._tcp.local']);
    assert.equal(failures.length, 1);
    assert.match(describeAdvertiseError(failures[0]!, 'darwin'), /Local Network/);
  });

  it('stays quiet when the send works, and forwards socket errors but not bad packets', () => {
    const { mdns, warnings } = fakeMdns();
    const failures: Error[] = [];
    probeMulticast(mdns, (e) => failures.push(e));
    assert.equal(failures.length, 0);
    warnings[0]!(new RangeError('Cannot decode name (bad label)'));
    assert.equal(failures.length, 0);
    warnings[0]!(Object.assign(new Error('send EHOSTUNREACH'), { code: 'EHOSTUNREACH' }));
    assert.equal(failures.length, 1);
  });
});
