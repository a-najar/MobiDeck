// v1.6: turns what the user picked or dropped (files and folders) into the list of files to send.
// A folder becomes many files with relative paths ("Photos/2024/a.jpg"). Symlinks are skipped
// (never followed), so a folder can't pull in files from elsewhere; unreadable entries are skipped
// with a warning; OS litter (.DS_Store, Thumbs.db, desktop.ini) is left out.

import { basename, join } from 'node:path';
import type { RelayFs } from './deps.ts';
import { pathProblem } from './paths.ts';
import { MAX_TRANSFER_BYTES, MAX_TRANSFER_FILES } from './wire.ts';

export interface CollectedFile {
  localPath: string;
  /** Wire path, `/`-separated, already checked with the path rules. */
  path: string;
  size: number;
}

export type CollectResult =
  | { ok: true; files: CollectedFile[]; total: number; warnings: string[] }
  | { ok: false; message: string; warnings: string[] };

const LITTER = new Set(['.ds_store', 'thumbs.db', 'desktop.ini']);
const MAX_DEPTH = 32;

export async function collectFiles(fs: RelayFs, picked: readonly string[]): Promise<CollectResult> {
  const files: CollectedFile[] = [];
  const warnings: string[] = [];
  const seen = new Set<string>();
  let total = 0;
  let tooMany = false;

  const add = (localPath: string, wirePath: string, size: number): void => {
    const problem = pathProblem(wirePath);
    if (problem) {
      warnings.push(`Skipped "${wirePath.slice(0, 80)}": ${problem}.`);
      return;
    }
    const key = wirePath.normalize('NFC').toLowerCase();
    if (seen.has(key)) {
      warnings.push(`Skipped a second "${wirePath.slice(0, 80)}".`);
      return;
    }
    if (files.length >= MAX_TRANSFER_FILES) {
      tooMany = true;
      return;
    }
    seen.add(key);
    files.push({ localPath, path: wirePath, size });
    total += size;
  };

  const walk = async (localPath: string, wirePath: string, depth: number): Promise<void> => {
    if (tooMany) return;
    let info;
    try {
      info = await fs.stat(localPath);
    } catch (error) {
      warnings.push(`Skipped "${wirePath.slice(0, 80)}": ${(error as Error).message}.`);
      return;
    }
    if (!info) {
      warnings.push(`Skipped "${wirePath.slice(0, 80)}": it no longer exists.`);
      return;
    }
    if (info.isSymbolicLink) {
      warnings.push(`Skipped the link "${wirePath.slice(0, 80)}".`);
      return;
    }
    if (info.isFile) {
      if (LITTER.has(basename(localPath).toLowerCase())) return;
      // Readable? Open and close it now, so the transfer doesn't fail half-way.
      try {
        await (await fs.open(localPath, 'r')).close();
      } catch (error) {
        warnings.push(`Skipped "${wirePath.slice(0, 80)}": cannot read it (${(error as NodeJS.ErrnoException).code ?? (error as Error).message}).`);
        return;
      }
      add(localPath, wirePath, info.size);
      return;
    }
    if (!info.isDirectory) {
      warnings.push(`Skipped "${wirePath.slice(0, 80)}": not a regular file.`);
      return;
    }
    if (depth >= MAX_DEPTH) {
      warnings.push(`Skipped "${wirePath.slice(0, 80)}": folders nested too deep.`);
      return;
    }
    let names: string[];
    try {
      names = await fs.readdir(localPath);
    } catch (error) {
      warnings.push(`Skipped the folder "${wirePath.slice(0, 80)}": cannot read it (${(error as NodeJS.ErrnoException).code ?? (error as Error).message}).`);
      return;
    }
    for (const name of names.sort()) await walk(join(localPath, name), `${wirePath}/${name}`, depth + 1);
  };

  for (const path of picked) await walk(path, basename(path), 0);

  if (tooMany) return { ok: false, message: `That is more than ${MAX_TRANSFER_FILES} files. Send fewer at a time.`, warnings };
  if (total > MAX_TRANSFER_BYTES) return { ok: false, message: 'That is more than 2 GB. Send less at a time.', warnings };
  if (files.length === 0) return { ok: false, message: warnings.length > 0 ? 'None of those files can be sent.' : 'Nothing to send.', warnings };
  return { ok: true, files, total, warnings };
}
