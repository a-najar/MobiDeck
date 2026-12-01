// Integration: really extracts an app icon and converts a file on this Mac (read-only; opens
// nothing). Skipped elsewhere — the Windows PowerShell path is untested here.

import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createProcessImageLoader } from './resolver.ts';
import { checkKeyImage, encodeRgbaPng, hasPngSignature, readPngSize, sha256Hex } from './png.ts';

const onMac = process.platform === 'darwin';
const CALCULATOR = '/System/Applications/Calculator.app';

describe('real image extraction (macOS)', { skip: !onMac && 'macOS only' }, () => {
  const loader = createProcessImageLoader('mac');

  it('extracts an app icon by bundle path and by name as PNG ≤256 px', { skip: onMac && !existsSync(CALCULATOR) && 'no Calculator.app' }, async () => {
    for (const app of [CALCULATOR, 'Calculator']) {
      const png = await loader.load({ kind: 'app', app });
      assert.ok(hasPngSignature(png), 'PNG signature');
      const size = readPngSize(png);
      assert.ok(size && size.width <= 256 && size.height <= 256 && size.width >= 32, JSON.stringify(size));
      assert.equal(checkKeyImage(png), undefined);
      assert.match(sha256Hex(png), /^[0-9a-f]{64}$/);
    }
  });

  it('fails cleanly for an app that does not exist', async () => {
    await assert.rejects(loader.load({ kind: 'app', app: 'No Such App 4f1e9c' }), /Application not found/);
  });

  it('scales a user file down to 256 px PNG', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'mobideck-extract-'));
    try {
      const big = join(dir, 'big image.png');
      writeFileSync(big, encodeRgbaPng(600, 300, new Uint8Array(600 * 300 * 4).fill(180)));
      const png = await loader.load({ kind: 'file', path: big });
      assert.deepEqual(readPngSize(png), { width: 256, height: 128 });
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});
