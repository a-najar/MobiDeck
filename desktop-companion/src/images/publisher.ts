// Publishes a profile together with its images without letting slow icon extraction hold the
// layout back: wait up to `timeoutMs` for the images; if they're late, apply the profile
// without images now and again with them when they arrive. A newer publish supersedes an
// older one, so a stale resolution never overwrites a fresher profile.

import type { ProfileConfig } from '../config.ts';
import { NO_IMAGES } from './resolver.ts';
import type { ProfileImages } from './resolver.ts';

export const IMAGE_WAIT_MS = 3_000;

export interface LayoutPublisherOptions {
  resolve(config: ProfileConfig): Promise<ProfileImages>;
  apply(config: ProfileConfig, images: ProfileImages): void;
  logger: { warn(message: string): void };
  timeoutMs?: number;
}

export interface LayoutPublisher {
  /** Resolves once the profile has been applied (with images, or without them after the timeout). */
  publish(config: ProfileConfig): Promise<void>;
  /** Settles when the latest publish has applied its final state (tests, shutdown). */
  idle(): Promise<void>;
}

export function createLayoutPublisher(options: LayoutPublisherOptions): LayoutPublisher {
  const timeoutMs = options.timeoutMs ?? IMAGE_WAIT_MS;
  let generation = 0;
  let latest: Promise<unknown> = Promise.resolve();

  return {
    publish(config) {
      const mine = ++generation;
      const resolved = options.resolve(config).catch((error: unknown) => {
        options.logger.warn(`Could not load key images (${(error as Error).message}); showing keys without images.`);
        return NO_IMAGES;
      });
      latest = resolved;
      return new Promise<void>((done) => {
        let appliedEarly = false;
        const timer = setTimeout(() => {
          appliedEarly = true;
          if (mine === generation) options.apply(config, NO_IMAGES);
          done();
        }, timeoutMs);
        void resolved.then((images) => {
          clearTimeout(timer);
          if (mine === generation) options.apply(config, images);
          if (!appliedEarly) done();
        });
      });
    },
    async idle() {
      await latest;
    },
  };
}
