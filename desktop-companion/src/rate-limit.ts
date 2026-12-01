// Sliding one-second window: at most `limit` accepted events in any 1000 ms span.
// Rejected events are not recorded, so a client that backs off recovers within a second.

export interface RateLimiter {
  tryAcquire(): boolean;
}

export function createSlidingWindowLimiter(limit: number, windowMs = 1000, now: () => number = Date.now): RateLimiter {
  const accepted: number[] = [];
  return {
    tryAcquire() {
      const t = now();
      while (accepted.length > 0 && (accepted[0] as number) <= t - windowMs) accepted.shift();
      if (accepted.length >= limit) return false;
      accepted.push(t);
      return true;
    },
  };
}
