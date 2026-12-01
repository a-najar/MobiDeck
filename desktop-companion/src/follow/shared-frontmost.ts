// One frontmost-app watcher, many listeners (track T3).
//
// The Touch strip and follow-the-frontmost-app both need to know which app is in front. A
// FrontmostSource has exactly one listener and spawns one helper process, so the companion wraps
// the single real source in this hub and hands each consumer its own subscriber. The real source
// runs while at least one subscriber is started.
//
// A subscriber that starts while the source already knows the frontmost app gets that app replayed
// on the next microtask (never synchronously: the server starts watchers while it is still in the
// middle of authenticating a phone, before it sent `welcome`).

import type { FrontmostApp, FrontmostSource } from '../strip/frontmost.ts';

export interface FrontmostHub {
  /** A new independent subscriber, or undefined when there is no real source (unsupported OS). */
  subscriber(): FrontmostSource | undefined;
}

export function createFrontmostHub(source: FrontmostSource | undefined): FrontmostHub {
  const active = new Set<{ listener: (app: FrontmostApp) => void }>();
  let current: FrontmostApp | undefined;
  let running = false;

  const onChange = (app: FrontmostApp): void => {
    current = app;
    for (const sub of [...active]) sub.listener(app);
  };

  const sync = (): void => {
    const want = active.size > 0;
    if (want === running || !source) return;
    running = want;
    if (want) source.start(onChange);
    else source.stop(); // keep `current`: the source itself won't re-report an unchanged app
  };

  return {
    subscriber() {
      if (!source) return undefined;
      let entry: { listener: (app: FrontmostApp) => void } | undefined;
      return {
        start(listener) {
          if (entry) active.delete(entry);
          const mine = { listener };
          entry = mine;
          active.add(mine);
          sync();
          const known = current;
          if (known) {
            queueMicrotask(() => {
              // Skip when a newer app already arrived (and was delivered) in the meantime.
              if (entry === mine && active.has(mine) && current === known) mine.listener(known);
            });
          }
        },
        stop() {
          if (entry) active.delete(entry);
          entry = undefined;
          sync();
        },
      };
    },
  };
}
