// Copies the window's static files next to the compiled renderer script (tsc only emits .js).

import { copyFileSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const out = join(root, 'dist', 'app', 'renderer');
mkdirSync(out, { recursive: true });
copyFileSync(join(root, 'app', 'renderer', 'index.html'), join(out, 'index.html'));
copyFileSync(join(root, 'app', 'renderer', 'styles.css'), join(out, 'styles.css'));
copyFileSync(join(root, 'assets', 'icon.png'), join(out, 'logo.png'));
