#!/usr/bin/env node
// CLI entry: `start` (default), `devices`, `revoke <deviceId>`.

import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DEFAULT_PORT } from './protocol.ts';
import { createFileDeviceStore } from './device-store.ts';
import { CompanionStartError, startCompanion } from './companion.ts';
import type { Logger } from './companion.ts';
import { defaultDataDir } from './storage.ts';
import { platformFromNode } from './actions/types.ts';
import { cameraRelayPortFromEnv } from './camera/relay-client.ts';
import { webcamHttpPortFromEnv } from './camera/mjpeg-server.ts';
import { createCliRelayClipboard } from './relay/os-clipboard.ts';
import { homedir } from 'node:os';

const EXAMPLE_PROFILE = join(dirname(fileURLToPath(import.meta.url)), '..', 'examples', 'profile.example.json');
const WEBCAM_PLACEHOLDER = join(dirname(fileURLToPath(import.meta.url)), '..', 'assets', 'webcam-placeholder.jpg');

const logger: Logger = {
  info: (m) => console.log(`[mobideck] ${m}`),
  warn: (m) => console.warn(`[mobideck] ${m}`),
  error: (m) => console.error(`[mobideck] ${m}`),
};

function printPairingCode(code: string): void {
  const spaced = `${code.slice(0, 3)} ${code.slice(3)}`;
  console.log(`\n  ┌──────────────────────────┐\n  │  Pairing code:  ${spaced}  │\n  └──────────────────────────┘\n`);
}

function parsePort(args: string[]): number {
  const index = args.indexOf('--port');
  const raw = index >= 0 ? args[index + 1] : process.env['MOBIDECK_PORT'];
  if (raw === undefined) return DEFAULT_PORT;
  const port = Number(raw);
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error(`Invalid port "${raw}"`);
  return port;
}

async function start(dataDir: string, args: string[]): Promise<void> {
  const port = parsePort(args);
  let companion;
  try {
    companion = await startCompanion({
      dataDir,
      port,
      exampleProfilePath: EXAMPLE_PROFILE,
      logger,
      // The first code is printed with the banner below; later rotations are printed here.
      events: { pairingCodeChanged: printPairingCode },
      // v1.5: phone-as-webcam relay to the macOS Camera Extension (always on for macOS).
      // The loopback MJPEG stream for OBS (127.0.0.1:7720, MOBIDECK_WEBCAM_HTTP_PORT overrides it).
      ...(platformFromNode(process.platform) === 'mac'
        ? { camera: { port: cameraRelayPortFromEnv() }, webcamHttp: { port: webcamHttpPortFromEnv(), placeholderJpegPath: WEBCAM_PLACEHOLDER } }
        : {}),
      // v1.6: clipboard (text only: pbpaste/pbcopy, PowerShell) and files between computers.
      // Notifications are log lines; `sendFiles` keys answer that they need the MobiDeck app.
      relay: (() => {
        const clipboard = createCliRelayClipboard(platformFromNode(process.platform));
        return { home: homedir(), ...(clipboard ? { clipboard } : {}) };
      })(),
    });
  } catch (error) {
    if (error instanceof CompanionStartError) {
      logger.error(error.code === 'PORT_IN_USE' ? `Port ${port} is already in use. Is MobiDeck already running? Try --port <n>.` : error.message);
      process.exitCode = 1;
      return;
    }
    throw error;
  }

  console.log(`\nMobiDeck companion is running as "${companion.serverName}"`);
  console.log(`Profile: ${companion.profilePath}`);
  console.log('Connect manually with one of:');
  const addresses = companion.addresses();
  if (addresses.length === 0) console.log('  (no LAN IPv4 address found — is Wi-Fi connected?)');
  for (const address of addresses) console.log(`  ${address}:${companion.port}`);
  if (companion.platform === 'unsupported') {
    logger.warn(`Actions are not supported on ${process.platform}; key presses will report "Unsupported platform".`);
  }
  printPairingCode(companion.pairingCode);

  let stopping = false;
  const stop = async (): Promise<void> => {
    if (stopping) return;
    stopping = true;
    logger.info('Shutting down…');
    await companion.stop();
    process.exit(0);
  };
  process.on('SIGINT', () => void stop());
  process.on('SIGTERM', () => void stop());
}

function listDevices(dataDir: string): void {
  const devices = createFileDeviceStore(dataDir).list();
  if (devices.length === 0) {
    console.log('No paired devices.');
    return;
  }
  for (const d of devices) {
    console.log(`${d.deviceId}  "${d.deviceName}"  paired ${d.pairedAt}  last seen ${d.lastSeenAt}`);
  }
}

function revoke(dataDir: string, deviceId: string | undefined): void {
  if (!deviceId) {
    console.error('Usage: mobideck revoke <deviceId>   (see `mobideck devices`)');
    process.exitCode = 2;
    return;
  }
  if (createFileDeviceStore(dataDir).remove(deviceId)) {
    console.log(`Revoked ${deviceId}. A running companion disconnects it on its next key press.`);
  } else {
    console.error(`No paired device with id ${deviceId}.`);
    process.exitCode = 1;
  }
}

const USAGE = `Usage: mobideck [start] [--port <n>] | devices | revoke <deviceId>
Data dir: $MOBIDECK_HOME or ~/.mobideck`;

async function main(argv: string[]): Promise<void> {
  const [command = 'start', ...rest] = argv;
  const dataDir = defaultDataDir();
  switch (command) {
    case 'start':
      return start(dataDir, rest);
    case '--port':
      return start(dataDir, argv);
    case 'devices':
      return listDevices(dataDir);
    case 'revoke':
      return revoke(dataDir, rest[0]);
    case 'help':
    case '--help':
    case '-h':
      console.log(USAGE);
      return;
    default:
      console.error(`Unknown command "${command}"\n${USAGE}`);
      process.exitCode = 2;
  }
}

main(process.argv.slice(2)).catch((error: unknown) => {
  logger.error(error instanceof Error ? error.message : String(error));
  process.exitCode = 1;
});
