// Golden protocol fixtures shared with the Kotlin implementation (MobiDeck/protocol/fixtures,
// checked there by :shared:protocol GoldenFixturesTest). This companion is the reference: when the
// two disagree, Kotlin is fixed, not this file.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';
import {
  CAMERA_FACINGS,
  ErrorCodes,
  PROTOCOL_VERSION,
  SERVER_FEATURES,
  clampResultMessage,
  normaliseKeyState,
  parseClientMessage,
} from './protocol.ts';
import type { WireKeyState } from './protocol.ts';
import { buildPairingUri, parsePairingUri } from './profiles/pairing-uri.ts';
import type { PairingLink } from './profiles/pairing-uri.ts';

const FIXTURES = fileURLToPath(new URL('../../protocol/fixtures/', import.meta.url));

function load(dir: string): Map<string, Record<string, unknown>> {
  const out = new Map<string, Record<string, unknown>>();
  for (const file of readdirSync(join(FIXTURES, dir)).filter((f) => f.endsWith('.json')).sort()) {
    out.set(file, JSON.parse(readFileSync(join(FIXTURES, dir, file), 'utf8')) as Record<string, unknown>);
  }
  assert.ok(out.size > 0, `no fixtures in ${dir}`);
  return out;
}

const client = load('client-to-server');
const server = load('server-to-client');
const pairing = load('pairing-link');

describe('golden fixtures: client -> server', () => {
  for (const [file, message] of client) {
    it(`${file} parses to itself`, () => {
      const result = parseClientMessage(JSON.stringify(message));
      assert.deepEqual(result, { ok: true, message });
    });
  }

  it('covers every non-relay client message type', () => {
    const types = new Set([...client.values()].map((m) => m['type']));
    assert.deepEqual(
      [...types].sort(),
      ['cameraStatus', 'click', 'getImage', 'hello', 'pair', 'pointer', 'press', 'scroll', 'selectProfile', 'slide', 'typeKey', 'typeText'],
    );
  });
});

/** What the reference server would put on the wire for this message (its normalisations applied). */
function asServerSends(message: Record<string, unknown>): Record<string, unknown> {
  switch (message['type']) {
    case 'keyState':
      return { ...message, keys: (message['keys'] as WireKeyState[]).map(normaliseKeyState) };
    case 'pressResult':
      return typeof message['message'] === 'string' ? { ...message, message: clampResultMessage(message['message']) } : message;
    default:
      return message;
  }
}

describe('golden fixtures: server -> client', () => {
  for (const [file, message] of server) {
    it(`${file} is in the reference server's canonical form`, () => {
      assert.deepEqual(JSON.parse(JSON.stringify(message)), message);
      assert.deepEqual(asServerSends(message), message);
      switch (message['type']) {
        case 'welcome':
          assert.equal(message['v'], PROTOCOL_VERSION);
          assert.ok(Array.isArray(message['features']));
          for (const feature of message['features'] as unknown[]) assert.ok((SERVER_FEATURES as readonly unknown[]).includes(feature), String(feature));
          break;
        case 'features':
          for (const feature of message['features'] as unknown[]) assert.ok((SERVER_FEATURES as readonly unknown[]).includes(feature), String(feature));
          break;
        case 'error':
          assert.ok(Object.values(ErrorCodes).includes(message['code'] as never), String(message['code']));
          assert.equal(typeof message['message'], 'string');
          break;
        case 'image':
          assert.equal(message['mime'], 'image/png');
          break;
        case 'strip':
          for (const field of ['app', 'escape', 'items', 'controls', 'functionKeys']) assert.ok(field in message, `strip.${field} is always sent`);
          break;
        case 'showPage':
          assert.equal(message['reason'], 'app');
          break;
        case 'keyState':
          if ('replace' in message) assert.equal(message['replace'], true, 'replace is only sent when true');
          break;
        default:
          break;
      }
    });
  }

  it('covers every non-relay server message type', () => {
    const types = new Set([...server.values()].map((m) => m['type']));
    assert.deepEqual(
      [...types].sort(),
      ['cameraDemand', 'error', 'features', 'image', 'keyState', 'layout', 'pressResult', 'profiles', 'showPage', 'sliderValue', 'strip', 'welcome'],
    );
  });

  it('uses only known camera facings in client fixtures', () => {
    for (const message of client.values()) {
      if (message['type'] === 'cameraStatus') assert.ok((CAMERA_FACINGS as readonly unknown[]).includes(message['facing']));
    }
  });
});

describe('golden fixtures: pairing link', () => {
  for (const [file, fixture] of pairing) {
    it(`${file} builds and parses identically`, () => {
      const link = fixture['link'] as PairingLink;
      const uri = fixture['uri'] as string;
      assert.equal(buildPairingUri(link), uri);
      assert.deepEqual(parsePairingUri(uri), link);
    });
  }
});
