// v1.4 pairing link for the QR code (PROTOCOL.md "Pairing link"): build on the desktop, and a
// strict parser that mirrors the phone's (used by tests to keep both sides in step). PURE.

export const PAIRING_URI_PREFIX = 'mobideck://pair?';
export const MAX_PAIRING_HOSTS = 4;
export const MAX_PAIRING_NAME = 64;

export interface PairingLink {
  hosts: string[];
  port: number;
  serverId: string;
  serverName: string;
  code: string;
}

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const IPV4_RE = /^(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(\.(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}$/;
const DNS_RE = /^(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\.?$/;
const CODE_RE = /^[0-9]{6}$/;
// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

export function isPairingHost(host: string): boolean {
  return IPV4_RE.test(host) || (DNS_RE.test(host) && !/^[0-9.]+$/.test(host));
}

export function buildPairingUri(link: PairingLink): string {
  const params = new URLSearchParams();
  params.append('v', '1');
  for (const host of link.hosts.slice(0, MAX_PAIRING_HOSTS)) params.append('host', host);
  params.append('port', String(link.port));
  params.append('id', link.serverId);
  params.append('name', link.serverName.slice(0, MAX_PAIRING_NAME));
  params.append('code', link.code);
  return `${PAIRING_URI_PREFIX}${params.toString().replace(/\+/g, '%20')}`;
}

/** Undefined for anything that isn't a valid link — the link is rejected as a whole. */
export function parsePairingUri(uri: string): PairingLink | undefined {
  if (!uri.startsWith(PAIRING_URI_PREFIX) || uri.length > 2048) return undefined;
  let params: URLSearchParams;
  try {
    params = new URLSearchParams(uri.slice(PAIRING_URI_PREFIX.length));
  } catch {
    return undefined;
  }
  const single = (name: string): string | undefined => {
    const all = params.getAll(name);
    return all.length === 1 ? all[0] : undefined;
  };
  if (single('v') !== '1') return undefined;
  const hosts = params.getAll('host');
  if (hosts.length < 1 || hosts.length > MAX_PAIRING_HOSTS || !hosts.every(isPairingHost)) return undefined;
  const portText = single('port');
  if (portText === undefined || !/^[0-9]{1,5}$/.test(portText)) return undefined;
  const port = Number(portText);
  if (port < 1 || port > 65535) return undefined;
  const serverId = single('id');
  if (serverId === undefined || !UUID_RE.test(serverId)) return undefined;
  const serverName = single('name');
  if (serverName === undefined || serverName.trim().length === 0 || serverName.length > MAX_PAIRING_NAME || CONTROL_CHARS.test(serverName)) return undefined;
  const code = single('code');
  if (code === undefined || !CODE_RE.test(code)) return undefined;
  return { hosts, port, serverId, serverName, code };
}
