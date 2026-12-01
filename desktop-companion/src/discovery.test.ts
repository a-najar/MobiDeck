import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { instanceName } from './discovery.ts';

// The conflict/retry path itself needs a real multicast network, so it is verified manually
// (start two companions; `dns-sd -B _mobideck._tcp` must list "Name" and "Name (2)").
describe('mDNS instance names', () => {
  it('keeps the plain name first, then numbers retries', () => {
    assert.equal(instanceName('Studio Mac', 1), 'Studio Mac');
    assert.equal(instanceName('Studio Mac', 2), 'Studio Mac (2)');
  });
});
