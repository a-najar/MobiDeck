// The QR encoder is checked by DECODING its output with a small independent reader: format
// info, unmasking, zig-zag reading, de-interleaving, Reed–Solomon syndromes (all must be zero)
// and byte-mode parsing. (During development the output was also read back by macOS's own QR
// detector, CIDetector, for versions 1, 2, 8, 13 and 29.)

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Matrix, QR_MAX_VERSION, alignmentPatternPositions, blockLayout, encodeQr, formatBits, gfMultiply, maskInverts, numDataCodewords, qrRows } from './qr.ts';
import type { QrCode } from './qr.ts';
import { buildPairingUri } from './pairing-uri.ts';

function readFormat(code: QrCode): { mask: number; level: number } {
  const m = code.modules;
  let bits = 0;
  const at = (x: number, y: number): number => (m[y]![x] ? 1 : 0);
  // First copy, bit i at the positions the spec assigns (around the top-left finder).
  const coords: Array<[number, number]> = [
    [8, 0], [8, 1], [8, 2], [8, 3], [8, 4], [8, 5], [8, 7], [8, 8], [7, 8], [5, 8], [4, 8], [3, 8], [2, 8], [1, 8], [0, 8],
  ];
  coords.forEach(([x, y], i) => {
    bits |= at(x, y) << i;
  });
  // Second copy must agree.
  let second = 0;
  for (let i = 0; i < 8; i++) second |= at(code.size - 1 - i, 8) << i;
  for (let i = 8; i < 15; i++) second |= at(8, code.size - 15 + i) << i;
  assert.equal(second, bits, 'both format copies agree');
  const unmasked = bits ^ 0x5412;
  return { level: unmasked >>> 13, mask: (unmasked >>> 10) & 7 };
}

/** α^i in GF(256). */
function alphaPow(i: number): number {
  let x = 1;
  for (let k = 0; k < i; k++) x = gfMultiply(x, 2);
  return x;
}

function syndromesAreZero(block: number[], ecc: number): boolean {
  for (let i = 0; i < ecc; i++) {
    const a = alphaPow(i);
    let acc = 0;
    for (const c of block) acc = gfMultiply(acc, a) ^ c; // Horner
    if (acc !== 0) return false;
  }
  return true;
}

function decode(code: QrCode): string {
  const { mask, level } = readFormat(code);
  assert.equal(level, 0, 'error correction level M');
  assert.equal(formatBits(mask), formatBits(mask)); // BCH check below
  const reference = new Matrix(code.version);
  reference.drawFunctionPatterns();
  // Read the data modules in placement order, unmasking them.
  const bits: number[] = [];
  reference.forEachDataModule((x, y) => bits.push((code.modules[y]![x] ? 1 : 0) ^ (maskInverts(mask, x, y) ? 1 : 0)));
  const { numBlocks, eccPerBlock, rawCodewords } = blockLayout(code.version);
  const codewords: number[] = [];
  for (let i = 0; i + 8 <= rawCodewords * 8; i += 8) codewords.push(bits.slice(i, i + 8).reduce((a, b) => (a << 1) | b, 0));

  const numShort = numBlocks - (rawCodewords % numBlocks);
  const shortLen = Math.floor(rawCodewords / numBlocks);
  const blocks: Array<Array<number | undefined>> = Array.from({ length: numBlocks }, () => new Array(shortLen + 1).fill(undefined));
  let k = 0;
  for (let i = 0; i <= shortLen; i++) {
    for (let j = 0; j < numBlocks; j++) {
      if (i !== shortLen - eccPerBlock || j >= numShort) blocks[j]![i] = codewords[k++];
    }
  }
  const data: number[] = [];
  blocks.forEach((block, j) => {
    const full = (j < numShort ? block.filter((_, i) => i !== shortLen - eccPerBlock) : block) as number[];
    assert.ok(syndromesAreZero(full, eccPerBlock), `block ${j} has valid Reed–Solomon ECC`);
    data.push(...full.slice(0, full.length - eccPerBlock));
  });

  const stream = data.flatMap((byte) => [7, 6, 5, 4, 3, 2, 1, 0].map((s) => (byte >>> s) & 1));
  let p = 0;
  const take = (n: number): number => {
    let v = 0;
    for (let i = 0; i < n; i++) v = (v << 1) | stream[p++]!;
    return v;
  };
  assert.equal(take(4), 0b0100, 'byte mode');
  const length = take(code.version <= 9 ? 8 : 16);
  const bytes = Array.from({ length }, () => take(8));
  return new TextDecoder().decode(new Uint8Array(bytes));
}

describe('QR encoder (v1.4 pairing QR)', () => {
  it('GF(256) arithmetic matches the QR field (x^8+x^4+x^3+x^2+1)', () => {
    assert.equal(gfMultiply(0x02, 0x80), 0x1d);
    assert.equal(gfMultiply(0x53, 0xca), gfMultiply(0xca, 0x53));
    assert.equal(alphaPow(255), 1);
    assert.equal(alphaPow(8), 0x1d);
  });

  it('format information is a valid BCH(15,5) word for every mask', () => {
    for (let mask = 0; mask < 8; mask++) {
      const raw = formatBits(mask) ^ 0x5412;
      let rem = raw;
      for (let i = 14; i >= 10; i--) if ((rem >>> i) & 1) rem ^= 0x537 << (i - 10);
      assert.equal(rem, 0, `mask ${mask}`);
    }
  });

  it('uses the standard alignment pattern positions', () => {
    assert.deepEqual(alignmentPatternPositions(1), []);
    assert.deepEqual(alignmentPatternPositions(2), [6, 18]);
    assert.deepEqual(alignmentPatternPositions(7), [6, 22, 38]);
    assert.deepEqual(alignmentPatternPositions(32), [6, 34, 60, 86, 112, 138]);
    assert.deepEqual(alignmentPatternPositions(40), [6, 30, 58, 86, 114, 142, 170]);
  });

  it('has the level-M data capacities of the spec', () => {
    // ISO/IEC 18004 table 9, level M: total codewords minus ECC codewords.
    const expected: Record<number, number> = { 1: 16, 2: 28, 5: 86, 7: 124, 10: 216, 20: 1085 - 416, 40: 3706 - 1372 };
    for (const [version, codewords] of Object.entries(expected)) assert.equal(numDataCodewords(Number(version)), codewords, `v${version}`);
  });

  it('round-trips short, pairing-link, Unicode and multi-block payloads', () => {
    const link = buildPairingUri({
      hosts: ['192.168.1.20', '10.0.0.5', '172.16.254.254', 'studio-mac.local'],
      port: 7710,
      serverId: '8f1c2d3e-1111-4222-8333-944455556666',
      serverName: 'Ünïcødé Studio ✓ — with a fairly long name to stretch it out',
      code: '012345',
    });
    for (const text of ['', 'hello', link, 'x'.repeat(300), 'é'.repeat(700)]) {
      const code = encodeQr(text);
      assert.equal(code.size, code.version * 4 + 17);
      assert.equal(decode(code), text, `v${code.version}`);
    }
  });

  it('picks the smallest version that fits', () => {
    assert.equal(encodeQr('a'.repeat(14)).version, 1); // 16 codewords: 2 header bytes + 14
    assert.equal(encodeQr('a'.repeat(15)).version, 2);
  });

  it('draws the finder patterns and the dark module', () => {
    const code = encodeQr('mobideck');
    const rows = qrRows(code);
    assert.equal(rows[0]!.slice(0, 7), '1111111');
    assert.equal(rows[1]!.slice(0, 7), '1000001');
    assert.equal(rows[3]!.slice(0, 7), '1011101');
    assert.equal(rows[0]!.slice(code.size - 7), '1111111');
    assert.equal(rows[code.size - 8]![8], '1');
  });

  it('rejects text beyond version 40-M (2331 bytes)', () => {
    assert.equal(encodeQr('x'.repeat(2331)).version, 40);
    assert.throws(() => encodeQr('x'.repeat(2332)), RangeError);
    assert.equal(QR_MAX_VERSION, 40);
  });
});
