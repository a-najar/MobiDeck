// The real OS readers for live keys and toggles on this computer. Only companion.ts calls this;
// tests build LiveDeps from fakes instead.

import type { CommandExecutor } from '../actions/executor.ts';
import type { Platform } from '../actions/types.ts';
import type { ImageLoader } from '../images/resolver.ts';
import { meetingToggleBackends, systemMeetingState } from './meeting.ts';
import { runForOutput } from './process.ts';
import type { OutputRunner } from './process.ts';
import type { LiveDeps } from './service.ts';
import { systemBatteryReader } from './sources/battery.ts';
import { readCpuTimes } from './sources/cpu.ts';
import { systemMemoryReader } from './sources/memory.ts';
import { systemNowPlaying } from './sources/now-playing.ts';
import { systemUnreadMail } from './sources/unread-mail.ts';
import { systemToggleBackends } from './toggles.ts';

export interface SystemLiveOptions {
  platform: Platform;
  executor: CommandExecutor;
  /** Converts artwork to a ≤ 256 px PNG (the same loader key images use). */
  imageLoader?: ImageLoader;
  run?: OutputRunner;
  logger?: { warn(message: string): void };
}

export function systemLiveDeps(options: SystemLiveOptions): LiveDeps {
  const { platform, executor } = options;
  const run = options.run ?? runForOutput;
  const nowPlaying = systemNowPlaying(platform, run, options.imageLoader);
  const unreadMail = systemUnreadMail(platform, run);
  return {
    executor,
    sources: {
      cpuTimes: readCpuTimes,
      memory: systemMemoryReader(platform, run),
      battery: systemBatteryReader(platform, run),
      ...(nowPlaying ? { nowPlaying } : {}),
      ...(unreadMail ? { unreadMail } : {}),
    },
    toggles: {
      ...systemToggleBackends({ platform, run, executor }),
      ...meetingToggleBackends(platform, executor, systemMeetingState(platform, run)),
    },
    ...(options.logger ? { logger: options.logger } : {}),
  };
}
