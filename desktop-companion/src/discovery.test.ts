import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { hostname } from 'node:os';
import { describeAdvertiseError, instanceName, mdnsHostName, reportOncePerReason, serviceConfig } from './discovery.ts';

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
