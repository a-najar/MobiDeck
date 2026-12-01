// A clock key: the time as the label, the date as the caption. PURE (time is a parameter).
// English day/month names on purpose: the phone may use another locale than the computer, and a
// fixed form keeps the 24-character caption predictable.

import type { KeyStateUpdate } from '../../keystate/hub.ts';
import type { ClockFormat } from '../config.ts';

const DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

const two = (n: number): string => String(n).padStart(2, '0');

export function formatClock(date: Date, format: ClockFormat = '24h', seconds = false): { time: string; date: string } {
  const h = date.getHours();
  const tail = `${two(date.getMinutes())}${seconds ? `:${two(date.getSeconds())}` : ''}`;
  const time = format === '12h' ? `${h % 12 === 0 ? 12 : h % 12}:${tail} ${h < 12 ? 'AM' : 'PM'}` : `${two(h)}:${tail}`;
  return { time, date: `${DAYS[date.getDay()]} ${date.getDate()} ${MONTHS[date.getMonth()]}` };
}

export function clockOverride(id: string, now: Date, format?: ClockFormat, seconds?: boolean): KeyStateUpdate {
  const text = formatClock(now, format, seconds);
  return { id, label: text.time, caption: text.date };
}

/** Ms until the shown text can next change (the next second or minute), so the key flips on time. */
export function msUntilNextTick(now: Date, seconds: boolean): number {
  const ms = now.getMilliseconds();
  return seconds ? 1000 - ms : (60 - now.getSeconds()) * 1000 - ms;
}
