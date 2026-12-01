// Private on-disk state under the data dir (default ~/.mobideck). The dir is 0700 and every
// file 0600 because devices.json holds token hashes and profile.json may hold shell commands.

import { chmodSync, existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';

export const DIR_MODE = 0o700;
export const FILE_MODE = 0o600;

export function defaultDataDir(): string {
  return process.env['MOBIDECK_HOME'] ?? join(homedir(), '.mobideck');
}

export function ensureDataDir(dir: string): void {
  mkdirSync(dir, { recursive: true, mode: DIR_MODE });
  // mkdir's mode is masked by umask and ignored for an existing dir; enforce it explicitly.
  chmodSync(dir, DIR_MODE);
}

/** Atomic write (temp file + rename) so a crash never leaves half a JSON file behind. */
export function writePrivateFile(path: string, contents: string): void {
  const tmp = `${path}.${process.pid}.tmp`;
  writeFileSync(tmp, contents, { mode: FILE_MODE });
  chmodSync(tmp, FILE_MODE);
  renameSync(tmp, path);
}

export function readJsonFile(path: string): unknown {
  if (!existsSync(path)) return undefined;
  return JSON.parse(readFileSync(path, 'utf8'));
}
