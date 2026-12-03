// Pairing: a 6-digit code proves the user can see this screen; success yields a per-device
// token of which we keep only the SHA-256 hash.

import { createHash, randomBytes, randomInt, timingSafeEqual } from 'node:crypto';
import type { DeviceRecord, DeviceStore } from './device-store.ts';

export const CODE_LENGTH = 6;
export const MAX_FAILED_ATTEMPTS = 5;
export const TOKEN_BYTES = 32;

/**
 * Global backoff (follow-up D1). Five guesses per code alone would let anyone on the network rotate
 * the code forever: 10^6 codes fall in hours. So rotations forced by wrong codes are counted across
 * every connection. The first one is free (a person mistyping); after each later one every `pair` is
 * refused, right code or not, for a window that doubles from PAIR_PAUSE_BASE_MS up to
 * PAIR_PAUSE_MAX_MS. A successful pairing clears the count; so does an hour without a wrong code.
 */
export const FREE_FORCED_ROTATIONS = 1;
export const PAIR_PAUSE_BASE_MS = 30_000;
export const PAIR_PAUSE_MAX_MS = 15 * 60_000;
export const STRIKE_MEMORY_MS = 60 * 60_000;

/** How long pairing pauses after the given number of forced rotations (0 = no pause). */
export function pairPauseMs(forcedRotations: number): number {
  const paid = forcedRotations - FREE_FORCED_ROTATIONS;
  if (paid <= 0) return 0;
  return Math.min(PAIR_PAUSE_BASE_MS * 2 ** Math.min(paid - 1, 30), PAIR_PAUSE_MAX_MS);
}

export function generatePairingCode(): string {
  // randomInt is CSPRNG-backed and unbiased; pad so codes like 004213 keep six digits.
  return String(randomInt(0, 10 ** CODE_LENGTH)).padStart(CODE_LENGTH, '0');
}

export function generateToken(): string {
  return randomBytes(TOKEN_BYTES).toString('base64url');
}

export function hashToken(token: string): string {
  return createHash('sha256').update(token, 'utf8').digest('hex');
}

/** Constant-time comparison of equal-length strings; a length mismatch is not secret. */
export function safeEqual(a: string, b: string): boolean {
  const ba = Buffer.from(a, 'utf8');
  const bb = Buffer.from(b, 'utf8');
  return ba.length === bb.length && timingSafeEqual(ba, bb);
}

export function verifyToken(token: string, tokenHash: string): boolean {
  return safeEqual(hashToken(token), tokenHash);
}

export type PairOutcome =
  | { result: 'ok'; token: string; device: DeviceRecord }
  | { result: 'badCode'; attemptsLeft: number }
  | { result: 'tooManyAttempts' }
  /** Pairing is paused after repeated wrong codes; the code was not even compared. */
  | { result: 'paused'; retryAfterMs: number };

export interface PairingOptions {
  store: DeviceStore;
  /** Called with every newly issued code, including the first one. */
  onCodeChange?: (code: string) => void;
  now?: () => Date;
  generateCode?: () => string;
}

export class PairingService {
  #code: string;
  #failures = 0;
  #forcedRotations = 0;
  #lastFailureAt = 0;
  #pausedUntil = 0;
  readonly #store: DeviceStore;
  readonly #onCodeChange: (code: string) => void;
  readonly #now: () => Date;
  readonly #generateCode: () => string;

  constructor(options: PairingOptions) {
    this.#store = options.store;
    this.#onCodeChange = options.onCodeChange ?? (() => {});
    this.#now = options.now ?? (() => new Date());
    this.#generateCode = options.generateCode ?? generatePairingCode;
    this.#code = this.#generateCode();
    this.#onCodeChange(this.#code);
  }

  get code(): string {
    return this.#code;
  }

  /** Milliseconds until `pair` is accepted again, 0 when it is not paused. */
  get pausedForMs(): number {
    return Math.max(0, this.#pausedUntil - this.#now().getTime());
  }

  rotate(): void {
    this.#code = this.#generateCode();
    this.#failures = 0;
    this.#onCodeChange(this.#code);
  }

  /** Checks the code; on success persists the device (replacing any earlier pairing). */
  pair(deviceId: string, deviceName: string, code: string): PairOutcome {
    const nowMs = this.#now().getTime();
    if (nowMs < this.#pausedUntil) return { result: 'paused', retryAfterMs: this.#pausedUntil - nowMs };
    if (!safeEqual(code, this.#code)) {
      if (nowMs - this.#lastFailureAt >= STRIKE_MEMORY_MS) this.#forcedRotations = 0;
      this.#lastFailureAt = nowMs;
      this.#failures += 1;
      if (this.#failures >= MAX_FAILED_ATTEMPTS) {
        this.rotate();
        this.#forcedRotations += 1;
        this.#pausedUntil = nowMs + pairPauseMs(this.#forcedRotations);
        return { result: 'tooManyAttempts' };
      }
      return { result: 'badCode', attemptsLeft: MAX_FAILED_ATTEMPTS - this.#failures };
    }
    const token = generateToken();
    const now = this.#now().toISOString();
    const device: DeviceRecord = { deviceId, deviceName, tokenHash: hashToken(token), pairedAt: now, lastSeenAt: now };
    this.#store.upsert(device);
    this.#forcedRotations = 0;
    // A code is single-use: anyone who glimpsed it can't pair a second device with it.
    this.rotate();
    return { result: 'ok', token, device };
  }

  /** Returns the device when the token matches its stored hash; also refreshes lastSeenAt/name. */
  authenticate(deviceId: string, deviceName: string, token: string): DeviceRecord | undefined {
    const device = this.#store.get(deviceId);
    if (!device || !verifyToken(token, device.tokenHash)) return undefined;
    const updated: DeviceRecord = { ...device, deviceName: deviceName || device.deviceName, lastSeenAt: this.#now().toISOString() };
    this.#store.upsert(updated);
    return updated;
  }

  /** True while the device is still paired with the same token (i.e. not revoked or re-paired). */
  isStillPaired(deviceId: string, tokenHash: string): boolean {
    const device = this.#store.get(deviceId);
    return device !== undefined && safeEqual(device.tokenHash, tokenHash);
  }

  revoke(deviceId: string): boolean {
    return this.#store.remove(deviceId);
  }
}
