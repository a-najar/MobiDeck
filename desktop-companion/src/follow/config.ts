// v1.4 follow-the-frontmost-app: the `followApps` block of profile.json — types and PURE
// validation. The watcher that emits `showPage` lives in follow/service.ts (track T3).

import type { ValidationError } from '../actions/validate.ts';

export const FOLLOW_LIMITS = {
  maxApps: 100,
  maxMatch: 256,
} as const;

export interface FollowAppEntry {
  /** App name, macOS bundle id, or Windows exe name — matched case-insensitively (like touchStrip.apps). */
  match: string;
  page: string;
}

export interface FollowAppsConfig {
  /** Default true. The phone can still opt out on its side. */
  enabled: boolean;
  apps: FollowAppEntry[];
  /** Page to show for apps that have no entry; absent → stay on the current page. */
  defaultPage?: string;
}

type Raw = Record<string, unknown>;

function isRecord(value: unknown): value is Raw {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

// eslint-disable-next-line no-control-regex
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

/** `pageIds`: every page id of the profile (hidden folder pages are valid targets too). */
export function validateFollowApps(value: unknown, path: string, pageIds: ReadonlySet<string>, errors: ValidationError[]): FollowAppsConfig | undefined {
  const before = errors.length;
  if (!isRecord(value)) {
    errors.push({ path, message: 'must be an object like { "apps": [ { "match": "Safari", "page": "browser" } ] }' });
    return undefined;
  }
  const enabled = value['enabled'] ?? true;
  if (typeof enabled !== 'boolean') errors.push({ path: `${path}.enabled`, message: 'must be true or false' });

  const appsRaw = value['apps'] ?? [];
  const apps: FollowAppEntry[] = [];
  if (!Array.isArray(appsRaw) || appsRaw.length > FOLLOW_LIMITS.maxApps) {
    errors.push({ path: `${path}.apps`, message: `must be an array of at most ${FOLLOW_LIMITS.maxApps} entries` });
  } else {
    const seen = new Set<string>();
    appsRaw.forEach((entry, i) => {
      const at = `${path}.apps[${i}]`;
      if (!isRecord(entry)) return errors.push({ path: at, message: 'must be an object { "match": "...", "page": "..." }' });
      const match = entry['match'];
      if (typeof match !== 'string' || match.trim().length === 0 || match.length > FOLLOW_LIMITS.maxMatch || CONTROL_CHARS.test(match)) {
        errors.push({ path: `${at}.match`, message: `must be a non-empty string of at most ${FOLLOW_LIMITS.maxMatch} chars` });
      } else if (seen.has(match.toLowerCase())) {
        errors.push({ path: `${at}.match`, message: `duplicate app "${match}"` });
      } else seen.add(match.toLowerCase());
      const page = entry['page'];
      if (typeof page !== 'string' || !pageIds.has(page)) errors.push({ path: `${at}.page`, message: 'must be the id of a page of this profile' });
      if (typeof match === 'string' && typeof page === 'string') apps.push({ match, page });
    });
  }

  const defaultPage = value['defaultPage'];
  if (defaultPage !== undefined && (typeof defaultPage !== 'string' || !pageIds.has(defaultPage))) {
    errors.push({ path: `${path}.defaultPage`, message: 'must be the id of a page of this profile' });
  }
  if (errors.length !== before) return undefined;
  const config: FollowAppsConfig = { enabled: enabled as boolean, apps };
  if (defaultPage !== undefined) config.defaultPage = defaultPage as string;
  return config;
}
