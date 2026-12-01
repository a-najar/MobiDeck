// Paired devices, persisted in <dataDir>/devices.json. Only SHA-256 hashes of tokens are stored.
// The file is re-read on every lookup so `mobideck revoke` takes effect in a running server
// without any IPC.

import { join } from 'node:path';
import { ensureDataDir, readJsonFile, writePrivateFile } from './storage.ts';

export interface DeviceRecord {
  deviceId: string;
  deviceName: string;
  tokenHash: string;
  pairedAt: string;
  lastSeenAt: string;
}

export interface DeviceStore {
  list(): DeviceRecord[];
  get(deviceId: string): DeviceRecord | undefined;
  upsert(record: DeviceRecord): void;
  remove(deviceId: string): boolean;
}

interface DevicesFile {
  version: 1;
  devices: DeviceRecord[];
}

function isDeviceRecord(value: unknown): value is DeviceRecord {
  if (typeof value !== 'object' || value === null) return false;
  const r = value as Record<string, unknown>;
  return ['deviceId', 'deviceName', 'tokenHash', 'pairedAt', 'lastSeenAt'].every((f) => typeof r[f] === 'string');
}

export function createFileDeviceStore(dataDir: string): DeviceStore {
  const path = join(dataDir, 'devices.json');

  const read = (): DeviceRecord[] => {
    const data = readJsonFile(path);
    if (data === undefined) return [];
    const devices = (data as Partial<DevicesFile>).devices;
    if (!Array.isArray(devices)) throw new Error(`${path} is corrupt: missing "devices" array`);
    return devices.filter(isDeviceRecord);
  };

  const write = (devices: DeviceRecord[]): void => {
    ensureDataDir(dataDir);
    const file: DevicesFile = { version: 1, devices };
    writePrivateFile(path, `${JSON.stringify(file, null, 2)}\n`);
  };

  return {
    list: read,
    get: (deviceId) => read().find((d) => d.deviceId === deviceId),
    upsert(record) {
      write([...read().filter((d) => d.deviceId !== record.deviceId), record]);
    },
    remove(deviceId) {
      const devices = read();
      const remaining = devices.filter((d) => d.deviceId !== deviceId);
      if (remaining.length === devices.length) return false;
      write(remaining);
      return true;
    },
  };
}
