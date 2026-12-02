// v1.6 path rules and naming for received files. PURE.
//
// Wire paths are relative, `/`-separated, each component 1..255 UTF-8 bytes, no `.`/`..`, no
// control characters, no `\`, no `:`, no leading `/`, no Windows-reserved names; the whole path
// ≤ 1024 bytes. The receiver enforces this (BAD_PATH); the sender pre-checks with the same code.

import { posix, resolve, sep } from 'node:path';
import type { XferFile, XferReason } from './wire.ts';
import { MAX_PATH_BYTES, MAX_PATH_COMPONENT_BYTES, MAX_TRANSFER_BYTES, MAX_TRANSFER_FILES } from './wire.ts';

// eslint-disable-next-line no-control-regex
const CONTROL = /[\u0000-\u001f\u007f-\u009f]/;
/** CON, PRN, AUX, NUL, COM1-9, LPT1-9 (also with an extension: "nul.txt"), case-insensitive. */
const WINDOWS_RESERVED = /^(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])(\..*)?$/i;

const utf8Length = (text: string): number => Buffer.byteLength(text, 'utf8');

/** Why a wire path is not allowed, or undefined when it is fine. */
export function pathProblem(path: string): string | undefined {
  if (path.length === 0) return 'empty path';
  if (utf8Length(path) > MAX_PATH_BYTES) return `path over ${MAX_PATH_BYTES} bytes`;
  if (path.startsWith('/')) return 'absolute path';
  if (path.includes('\\')) return 'backslash in path';
  if (path.includes(':')) return 'colon in path';
  if (CONTROL.test(path)) return 'control character in path';
  if (!path.isWellFormed()) return 'path is not valid Unicode';
  for (const component of path.split('/')) {
    if (component.length === 0) return 'empty path component';
    if (component === '.' || component === '..') return '"." or ".." in path';
    if (utf8Length(component) > MAX_PATH_COMPONENT_BYTES) return `path component over ${MAX_PATH_COMPONENT_BYTES} bytes`;
    if (WINDOWS_RESERVED.test(component)) return `reserved name "${component.slice(0, 8)}"`;
  }
  return undefined;
}

/** Case- and normalisation-insensitive key: macOS and Windows file systems treat these as one. */
function collisionKey(path: string): string {
  return path.normalize('NFC').toLowerCase();
}

export type OfferCheck = { ok: true } | { ok: false; reason: XferReason; message: string };

/** The receiver's checks on an offer's file list (purpose-independent). */
export function checkOfferFiles(files: readonly XferFile[], total: number): OfferCheck {
  if (files.length === 0) return { ok: false, reason: 'ERROR', message: 'no files' };
  if (files.length > MAX_TRANSFER_FILES) return { ok: false, reason: 'TOO_LARGE', message: `more than ${MAX_TRANSFER_FILES} files` };
  if (total > MAX_TRANSFER_BYTES) return { ok: false, reason: 'TOO_LARGE', message: 'more than 2 GiB' };
  let sum = 0;
  for (const file of files) sum += file.size;
  if (sum !== total) return { ok: false, reason: 'ERROR', message: 'file sizes do not add up to total' };
  const seen = new Set<string>();
  const dirs = new Set<string>();
  for (const file of files) {
    const problem = pathProblem(file.path);
    if (problem) return { ok: false, reason: 'BAD_PATH', message: problem };
    const key = collisionKey(file.path);
    if (seen.has(key)) return { ok: false, reason: 'BAD_PATH', message: 'the same path twice' };
    seen.add(key);
    const parts = key.split('/');
    for (let i = 1; i < parts.length; i++) dirs.add(parts.slice(0, i).join('/'));
  }
  // "a" as a file and "a/b" as another file can't both exist.
  for (const key of seen) if (dirs.has(key)) return { ok: false, reason: 'BAD_PATH', message: 'a file is also used as a folder' };
  return { ok: true };
}

/** True when the offer has exactly one file at the top level (it lands as `<dir>/<name>`). */
export function isSingleFile(files: readonly XferFile[]): boolean {
  return files.length === 1 && !files[0]!.path.includes('/');
}

// ---- Local names ----

/**
 * One path component as this computer can store it. Windows forbids `<>"|?*` and trailing dots
 * and spaces, which are fine on the wire (a Mac may send them): they become `_` locally.
 */
export function localComponent(component: string, platform: 'mac' | 'windows' | 'unsupported'): string {
  if (platform !== 'windows') return component;
  const cleaned = component.replace(/[<>"|?*]/g, '_').replace(/[. ]+$/, (m) => '_'.repeat(m.length));
  return cleaned.length > 0 ? cleaned : '_';
}

/** "report.pdf" → ["report", ".pdf"]; ".bashrc" → [".bashrc", ""]; "a.tar.gz" → ["a.tar", ".gz"]. */
export function splitExtension(name: string): [string, string] {
  const dot = name.lastIndexOf('.');
  if (dot <= 0) return [name, ''];
  return [name.slice(0, dot), name.slice(dot)];
}

/** n = 1 → the name itself; n ≥ 2 → "name (n).ext" (for a folder: "name (n)"). */
export function numberedName(name: string, n: number, isFolder = false): string {
  if (n <= 1) return name;
  if (isFolder) return `${name} (${n})`;
  const [stem, ext] = splitExtension(name);
  return `${stem} (${n})${ext}`;
}

/** The first of name, "name (2)", "name (3)", … for which `exists` is false. */
export async function firstFreeName(name: string, exists: (candidate: string) => Promise<boolean>, isFolder = false): Promise<string> {
  for (let n = 1; n < 10_000; n++) {
    const candidate = numberedName(name, n, isFolder);
    if (!(await exists(candidate))) return candidate;
  }
  throw new Error('no free name');
}

const pad = (n: number): string => String(n).padStart(2, '0');

/** "<from computer name> <YYYY-MM-DD HH.MM>" (local time), safe as a folder name everywhere. */
export function receivedFolderName(fromName: string, at: Date): string {
  const name = fromName
    .replace(/[\u0000-\u001f\u007f/\\:<>"|?*]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/^\.+/, '')
    .slice(0, 64)
    .trim();
  const stamp = `${at.getFullYear()}-${pad(at.getMonth() + 1)}-${pad(at.getDate())} ${pad(at.getHours())}.${pad(at.getMinutes())}`;
  return `${name || 'Computer'} ${stamp}`;
}

/**
 * Joins a checked wire path under `root` and re-checks that the result is still inside it
 * (defence in depth on top of pathProblem). Returns undefined if it would escape.
 */
export function safeJoin(root: string, wirePath: string, platform: 'mac' | 'windows' | 'unsupported'): string | undefined {
  if (pathProblem(wirePath)) return undefined;
  const parts = wirePath.split('/').map((c) => localComponent(c, platform));
  const base = resolve(root);
  const joined = resolve(base, ...parts);
  if (!joined.startsWith(base + sep) || joined === base) return undefined;
  return joined;
}

/** The wire path for a local relative path (always `/`-separated). */
export function toWirePath(relative: string): string {
  return relative.split(/[\\/]+/).filter(Boolean).join(posix.sep);
}
