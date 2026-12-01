import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { MAC_BATCH_ICON_JXA, MAX_ICON_BATCH, loadMacIcons, macBatchIconCommand } from './app-icons.ts';
import type { IconFs } from './app-icons.ts';
import { encodeRgbaPng, hasPngSignature, readPngSize } from '../images/png.ts';
import type { Command } from '../actions/types.ts';

const png = encodeRgbaPng(4, 4, new Uint8Array(64).fill(7));

describe('picker icons (macOS batch)', () => {
  it('passes paths only through the environment; the script is constant', () => {
    const c = macBatchIconCommand(['/Applications/A "x".app', '/Applications/B.app'], '/tmp/out');
    assert.deepEqual(c.args, ['-l', 'JavaScript', '-e', MAC_BATCH_ICON_JXA]);
    assert.equal(c.env['MD_APPS'], '/Applications/A "x".app\n/Applications/B.app');
    assert.equal(c.env['MD_OUT_DIR'], '/tmp/out');
    assert.throws(() => macBatchIconCommand(['/a\n/b'], '/tmp'));
  });

  it('maps <index>.png back to paths, drops missing/non-PNG output, caps the batch, cleans up', async () => {
    const files = new Map<string, Buffer>();
    const removed: string[] = [];
    const fs: IconFs = {
      makeTempDir: async () => '/w',
      read: async (p) => files.get(p),
      remove: async (d) => void removed.push(d),
    };
    const runs: Command[] = [];
    const paths = Array.from({ length: MAX_ICON_BATCH + 5 }, (_, i) => `/Applications/A${i}.app`);
    const icons = await loadMacIcons(['relative.app', ...paths], async (c) => {
      runs.push(c);
      files.set(join('/w', '0.png'), png);
      files.set(join('/w', '2.png'), Buffer.from('not a png'));
      throw new Error('partial failure');
    }, fs);
    assert.equal(runs.length, 1);
    assert.equal(runs[0]!.env['MD_APPS']!.split('\n').length, MAX_ICON_BATCH);
    assert.deepEqual([...icons.keys()], ['/Applications/A0.app']);
    assert.deepEqual(removed, ['/w']);
  });

  it('extracts real icons on this Mac (read-only)', { skip: (process.platform !== 'darwin' || !existsSync('/System/Applications/Calculator.app')) && 'macOS only' }, async () => {
    const icons = await loadMacIcons(['/System/Applications/Calculator.app', '/No/Such.app']);
    const icon = icons.get('/System/Applications/Calculator.app');
    assert.ok(icon && hasPngSignature(icon));
    const size = readPngSize(icon!);
    assert.ok(size && size.width >= 64 && size.width <= 256, JSON.stringify(size));
    assert.equal(icons.has('/No/Such.app'), false);
  });
});
