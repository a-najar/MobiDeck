// v1.6 relay: the OS edges the transfer engine needs, as small injectable interfaces, plus the
// real Node implementations. Tests use the real file system in temp dirs (with statfs and the
// clock overridden), fake clipboards and fake notifiers.

import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import * as fsp from 'node:fs/promises';

export interface FileInfo {
  size: number;
  mtimeMs: number;
  isFile: boolean;
  isDirectory: boolean;
  isSymbolicLink: boolean;
}

export interface RelayFileHandle {
  /** Writes all of `data` at `position`. */
  write(data: Uint8Array, position: number): Promise<void>;
  /** Reads up to `length` bytes at `position`; returns fewer only at end of file. */
  read(length: number, position: number): Promise<Buffer>;
  close(): Promise<void>;
}

export interface RelayFs {
  /** lstat: never follows a symlink. undefined when the path doesn't exist. */
  stat(path: string): Promise<FileInfo | undefined>;
  mkdir(path: string): Promise<void>;
  readdir(path: string): Promise<string[]>;
  /** 'r' read, 'a' create-or-open for writing (positioned writes), 'w' create-or-truncate. */
  open(path: string, mode: 'r' | 'a' | 'w'): Promise<RelayFileHandle>;
  truncate(path: string, length: number): Promise<void>;
  rename(from: string, to: string): Promise<void>;
  rm(path: string): Promise<void>;
  readFile(path: string): Promise<Buffer>;
  writeFile(path: string, data: string | Uint8Array): Promise<void>;
  /** Bytes available to this user on the volume holding `path`. */
  freeBytes(path: string): Promise<number>;
  /** SHA-256 (lowercase hex) of a whole file. */
  hashFile(path: string): Promise<string>;
}

export interface Timer {
  cancel(): void;
}
export type SetTimer = (fn: () => void, ms: number) => Timer;

export const realSetTimer: SetTimer = (fn, ms) => {
  const t = setTimeout(fn, ms);
  t.unref?.();
  return { cancel: () => clearTimeout(t) };
};

export const nodeRelayFs: RelayFs = {
  async stat(path) {
    try {
      const s = await fsp.lstat(path);
      return { size: s.size, mtimeMs: s.mtimeMs, isFile: s.isFile(), isDirectory: s.isDirectory(), isSymbolicLink: s.isSymbolicLink() };
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === 'ENOENT' || (error as NodeJS.ErrnoException).code === 'ENOTDIR') return undefined;
      throw error;
    }
  },
  async mkdir(path) {
    await fsp.mkdir(path, { recursive: true });
  },
  readdir: (path) => fsp.readdir(path),
  async open(path, mode) {
    // 'a' must allow positioned writes: O_APPEND would ignore the position on Linux, so open
    // r+ and create the file first when it doesn't exist.
    let handle: fsp.FileHandle;
    if (mode === 'a') {
      try {
        handle = await fsp.open(path, 'r+');
      } catch (error) {
        if ((error as NodeJS.ErrnoException).code !== 'ENOENT') throw error;
        handle = await fsp.open(path, 'wx+', 0o600).catch(async (e: NodeJS.ErrnoException) => {
          if (e.code === 'EEXIST') return fsp.open(path, 'r+');
          throw e;
        });
      }
    } else {
      handle = await fsp.open(path, mode === 'w' ? 'w' : 'r', 0o600);
    }
    return {
      async write(data, position) {
        let done = 0;
        while (done < data.length) {
          const { bytesWritten } = await handle.write(data, done, data.length - done, position + done);
          done += bytesWritten;
        }
      },
      async read(length, position) {
        const buffer = Buffer.allocUnsafe(length);
        let got = 0;
        while (got < length) {
          const { bytesRead } = await handle.read(buffer, got, length - got, position + got);
          if (bytesRead === 0) break;
          got += bytesRead;
        }
        return got === length ? buffer : buffer.subarray(0, got);
      },
      close: () => handle.close(),
    };
  },
  truncate: (path, length) => fsp.truncate(path, length),
  rename: (from, to) => fsp.rename(from, to),
  rm: (path) => fsp.rm(path, { recursive: true, force: true }),
  readFile: (path) => fsp.readFile(path),
  writeFile: (path, data) => fsp.writeFile(path, data, { mode: 0o600 }),
  async freeBytes(path) {
    const s = await fsp.statfs(path);
    return Number(s.bavail) * Number(s.bsize);
  },
  hashFile: (path) =>
    new Promise((resolve, reject) => {
      const hash = createHash('sha256');
      createReadStream(path)
        .on('data', (chunk) => hash.update(chunk))
        .on('error', reject)
        .on('end', () => resolve(hash.digest('hex')));
    }),
};

// ---- Clipboard ----

export type ClipContent =
  | { kind: 'text'; text: string }
  | { kind: 'image'; png: Buffer }
  | { kind: 'empty' }
  /** Something is on the clipboard that this adapter can't send (e.g. an image from the CLI). */
  | { kind: 'unsupported' };

/** The OS clipboard as the relay uses it. Tests ALWAYS inject a fake. */
export interface RelayClipboard {
  read(): Promise<ClipContent>;
  writeText(text: string): Promise<void>;
  /** Absent: this adapter can't write images (the receiver answers UNSUPPORTED). */
  writeImage?(png: Buffer): Promise<void>;
}

/** A finished-transfer notification. Never carries clipboard text or file contents. */
export interface RelayNotice {
  title: string;
  body: string;
}
export type Notify = (notice: RelayNotice) => void;
