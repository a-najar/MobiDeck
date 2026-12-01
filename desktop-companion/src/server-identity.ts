// Stable server identity, advertised over mDNS (TXT id/name) and sent in `welcome` so the
// phone can recognise the same computer across IP changes.

import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { hostname } from 'node:os';
import { join } from 'node:path';
import { ensureDataDir, readJsonFile, writePrivateFile } from './storage.ts';

export interface ServerIdentity {
  serverId: string;
  serverName: string;
}

const MAX_SERVER_NAME = 63; // a DNS-SD instance label is at most 63 bytes

export function defaultServerName(): string {
  const name = (macComputerName() ?? hostname().replace(/\.local\.?$/i, '')).trim();
  return (name || 'MobiDeck computer').slice(0, MAX_SERVER_NAME);
}

// On macOS the hostname is often a generated string; the user-facing name ("Ahmad's MacBook")
// lives in ComputerName.
function macComputerName(): string | undefined {
  if (process.platform !== 'darwin') return undefined;
  try {
    return execFileSync('/usr/sbin/scutil', ['--get', 'ComputerName'], { encoding: 'utf8', timeout: 2000 }).trim() || undefined;
  } catch {
    return undefined;
  }
}

/** Loads <dataDir>/server.json, creating it with a fresh UUID on first run. */
export function loadServerIdentity(dataDir: string): ServerIdentity {
  const path = join(dataDir, 'server.json');
  const data = readJsonFile(path) as Partial<ServerIdentity> | undefined;
  if (data && typeof data.serverId === 'string') {
    // serverName in the file is an optional user override.
    const serverName = typeof data.serverName === 'string' && data.serverName.trim() ? data.serverName.trim().slice(0, MAX_SERVER_NAME) : defaultServerName();
    return { serverId: data.serverId, serverName };
  }
  const identity: ServerIdentity = { serverId: randomUUID(), serverName: defaultServerName() };
  ensureDataDir(dataDir);
  writePrivateFile(path, `${JSON.stringify({ serverId: identity.serverId }, null, 2)}\n`);
  return identity;
}
