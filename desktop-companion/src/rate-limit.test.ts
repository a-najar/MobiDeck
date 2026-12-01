import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { createSlidingWindowLimiter } from './rate-limit.ts';

describe('createSlidingWindowLimiter', () => {
  it('allows 20 per second and refills as the window slides', () => {
    let t = 0;
    const limiter = createSlidingWindowLimiter(20, 1000, () => t);
    for (let i = 0; i < 20; i++) assert.ok(limiter.tryAcquire());
    assert.ok(!limiter.tryAcquire());
    t = 999;
    assert.ok(!limiter.tryAcquire());
    t = 1000;
    assert.ok(limiter.tryAcquire());
  });
});
