// The window's six top-level tabs, as pure data and functions (no DOM), so the keyboard rules and
// the landing-tab choice are unit-tested (app/app-tabs.test.ts). app-tabs.ts applies them to the page.

export const TAB_NAMES = ['deck', 'strip', 'phones', 'transfer', 'webcam', 'settings'] as const;
export type TabName = (typeof TAB_NAMES)[number];

export interface TabInfo {
  name: TabName;
  label: string;
  /** A name from icons.ts. */
  icon: string;
}

/** Fixed order: the ⌘1…⌘6 shortcuts never renumber, even when a tab is hidden. */
export const TABS: readonly TabInfo[] = [
  { name: 'deck', label: 'Deck', icon: 'grid' },
  { name: 'strip', label: 'Touch strip', icon: 'fn' },
  { name: 'phones', label: 'Phones', icon: 'phone' },
  { name: 'transfer', label: 'Transfer', icon: 'share' },
  { name: 'webcam', label: 'Webcam', icon: 'camera' },
  { name: 'settings', label: 'Settings', icon: 'settings' },
];

export function isTabName(value: unknown): value is TabName {
  return typeof value === 'string' && (TAB_NAMES as readonly string[]).includes(value);
}

/**
 * The tab the window opens on: Phones while no phone is paired (pairing is the first job), else
 * Deck. Undefined while the companion is still starting, because the device list is not known yet.
 */
export function landingTab(status: string, deviceCount: number): TabName | undefined {
  if (status === 'starting') return undefined;
  return deviceCount === 0 ? 'phones' : 'deck';
}

/** Tabs that can be shown: the Webcam tab exists only on macOS (the camera extension is Mac-only). */
export function visibleTabs(isMac: boolean): TabName[] {
  return TAB_NAMES.filter((name) => name !== 'webcam' || isMac);
}

export type TabKey = 'ArrowLeft' | 'ArrowRight' | 'Home' | 'End';

/** Roving-tabindex movement inside a tablist (wraps at the ends; hidden tabs are skipped). */
export function adjacentTab<T extends string>(current: T, visible: readonly T[], key: TabKey): T {
  if (visible.length === 0) return current;
  if (key === 'Home') return visible[0]!;
  if (key === 'End') return visible[visible.length - 1]!;
  const index = visible.indexOf(current);
  if (index < 0) return visible[0]!;
  const step = key === 'ArrowRight' ? 1 : -1;
  return visible[(index + step + visible.length) % visible.length]!;
}

export interface ShortcutKey {
  key: string;
  metaKey: boolean;
  ctrlKey: boolean;
  altKey: boolean;
  shiftKey: boolean;
}

/**
 * ⌘1…⌘6 on macOS, Ctrl+1…Ctrl+6 elsewhere; Ctrl+Tab / Ctrl+Shift+Tab cycle. Undefined when the
 * keys are not a tab shortcut (or name a hidden tab).
 */
export function tabForShortcut(event: ShortcutKey, isMac: boolean, current: TabName, visible: readonly TabName[]): TabName | undefined {
  if (event.altKey) return undefined;
  if (event.key === 'Tab' && event.ctrlKey && !event.metaKey) return adjacentTab(current, visible, event.shiftKey ? 'ArrowLeft' : 'ArrowRight');
  const primary = isMac ? event.metaKey && !event.ctrlKey : event.ctrlKey && !event.metaKey;
  if (!primary || event.shiftKey || !/^[1-6]$/.test(event.key)) return undefined;
  const tab = TABS[Number(event.key) - 1]!.name;
  return visible.includes(tab) ? tab : undefined;
}

/** "Deck (⌘1)" on macOS, "Deck (Ctrl+1)" elsewhere: the tooltip that teaches the shortcut. */
export function tabTitle(name: TabName, isMac: boolean): string {
  const index = TABS.findIndex((t) => t.name === name);
  const label = TABS[index]!.label;
  return `${label} (${isMac ? '⌘' : 'Ctrl+'}${index + 1})`;
}
