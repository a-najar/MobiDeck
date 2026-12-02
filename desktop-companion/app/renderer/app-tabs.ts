// The window's top-level tablist (Deck, Touch strip, Phones, Transfer, Webcam, Settings): roving
// tabindex, ←/→/Home/End, ⌘/Ctrl+1…6 and Ctrl+Tab, `[data-goto-tab]` links, tab icons, and the Deck
// tab's "Auto-switch" disclosure. Panels are `#<name>-view`; buttons are `#tab-<name>`.
// The rules themselves live in app-tabs-model.ts (unit-tested).

import { TABS, adjacentTab, isTabName, tabForShortcut, tabTitle, visibleTabs } from './app-tabs-model.ts';
import type { TabKey, TabName } from './app-tabs-model.ts';

export interface AppTabsDeps {
  isMac: boolean;
  icon(name: string): SVGSVGElement | undefined;
  /** Called after the panels switched (also for the first, initial tab). */
  onChange(tab: TabName): void;
  /** True while something owns the keyboard (a dialog or the key popover). */
  blocked(): boolean;
}

export interface AppTabs {
  current(): TabName;
  /** Switches tabs. `focusTab`: move focus to the tab button (keyboard switches). */
  show(tab: TabName, focusTab?: boolean): void;
  /** True once the user (or a goto link) picked a tab: the landing choice must not override it. */
  chosen(): boolean;
}

function byId<T extends HTMLElement = HTMLElement>(id: string): T {
  const node = document.getElementById(id);
  if (!node) throw new Error(`#${id} missing`);
  return node as T;
}

const TAB_KEYS: readonly string[] = ['ArrowLeft', 'ArrowRight', 'Home', 'End'];

export function initAppTabs(deps: AppTabsDeps): AppTabs {
  const visible = visibleTabs(deps.isMac);
  let current: TabName = 'deck';
  let picked = false;

  // Icons from icons.ts (the same line icons the phone uses) for every [data-icon] in the shell.
  for (const node of document.querySelectorAll<HTMLElement>('[data-icon]')) {
    const svg = deps.icon(node.dataset['icon'] ?? '');
    if (svg) node.replaceChildren(svg);
  }

  for (const tab of TABS) {
    const button = byId(`tab-${tab.name}`);
    button.hidden = !visible.includes(tab.name);
    button.title = tabTitle(tab.name, deps.isMac);
    button.addEventListener('click', () => {
      picked = true;
      show(tab.name);
    });
    button.addEventListener('keydown', (event) => {
      if (!TAB_KEYS.includes(event.key)) return;
      event.preventDefault();
      picked = true;
      show(adjacentTab(current, visible, event.key as TabKey), true);
    });
  }

  function show(next: TabName, focusTab = false): void {
    const previousPanel = byId(`${current}-view`);
    const focusWasInPanel = previousPanel.contains(document.activeElement);
    current = next;
    for (const tab of TABS) {
      const selected = tab.name === next;
      const button = byId(`tab-${tab.name}`);
      button.setAttribute('aria-selected', String(selected));
      button.tabIndex = selected ? 0 : -1;
      byId(`${tab.name}-view`).hidden = !selected;
    }
    const button = byId(`tab-${next}`);
    if (focusTab || focusWasInPanel) button.focus();
    button.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    deps.onChange(next);
  }

  document.addEventListener('keydown', (event) => {
    if (event.defaultPrevented || deps.blocked()) return;
    if ((event.target as HTMLElement | null)?.closest?.('.recorder')) return; // the shortcut recorder captures ⌘1
    const tab = tabForShortcut(event, deps.isMac, current, visible);
    if (!tab) return;
    event.preventDefault();
    picked = true;
    show(tab, true);
  });

  // "[Pair a phone]"-style links: switch tabs, then bring the section into view and focus its title.
  document.addEventListener('click', (event) => {
    const link = (event.target as HTMLElement | null)?.closest?.<HTMLElement>('[data-goto-tab]');
    const tab = link?.dataset['gotoTab'];
    if (!link || !isTabName(tab)) return;
    picked = true;
    show(tab);
    const section = link.dataset['gotoSection'] ? document.getElementById(link.dataset['gotoSection']) : null;
    if (!section || section.hidden) return byId(`tab-${tab}`).focus();
    section.scrollIntoView({ block: 'start' });
    (section.querySelector<HTMLElement>('.card-title') ?? section).focus({ preventScroll: true });
  });

  // Deck › page bar › "Auto-switch": shows or hides the follow-the-app panel.
  const followToggle = byId('follow-toggle');
  const followPanel = byId('follow-panel');
  followToggle.addEventListener('click', () => {
    const open = followToggle.getAttribute('aria-expanded') !== 'true';
    followToggle.setAttribute('aria-expanded', String(open));
    followPanel.hidden = !open;
  });

  show('deck');
  return { current: () => current, show, chosen: () => picked };
}
