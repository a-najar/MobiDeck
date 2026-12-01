// v1.4 QR code for the pairing link (PROTOCOL.md "Pairing link"). A small, dependency-free QR
// Model 2 encoder: byte mode, error correction level M, versions 1–40, automatic mask choice.
// PURE: text in, a matrix of dark/light modules out. The window draws it (renderer/pairing-qr.ts).
//
// Structure follows ISO/IEC 18004 (and the well-known reference layout of Project Nayuki's
// qrcodegen): data codewords → Reed–Solomon ECC per block → interleave → zig-zag placement
// → the mask with the lowest penalty → format and version information.

export interface QrCode {
  version: number;
  /** Modules per side (17 + 4 × version). */
  size: number;
  /** modules[y][x]: true = dark. Does not include the quiet zone (4 modules on each side). */
  modules: boolean[][];
  mask: number;
}

export const QR_MIN_VERSION = 1;
export const QR_MAX_VERSION = 40;
export const QR_QUIET_ZONE = 4;

// Error correction level M, indexed by version (index 0 unused).
const ECC_CODEWORDS_PER_BLOCK_M = [
  -1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
  28, 28, 28, 28, 28,
];
const NUM_ERROR_CORRECTION_BLOCKS_M = [
  -1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45,
  47, 49,
];
/** Format information uses 2 bits for the level; M is 0b00. */
const ECC_LEVEL_M_FORMAT_BITS = 0;
const MODE_BYTE = 0b0100;

const PENALTY_N1 = 3;
const PENALTY_N2 = 3;
const PENALTY_N3 = 40;
const PENALTY_N4 = 10;

/** Encodes UTF-8 text. Throws RangeError if it doesn't fit in version 40-M (2331 bytes). */
export function encodeQr(text: string): QrCode {
  const bytes = [...new TextEncoder().encode(text)];
  let version = QR_MIN_VERSION;
  for (; ; version++) {
    if (version > QR_MAX_VERSION) throw new RangeError(`text too long for a QR code (${bytes.length} bytes)`);
    if (dataBitsNeeded(bytes.length, version) <= numDataCodewords(version) * 8) break;
  }

  const bits: number[] = [];
  appendBits(bits, MODE_BYTE, 4);
  appendBits(bits, bytes.length, version <= 9 ? 8 : 16);
  for (const b of bytes) appendBits(bits, b, 8);
  const capacity = numDataCodewords(version) * 8;
  appendBits(bits, 0, Math.min(4, capacity - bits.length)); // terminator
  appendBits(bits, 0, (8 - (bits.length % 8)) % 8);
  for (let pad = 0xec; bits.length < capacity; pad ^= 0xec ^ 0x11) appendBits(bits, pad, 8);

  const data: number[] = [];
  for (let i = 0; i < bits.length; i += 8) data.push(bits.slice(i, i + 8).reduce((acc, bit) => (acc << 1) | bit, 0));

  const matrix = new Matrix(version);
  matrix.drawFunctionPatterns();
  matrix.drawCodewords(addEccAndInterleave(data, version));

  let best = -1;
  let bestPenalty = Infinity;
  for (let mask = 0; mask < 8; mask++) {
    matrix.applyMask(mask);
    matrix.drawFormatBits(mask);
    const penalty = matrix.penaltyScore();
    if (penalty < bestPenalty) {
      best = mask;
      bestPenalty = penalty;
    }
    matrix.applyMask(mask); // XOR again = undo
  }
  matrix.applyMask(best);
  matrix.drawFormatBits(best);
  return { version, size: matrix.size, modules: matrix.modules.map((row) => [...row]), mask: best };
}

/** Rows as "1"/"0" strings (dark/light), quiet zone excluded: a compact form for IPC. */
export function qrRows(code: QrCode): string[] {
  return code.modules.map((row) => row.map((dark) => (dark ? '1' : '0')).join(''));
}

function dataBitsNeeded(byteCount: number, version: number): number {
  return 4 + (version <= 9 ? 8 : 16) + byteCount * 8;
}

function appendBits(out: number[], value: number, length: number): void {
  for (let i = length - 1; i >= 0; i--) out.push((value >>> i) & 1);
}

/** Modules available for data + ECC (everything but function patterns and format/version info). */
export function numRawDataModules(version: number): number {
  let result = (16 * version + 128) * version + 64;
  if (version >= 2) {
    const numAlign = Math.floor(version / 7) + 2;
    result -= (25 * numAlign - 10) * numAlign - 55;
    if (version >= 7) result -= 36;
  }
  return result;
}

export function numDataCodewords(version: number): number {
  return Math.floor(numRawDataModules(version) / 8) - ECC_CODEWORDS_PER_BLOCK_M[version]! * NUM_ERROR_CORRECTION_BLOCKS_M[version]!;
}

/** Block layout for level M (exported for the test decoder). */
export function blockLayout(version: number): { numBlocks: number; eccPerBlock: number; rawCodewords: number } {
  return {
    numBlocks: NUM_ERROR_CORRECTION_BLOCKS_M[version]!,
    eccPerBlock: ECC_CODEWORDS_PER_BLOCK_M[version]!,
    rawCodewords: Math.floor(numRawDataModules(version) / 8),
  };
}

function addEccAndInterleave(data: number[], version: number): number[] {
  const { numBlocks, eccPerBlock, rawCodewords } = blockLayout(version);
  const numShortBlocks = numBlocks - (rawCodewords % numBlocks);
  const shortBlockLen = Math.floor(rawCodewords / numBlocks);
  const divisor = reedSolomonDivisor(eccPerBlock);
  const blocks: number[][] = [];
  for (let i = 0, k = 0; i < numBlocks; i++) {
    const dat = data.slice(k, k + shortBlockLen - eccPerBlock + (i < numShortBlocks ? 0 : 1));
    k += dat.length;
    const ecc = reedSolomonRemainder(dat, divisor);
    if (i < numShortBlocks) dat.push(0); // placeholder so all blocks have the same length
    blocks.push([...dat, ...ecc]);
  }
  const result: number[] = [];
  for (let i = 0; i < blocks[0]!.length; i++) {
    blocks.forEach((block, j) => {
      // Skip the placeholder byte of short blocks.
      if (i !== shortBlockLen - eccPerBlock || j >= numShortBlocks) result.push(block[i]!);
    });
  }
  return result;
}

/** GF(2^8) multiplication modulo x^8 + x^4 + x^3 + x^2 + 1 (0x11D). */
export function gfMultiply(x: number, y: number): number {
  let z = 0;
  for (let i = 7; i >= 0; i--) {
    z = (z << 1) ^ ((z >>> 7) * 0x11d);
    z ^= ((y >>> i) & 1) * x;
  }
  return z;
}

function reedSolomonDivisor(degree: number): number[] {
  const result = new Array<number>(degree).fill(0);
  result[degree - 1] = 1;
  let root = 1;
  for (let i = 0; i < degree; i++) {
    for (let j = 0; j < result.length; j++) {
      result[j] = gfMultiply(result[j]!, root);
      if (j + 1 < result.length) result[j]! ^= result[j + 1]!;
    }
    root = gfMultiply(root, 0x02);
  }
  return result;
}

function reedSolomonRemainder(data: number[], divisor: number[]): number[] {
  const result = divisor.map(() => 0);
  for (const b of data) {
    const factor = b ^ result.shift()!;
    result.push(0);
    divisor.forEach((coef, i) => {
      result[i]! ^= gfMultiply(coef, factor);
    });
  }
  return result;
}

export function alignmentPatternPositions(version: number): number[] {
  if (version === 1) return [];
  const size = version * 4 + 17;
  const numAlign = Math.floor(version / 7) + 2;
  const step = Math.floor((version * 8 + numAlign * 3 + 5) / (numAlign * 4 - 4)) * 2;
  const result = [6];
  for (let pos = size - 7; result.length < numAlign; pos -= step) result.splice(1, 0, pos);
  return result;
}

/** 15-bit format information (BCH-protected and XOR-masked) for level M and [mask]. */
export function formatBits(mask: number): number {
  const data = (ECC_LEVEL_M_FORMAT_BITS << 3) | mask;
  let rem = data;
  for (let i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
  return ((data << 10) | rem) ^ 0x5412;
}

function bit(value: number, i: number): boolean {
  return ((value >>> i) & 1) !== 0;
}

export function maskInverts(mask: number, x: number, y: number): boolean {
  switch (mask) {
    case 0:
      return (x + y) % 2 === 0;
    case 1:
      return y % 2 === 0;
    case 2:
      return x % 3 === 0;
    case 3:
      return (x + y) % 3 === 0;
    case 4:
      return (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0;
    case 5:
      return ((x * y) % 2) + ((x * y) % 3) === 0;
    case 6:
      return (((x * y) % 2) + ((x * y) % 3)) % 2 === 0;
    default:
      return (((x + y) % 2) + ((x * y) % 3)) % 2 === 0;
  }
}

/** Mutable module grid with the function-pattern bookkeeping (exported for the test decoder). */
export class Matrix {
  readonly version: number;
  readonly size: number;
  readonly modules: boolean[][];
  readonly isFunction: boolean[][];

  constructor(version: number) {
    this.version = version;
    this.size = version * 4 + 17;
    this.modules = Array.from({ length: this.size }, () => new Array<boolean>(this.size).fill(false));
    this.isFunction = Array.from({ length: this.size }, () => new Array<boolean>(this.size).fill(false));
  }

  private setFunction(x: number, y: number, dark: boolean): void {
    this.modules[y]![x] = dark;
    this.isFunction[y]![x] = true;
  }

  drawFunctionPatterns(): void {
    for (let i = 0; i < this.size; i++) {
      this.setFunction(6, i, i % 2 === 0);
      this.setFunction(i, 6, i % 2 === 0);
    }
    this.drawFinder(3, 3);
    this.drawFinder(this.size - 4, 3);
    this.drawFinder(3, this.size - 4);
    const positions = alignmentPatternPositions(this.version);
    const n = positions.length;
    for (let i = 0; i < n; i++) {
      for (let j = 0; j < n; j++) {
        // The three corners with finder patterns get no alignment pattern.
        if ((i === 0 && j === 0) || (i === 0 && j === n - 1) || (i === n - 1 && j === 0)) continue;
        this.drawAlignment(positions[i]!, positions[j]!);
      }
    }
    this.drawFormatBits(0); // reserves the area; overwritten once the mask is chosen
    this.drawVersion();
  }

  private drawFinder(x: number, y: number): void {
    for (let dy = -4; dy <= 4; dy++) {
      for (let dx = -4; dx <= 4; dx++) {
        const dist = Math.max(Math.abs(dx), Math.abs(dy));
        const xx = x + dx;
        const yy = y + dy;
        if (xx >= 0 && xx < this.size && yy >= 0 && yy < this.size) this.setFunction(xx, yy, dist !== 2 && dist !== 4);
      }
    }
  }

  private drawAlignment(x: number, y: number): void {
    for (let dy = -2; dy <= 2; dy++) {
      for (let dx = -2; dx <= 2; dx++) this.setFunction(x + dx, y + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1);
    }
  }

  drawFormatBits(mask: number): void {
    const bits = formatBits(mask);
    for (let i = 0; i <= 5; i++) this.setFunction(8, i, bit(bits, i));
    this.setFunction(8, 7, bit(bits, 6));
    this.setFunction(8, 8, bit(bits, 7));
    this.setFunction(7, 8, bit(bits, 8));
    for (let i = 9; i < 15; i++) this.setFunction(14 - i, 8, bit(bits, i));
    for (let i = 0; i < 8; i++) this.setFunction(this.size - 1 - i, 8, bit(bits, i));
    for (let i = 8; i < 15; i++) this.setFunction(8, this.size - 15 + i, bit(bits, i));
    this.setFunction(8, this.size - 8, true); // the "dark module"
  }

  private drawVersion(): void {
    if (this.version < 7) return;
    let rem = this.version;
    for (let i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1f25);
    const bits = (this.version << 12) | rem;
    for (let i = 0; i < 18; i++) {
      const dark = bit(bits, i);
      const a = this.size - 11 + (i % 3);
      const b = Math.floor(i / 3);
      this.setFunction(a, b, dark);
      this.setFunction(b, a, dark);
    }
  }

  /** Visits the data modules in placement order (two-column zig-zag from the bottom right). */
  forEachDataModule(visit: (x: number, y: number) => void): void {
    for (let right = this.size - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5; // skip the vertical timing pattern
      for (let vert = 0; vert < this.size; vert++) {
        for (let j = 0; j < 2; j++) {
          const x = right - j;
          const upward = ((right + 1) & 2) === 0;
          const y = upward ? this.size - 1 - vert : vert;
          if (!this.isFunction[y]![x]) visit(x, y);
        }
      }
    }
  }

  drawCodewords(data: number[]): void {
    let i = 0;
    this.forEachDataModule((x, y) => {
      // Remainder bits (when the data runs out) stay light.
      if (i < data.length * 8) this.modules[y]![x] = bit(data[i >>> 3]!, 7 - (i & 7));
      i++;
    });
  }

  applyMask(mask: number): void {
    for (let y = 0; y < this.size; y++) {
      for (let x = 0; x < this.size; x++) {
        if (!this.isFunction[y]![x] && maskInverts(mask, x, y)) this.modules[y]![x] = !this.modules[y]![x];
      }
    }
  }

  penaltyScore(): number {
    const size = this.size;
    const at = (x: number, y: number): boolean => this.modules[y]![x]!;
    let result = 0;
    // Rule 1: runs of ≥ 5 same-colour modules in a row/column. Rule 3: finder-like 1:1:3:1:1.
    for (const horizontal of [true, false]) {
      for (let a = 0; a < size; a++) {
        let runColor = false;
        let run = 0;
        const line: boolean[] = [];
        for (let b = 0; b < size; b++) {
          const dark = horizontal ? at(b, a) : at(a, b);
          line.push(dark);
          if (b > 0 && dark === runColor) {
            run++;
            if (run === 5) result += PENALTY_N1;
            else if (run > 5) result++;
          } else {
            runColor = dark;
            run = 1;
          }
        }
        result += PENALTY_N3 * finderLikePatterns(line);
      }
    }
    // Rule 2: 2×2 blocks of one colour.
    for (let y = 0; y < size - 1; y++) {
      for (let x = 0; x < size - 1; x++) {
        const c = at(x, y);
        if (c === at(x + 1, y) && c === at(x, y + 1) && c === at(x + 1, y + 1)) result += PENALTY_N2;
      }
    }
    // Rule 4: balance of dark and light modules.
    let dark = 0;
    for (const row of this.modules) for (const m of row) if (m) dark++;
    const total = size * size;
    const k = Math.ceil(Math.abs(dark * 20 - total * 10) / total) - 1;
    result += Math.max(0, k) * PENALTY_N4;
    return result;
  }
}

/** Counts 1011101 patterns with 4 light modules on at least one side (outside the code is light). */
function finderLikePatterns(line: boolean[]): number {
  const pattern = [true, false, true, true, true, false, true];
  const light = (i: number): boolean => i < 0 || i >= line.length || !line[i];
  let count = 0;
  for (let i = 0; i + pattern.length <= line.length; i++) {
    if (!pattern.every((p, k) => line[i + k] === p)) continue;
    const before = [1, 2, 3, 4].every((d) => light(i - d));
    const after = [0, 1, 2, 3].every((d) => light(i + pattern.length + d));
    if (before || after) count++;
  }
  return count;
}
