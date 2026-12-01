// Generates the desktop app's icons (committed under assets/): a rounded 2×2 key-grid glyph.
//
//   node scripts/generate-icons.ts
//
// Pure-JS rasterizer (4×4 supersampled rounded rectangles) + our tiny PNG encoder; on macOS
// `iconutil` packs the .icns. The .ico is written directly (PNG-compressed entries, Vista+).

import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { encodeRgbaPng } from '../src/images/png.ts';

const ASSETS = join(dirname(fileURLToPath(import.meta.url)), '..', 'assets');

type Rgba = [number, number, number, number];
interface Shape {
  x: number;
  y: number;
  w: number;
  h: number;
  r: number;
  color: Rgba;
}

const hex = (value: string, alpha = 255): Rgba => [
  parseInt(value.slice(1, 3), 16),
  parseInt(value.slice(3, 5), 16),
  parseInt(value.slice(5, 7), 16),
  alpha,
];

function insideRoundedRect(px: number, py: number, s: Shape): boolean {
  const qx = Math.abs(px - (s.x + s.w / 2)) - (s.w / 2 - s.r);
  const qy = Math.abs(py - (s.y + s.h / 2)) - (s.h / 2 - s.r);
  return Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - s.r <= 0;
}

/** Shapes are in a 0..1 unit square; later shapes paint over earlier ones. */
function render(size: number, shapes: Shape[]): Buffer {
  const SS = 4;
  const rgba = new Uint8Array(size * size * 4);
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      let r = 0;
      let g = 0;
      let b = 0;
      let a = 0;
      for (let sy = 0; sy < SS; sy++) {
        for (let sx = 0; sx < SS; sx++) {
          const px = (x + (sx + 0.5) / SS) / size;
          const py = (y + (sy + 0.5) / SS) / size;
          let color: Rgba | undefined;
          for (const shape of shapes) if (insideRoundedRect(px, py, shape)) color = shape.color;
          if (!color) continue;
          const alpha = color[3] / 255;
          r += color[0] * alpha;
          g += color[1] * alpha;
          b += color[2] * alpha;
          a += alpha;
        }
      }
      const i = (y * size + x) * 4;
      if (a > 0) {
        rgba[i] = Math.round(r / a);
        rgba[i + 1] = Math.round(g / a);
        rgba[i + 2] = Math.round(b / a);
      }
      rgba[i + 3] = Math.round((a / (SS * SS)) * 255);
    }
  }
  return encodeRgbaPng(size, size, rgba);
}

/** 2×2 keys inside the box (x, y, side); `colors` are top-left, top-right, bottom-left, bottom-right. */
function keyGrid(x: number, y: number, side: number, colors: Rgba[], gapRatio = 0.12, radiusRatio = 0.2): Shape[] {
  const gap = side * gapRatio;
  const key = (side - gap) / 2;
  return colors.map((color, i) => ({
    x: x + (i % 2) * (key + gap),
    y: y + Math.floor(i / 2) * (key + gap),
    w: key,
    h: key,
    r: key * radiusRatio,
    color,
  }));
}

// App icon: macOS-style rounded square (≈ 824/1024 with margins) in the phone app's dark
// console palette, one accent key.
const ACCENT = hex('#1A93EE');
const KEY = hex('#C4C9CE');
const KEY_DIM = hex('#3A414D');
const appIconShapes: Shape[] = [
  { x: 0.098, y: 0.098, w: 0.804, h: 0.804, r: 0.18, color: hex('#1D222B') },
  { x: 0.11, y: 0.11, w: 0.78, h: 0.78, r: 0.17, color: hex('#0B0E13') },
  ...keyGrid(0.25, 0.25, 0.5, [ACCENT, KEY, KEY, KEY_DIM]),
];

// Menu-bar template (macOS): black + alpha only; the system tints it for light/dark menu bars.
const BLACK = hex('#000000');
const templateShapes = keyGrid(0.125, 0.125, 0.75, [BLACK, BLACK, BLACK, hex('#000000', 110)], 0.16, 0.22);

function writeAsset(name: string, bytes: Buffer): void {
  writeFileSync(join(ASSETS, name), bytes);
  console.log(`assets/${name} (${bytes.length} bytes)`);
}

/** ICO with PNG-compressed entries (supported since Windows Vista). */
function ico(images: Array<{ size: number; png: Buffer }>): Buffer {
  const header = Buffer.alloc(6);
  header.writeUInt16LE(0, 0);
  header.writeUInt16LE(1, 2);
  header.writeUInt16LE(images.length, 4);
  const entries: Buffer[] = [];
  let offset = 6 + 16 * images.length;
  for (const { size, png } of images) {
    const e = Buffer.alloc(16);
    e[0] = size >= 256 ? 0 : size;
    e[1] = size >= 256 ? 0 : size;
    e.writeUInt16LE(1, 4); // planes
    e.writeUInt16LE(32, 6); // bpp
    e.writeUInt32LE(png.length, 8);
    e.writeUInt32LE(offset, 12);
    offset += png.length;
    entries.push(e);
  }
  return Buffer.concat([header, ...entries, ...images.map((i) => i.png)]);
}

function main(): void {
  mkdirSync(ASSETS, { recursive: true });
  writeAsset('icon.png', render(1024, appIconShapes));
  writeAsset('trayTemplate.png', render(16, templateShapes));
  writeAsset('trayTemplate@2x.png', render(32, templateShapes));
  // Windows notification area: the coloured icon reads on both light and dark taskbars.
  writeAsset('tray.png', render(32, appIconShapes));
  writeAsset('icon.ico', ico([16, 24, 32, 48, 64, 128, 256].map((size) => ({ size, png: render(size, appIconShapes) }))));

  if (process.platform !== 'darwin') {
    console.log('Skipping icon.icns (needs macOS iconutil).');
    return;
  }
  const work = mkdtempSync(join(tmpdir(), 'mobideck-icons-'));
  try {
    const iconset = join(work, 'icon.iconset');
    mkdirSync(iconset);
    for (const base of [16, 32, 128, 256, 512]) {
      writeFileSync(join(iconset, `icon_${base}x${base}.png`), render(base, appIconShapes));
      writeFileSync(join(iconset, `icon_${base}x${base}@2x.png`), render(base * 2, appIconShapes));
    }
    const out = join(ASSETS, 'icon.icns');
    execFileSync('/usr/bin/iconutil', ['-c', 'icns', iconset, '-o', out]);
    console.log('assets/icon.icns');
  } finally {
    rmSync(work, { recursive: true, force: true });
  }
}

main();
