import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { buildPairingUri, parsePairingUri } from './pairing-uri.ts';

const ID = 'b1d0c0de-0000-4000-8000-000000000001';
const link = { hosts: ['192.168.1.20', 'studio-mac.local'], port: 7710, serverId: ID, serverName: "Ahmad's Mac & Co", code: '012345' };

describe('pairing link (v1.4)', () => {
  it('round-trips, keeping host order and decoding the name', () => {
    const uri = buildPairingUri(link);
    assert.ok(uri.startsWith('mobideck://pair?v=1&host=192.168.1.20&host=studio-mac.local&port=7710&'));
    assert.ok(!uri.includes('+'), uri);
    assert.deepEqual(parsePairingUri(uri), link);
  });

  it('matches the PROTOCOL.md example shape', () => {
    assert.deepEqual(parsePairingUri(`mobideck://pair?v=1&host=10.0.0.5&port=7710&id=${ID}&name=My%20Mac&code=123456&future=1`), {
      hosts: ['10.0.0.5'],
      port: 7710,
      serverId: ID,
      serverName: 'My Mac',
      code: '123456',
    });
  });

  it('rejects the whole link when anything is off', () => {
    const ok = `v=1&host=10.0.0.5&port=7710&id=${ID}&name=Mac&code=123456`;
    const bad = [
      `mobideck://evil?${ok}`,
      `https://pair?${ok}`,
      `mobideck://pair?${ok.replace('v=1', 'v=2')}`,
      `mobideck://pair?${ok.replace('host=10.0.0.5', 'host=999.0.0.1')}`,
      `mobideck://pair?${ok.replace('host=10.0.0.5', 'host=a%20b')}`,
      `mobideck://pair?${ok.replace('host=10.0.0.5&', '')}`,
      `mobideck://pair?${ok}&host=a&host=b&host=c&host=d`,
      `mobideck://pair?${ok.replace('port=7710', 'port=0')}`,
      `mobideck://pair?${ok.replace('port=7710', 'port=65536')}`,
      `mobideck://pair?${ok.replace('port=7710', 'port=77a')}`,
      `mobideck://pair?${ok.replace(ID, 'not-a-uuid')}`,
      `mobideck://pair?${ok.replace('name=Mac', 'name=')}`,
      `mobideck://pair?${ok.replace('name=Mac', `name=${'x'.repeat(65)}`)}`,
      `mobideck://pair?${ok.replace('name=Mac', 'name=a%0Ab')}`,
      `mobideck://pair?${ok.replace('code=123456', 'code=12345')}`,
      `mobideck://pair?${ok.replace('code=123456', 'code=１２３４５６')}`,
      `mobideck://pair?${ok}&code=654321`,
    ];
    for (const uri of bad) assert.equal(parsePairingUri(uri), undefined, uri);
  });
});
