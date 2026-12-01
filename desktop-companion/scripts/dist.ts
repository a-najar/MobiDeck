// Packages the desktop app with electron-builder.
//
//   node scripts/dist.ts mac [--dir]     → release/MobiDeck-<v>-arm64.dmg + -x64.dmg (or just the .app)
//   node scripts/dist.ts win             → release/MobiDeck-Setup-<v>.exe (NSIS)
//
// Signing identity comes ONLY from the environment: CSC_NAME (a keychain identity, e.g.
// "Developer ID Application: …") or CSC_LINK + CSC_KEY_PASSWORD (a .p12). Without them we turn
// off electron-builder's keychain auto-discovery (it would otherwise pick up any personal
// "Apple Development" certificate) and sign ad hoc on macOS, so local builds always work.
// Ad-hoc signatures change on every build, so macOS forgets the Accessibility grant each time.

import { spawnSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const [platform, ...rest] = process.argv.slice(2);
if (platform !== 'mac' && platform !== 'win') {
  console.error('Usage: node scripts/dist.ts mac|win [extra electron-builder args]');
  process.exit(2);
}

const env = { ...process.env };
const args = [platform === 'mac' ? '--mac' : '--win', ...rest];
const hasIdentity = Boolean(env['CSC_NAME'] || env['CSC_LINK'] || (platform === 'win' && env['WIN_CSC_LINK']));

if (!hasIdentity) {
  env['CSC_IDENTITY_AUTO_DISCOVERY'] = 'false';
  if (platform === 'mac') {
    // Ad-hoc ("-") + hardened runtime needs library validation off: ad-hoc frameworks have no Team ID.
    const adhoc = 'build/entitlements.adhoc.mac.plist';
    args.push('-c.mac.identity=-', `-c.mac.entitlements=${adhoc}`, `-c.mac.entitlementsInherit=${adhoc}`);
    console.log('[dist] No CSC_NAME/CSC_LINK set: building an ad-hoc signed app (fine locally; not for distribution).');
    console.log('[dist] Note: macOS ties an ad-hoc app\'s Accessibility grant to this exact build, so every rebuild needs a re-grant.');
    console.log('[dist] Set CSC_NAME="Apple Development: …" (any signing identity in your keychain) to keep the grant across rebuilds.');
  } else {
    console.log('[dist] No CSC_LINK/WIN_CSC_LINK set: building an unsigned installer.');
  }
}

// Keep build output out of Spotlight/Launchpad so only the installed /Applications copy shows
// up when searching for "MobiDeck" (macOS honours this marker file in a folder).
mkdirSync(join(root, 'release'), { recursive: true });
writeFileSync(join(root, 'release', '.metadata_never_index'), '');

const result = spawnSync(process.execPath, [join(root, 'node_modules', 'electron-builder', 'cli.js'), ...args], { cwd: root, env, stdio: 'inherit' });
process.exit(result.status ?? 1);
