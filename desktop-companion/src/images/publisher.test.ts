import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { createLayoutPublisher } from './publisher.ts';
import { NO_IMAGES } from './resolver.ts';
import type { ProfileImages } from './resolver.ts';
import type { ProfileConfig } from '../config.ts';

const config = (name: string) => ({ name, columns: 1, rows: 1, pages: [] }) as unknown as ProfileConfig;
const imagesFor = (tag: string): ProfileImages => ({ byKey: new Map([['k', tag]]), byHash: new Map() });

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe('createLayoutPublisher', () => {
  it('applies once, with images, when they resolve in time', async () => {
    const applied: string[] = [];
    const p = createLayoutPublisher({
      resolve: async (c) => imagesFor(c.name),
      apply: (c, i) => applied.push(`${c.name}:${i.byKey.get('k') ?? '-'}`),
      logger: { warn() {} },
      timeoutMs: 1000,
    });
    await p.publish(config('a'));
    assert.deepEqual(applied, ['a:a']);
  });

  it('applies without images after the timeout, then again when they arrive', async () => {
    const applied: string[] = [];
    const slow = deferred<ProfileImages>();
    const p = createLayoutPublisher({
      resolve: () => slow.promise,
      apply: (c, i) => applied.push(`${c.name}:${i.byKey.get('k') ?? '-'}`),
      logger: { warn() {} },
      timeoutMs: 20,
    });
    await p.publish(config('a'));
    assert.deepEqual(applied, ['a:-']);
    slow.resolve(imagesFor('late'));
    await p.idle();
    assert.deepEqual(applied, ['a:-', 'a:late']);
  });

  it('a newer publish supersedes a slower older one', async () => {
    const applied: string[] = [];
    const first = deferred<ProfileImages>();
    const second = deferred<ProfileImages>();
    const queue = [first, second];
    const p = createLayoutPublisher({
      resolve: () => queue.shift()!.promise,
      apply: (c, i) => applied.push(`${c.name}:${i.byKey.get('k') ?? '-'}`),
      logger: { warn() {} },
      timeoutMs: 1000,
    });
    const one = p.publish(config('old'));
    const two = p.publish(config('new'));
    second.resolve(imagesFor('new'));
    await two;
    first.resolve(imagesFor('old'));
    await one;
    assert.deepEqual(applied, ['new:new']);
  });

  it('falls back to no images when resolution throws', async () => {
    const applied: ProfileImages[] = [];
    const warnings: string[] = [];
    const p = createLayoutPublisher({
      resolve: async () => {
        throw new Error('kaput');
      },
      apply: (_c, i) => applied.push(i),
      logger: { warn: (m) => warnings.push(m) },
    });
    await p.publish(config('a'));
    assert.deepEqual(applied, [NO_IMAGES]);
    assert.match(warnings[0] ?? '', /kaput/);
  });
});
