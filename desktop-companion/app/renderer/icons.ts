// Monochrome line icons for the v1.3 icon names (PROTOCOL.md): 24×24 viewBox, drawn with a 2px
// round stroke in currentColor, no fills — the same names the phone draws. DATA ONLY (no DOM), so
// app/icons.test.ts can check that every protocol name has an icon.

import type { IconName } from '../../src/icons.ts';

/** A circle as path data (so every icon is just a list of paths). */
const c = (cx: number, cy: number, r: number): string => `M${cx - r} ${cy}a${r} ${r} 0 1 0 ${2 * r} 0a${r} ${r} 0 1 0 ${-2 * r} 0`;

const SPEAKER = 'M11 5 6 9H2v6h4l5 4z';
const WINDOW = 'M3 5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z';
const COPY = ['M10 8h9a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-9a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2z', 'M4 16a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2'];
const MIC = ['M9 5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0z', 'M5 10v1a7 7 0 0 0 14 0v-1', 'M12 18v4'];
const CAMERA = 'M3 8a2 2 0 0 1 2-2h2l2-3h6l2 3h2a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z';
const PHONE = 'M22 16.9v3a2 2 0 0 1-2.2 2 19.8 19.8 0 0 1-8.6-3.1 19.5 19.5 0 0 1-6-6A19.8 19.8 0 0 1 2.1 4.2 2 2 0 0 1 4.1 2h3a2 2 0 0 1 2 1.7c.1.9.4 1.8.7 2.7a2 2 0 0 1-.5 2.1L8 9.8a16 16 0 0 0 6 6l1.3-1.3a2 2 0 0 1 2.1-.4c.9.3 1.8.6 2.7.7a2 2 0 0 1 1.7 2z';
const BELL = ['M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9', 'M10.3 21a1.9 1.9 0 0 0 3.4 0'];
const CLIPBOARD = ['M9 4H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2h-2', 'M9 2h6v4H9z'];
const BATTERY = 'M4 7h13a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2z';
const rays = (inner: number, outer: number): string[] => {
  const out: string[] = [];
  for (let i = 0; i < 8; i++) {
    const a = (i * Math.PI) / 4;
    const f = (n: number): string => (Math.round(n * 100) / 100).toString();
    out.push(`M${f(12 + inner * Math.cos(a))} ${f(12 + inner * Math.sin(a))}L${f(12 + outer * Math.cos(a))} ${f(12 + outer * Math.sin(a))}`);
  }
  return out;
};

export const ICON_PATHS: Readonly<Record<IconName, readonly string[]>> = {
  // media
  'play-pause': ['M3 6v12l8-6z', 'M15 6v12', 'M20 6v12'],
  play: ['M7 4v16l13-8z'],
  pause: ['M8 5v14', 'M16 5v14'],
  stop: ['M7 6h10a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z'],
  previous: ['M19 5v14l-10-7z', 'M5 5v14'],
  next: ['M5 5v14l10-7z', 'M19 5v14'],
  rewind: ['M11 6v12l-8-6z', 'M21 6v12l-8-6z'],
  'fast-forward': ['M13 6v12l8-6z', 'M3 6v12l8-6z'],
  shuffle: ['M3 7h3c4 0 6 10 10 10h5', 'M18 14l3 3-3 3', 'M3 17h3c1.6 0 2.9-1.6 4-3.5', 'M14 10.5C15 8.6 16.4 7 18 7h3', 'M18 4l3 3-3 3'],
  repeat: ['M17 2l4 4-4 4', 'M3 11V9a3 3 0 0 1 3-3h15', 'M7 22l-4-4 4-4', 'M21 13v2a3 3 0 0 1-3 3H3'],
  // audio
  volume: [SPEAKER, 'M15.5 8.5a5 5 0 0 1 0 7', 'M19 5a10 10 0 0 1 0 14'],
  'volume-down': [SPEAKER, 'M16 12h6'],
  'volume-up': [SPEAKER, 'M16 12h6', 'M19 9v6'],
  mute: [SPEAKER, 'M16 9l6 6', 'M22 9l-6 6'],
  mic: MIC,
  'mic-off': [...MIC, 'M3 3l18 18'],
  // display
  brightness: [c(12, 12, 4), ...rays(6.5, 9)],
  'brightness-down': [c(12, 12, 4), ...rays(7.5, 7.6)],
  'brightness-up': [c(12, 12, 3.5), ...rays(6, 10)],
  screenshot: ['M3 7V5a2 2 0 0 1 2-2h2', 'M17 3h2a2 2 0 0 1 2 2v2', 'M21 17v2a2 2 0 0 1-2 2h-2', 'M7 21H5a2 2 0 0 1-2-2v-2', c(12, 12, 3)],
  window: [WINDOW, 'M3 9h18'],
  grid: ['M4 4h6v6H4z', 'M14 4h6v6h-6z', 'M4 14h6v6H4z', 'M14 14h6v6h-6z'],
  'mission-control': ['M3 4h8v7H3z', 'M13 4h8v7h-8z', 'M3 14h18v6H3z'],
  // system
  escape: ['M9 4H4v5', 'M4 4l8 8', 'M14 4h4a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-4'],
  lock: ['M6 11h12a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1v-8a1 1 0 0 1 1-1z', 'M8 11V7a4 4 0 0 1 8 0v4'],
  sleep: ['M21 12.8A9 9 0 1 1 11.2 3a7 7 0 0 0 9.8 9.8z'],
  power: ['M12 2v10', 'M18.4 6.6a9 9 0 1 1-12.8 0'],
  settings: ['M3 6h12', 'M19 6h2', c(17, 6, 2), 'M3 12h4', 'M11 12h10', c(9, 12, 2), 'M3 18h10', 'M17 18h4', c(15, 18, 2)],
  search: [c(11, 11, 7), 'M21 21l-4.3-4.3'],
  keyboard: ['M2 6a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2z', 'M6 8h.01', 'M10 8h.01', 'M14 8h.01', 'M18 8h.01', 'M6 12h.01', 'M10 12h.01', 'M14 12h.01', 'M18 12h.01', 'M7 16h10'],
  emoji: [c(12, 12, 10), 'M8 14s1.5 2 4 2 4-2 4-2', 'M9 9h.01', 'M15 9h.01'],
  fn: ['M4 20V9a3 3 0 0 1 3-3h2', 'M3 12h6', 'M13 20v-8', 'M13 14a3 3 0 0 1 6 0v6'],
  // web / files
  globe: [c(12, 12, 10), 'M2 12h20', 'M12 2a15.3 15.3 0 0 1 4 10 15.3 15.3 0 0 1-4 10 15.3 15.3 0 0 1-4-10 15.3 15.3 0 0 1 4-10z'],
  back: ['M19 12H5', 'M12 19l-7-7 7-7'],
  forward: ['M5 12h14', 'M12 5l7 7-7 7'],
  reload: ['M21 12a9 9 0 1 1-2.6-6.4', 'M21 3v6h-6'],
  'new-tab': [WINDOW, 'M12 8v8', 'M8 12h8'],
  close: ['M18 6 6 18', 'M6 6l12 12'],
  home: ['M3 10l9-7 9 7v10a2 2 0 0 1-2 2h-4v-7H9v7H5a2 2 0 0 1-2-2z'],
  link: ['M10 13a5 5 0 0 0 7.5.5l3-3a5 5 0 0 0-7-7l-1.7 1.7', 'M14 11a5 5 0 0 0-7.5-.5l-3 3a5 5 0 0 0 7 7l1.7-1.7'],
  folder: ['M3 6a2 2 0 0 1 2-2h4l2 3h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z'],
  file: ['M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z', 'M14 2v6h6'],
  download: ['M12 3v12', 'M7 10l5 5 5-5', 'M5 21h14'],
  // edit
  copy: COPY,
  paste: CLIPBOARD,
  cut: [c(6, 6, 3), c(6, 18, 3), 'M20 4 8.1 15.9', 'M14.5 14.5 20 20', 'M8.1 8.1 12 12'],
  undo: ['M9 14 4 9l5-5', 'M4 9h11a5 5 0 0 1 0 10h-3'],
  redo: ['M15 14l5-5-5-5', 'M20 9H9a5 5 0 0 0 0 10h3'],
  bold: ['M7 4h7a4 4 0 0 1 0 8H7z', 'M7 12h8a4 4 0 0 1 0 8H7z'],
  italic: ['M19 4h-9', 'M14 20H5', 'M15 4 9 20'],
  underline: ['M6 4v6a6 6 0 0 0 12 0V4', 'M4 21h16'],
  checklist: ['M3 6l2 2 3-3', 'M3 14l2 2 3-3', 'M12 7h9', 'M12 15h9'],
  comment: ['M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z'],
  duplicate: [...COPY, 'M14.5 11.5v6', 'M11.5 14.5h6'],
  // dev
  terminal: ['M4 17l6-6-6-6', 'M12 19h8'],
  code: ['M16 18l6-6-6-6', 'M8 6l-6 6 6 6'],
  run: [c(12, 12, 10), 'M10 8v8l6-4z'],
  debug: ['M12 20a5 5 0 0 1-5-5v-4a5 5 0 0 1 10 0v4a5 5 0 0 1-5 5z', 'M12 20v-9', 'M3 13h4', 'M17 13h4', 'M4 8l3 2', 'M20 8l-3 2', 'M4 19l3-2', 'M20 19l-3-2', 'M9 6.5 7.5 4', 'M15 6.5 16.5 4'],
  split: [WINDOW, 'M12 3v18'],
  clear: ['M20 20H7l-4-4a1.4 1.4 0 0 1 0-2L13 4a1.4 1.4 0 0 1 2 0l5 5a1.4 1.4 0 0 1 0 2l-9 9', 'M9 10l6 6'],
  // comms
  message: ['M21 12a8 8 0 0 1-11.6 7.1L3 21l1.9-6.4A8 8 0 1 1 21 12z'],
  mail: ['M3 6a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z', 'M3 7l9 6 9-6'],
  camera: [CAMERA, c(12, 13, 4)],
  record: [c(12, 12, 9), c(12, 12, 4)],
  phone: [PHONE],
  // generic
  star: ['M12 2l3.1 6.3 6.9 1-5 4.9 1.2 6.8L12 17.8 5.8 21l1.2-6.8-5-4.9 6.9-1z'],
  heart: ['M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8l1 1.1L12 21l7.8-7.5 1-1.1a5.5 5.5 0 0 0 0-7.8z'],
  bolt: ['M13 2 3 14h9l-1 8 10-12h-9z'],
  bell: BELL,
  text: ['M4 7V4h16v3', 'M9 20h6', 'M12 4v16'],
  command: ['M15 6v12a3 3 0 1 0 3-3H6a3 3 0 1 0 3 3V6a3 3 0 1 0-3 3h12a3 3 0 1 0-3-3'],
  // v1.4 live
  cpu: ['M8 6h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2z', 'M10 10h4v4h-4z', 'M9 2v4M15 2v4M9 18v4M15 18v4M2 9h4M2 15h4M18 9h4M18 15h4'],
  memory: ['M4 7h16a1 1 0 0 1 1 1v7a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V8a1 1 0 0 1 1-1z', 'M7 10v3M11 10v3M15 10v3', 'M6 16v3M10 16v3M14 16v3M18 16v3'],
  battery: [BATTERY, 'M22 11v2', 'M6 10v4M9.5 10v4'],
  'battery-charging': [BATTERY, 'M22 11v2', 'M11 9l-2 3h3l-2 3'],
  clock: [c(12, 12, 9), 'M12 7v5l3 2'],
  calendar: ['M5 5h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z', 'M3 10h18', 'M8 3v4M16 3v4'],
  timer: [c(12, 13, 8), 'M12 13V9', 'M10 2h4', 'M12 2v3'],
  music: ['M9 18V5l11-2v13', c(6, 18, 3), c(17, 16, 3)],
  // v1.4 meeting
  'camera-off': [CAMERA, c(12, 13, 4), 'M3 3l18 18'],
  hand: ['M7 13V6.5a1.5 1.5 0 0 1 3 0V11', 'M10 11V4.5a1.5 1.5 0 0 1 3 0V11', 'M13 11V5.5a1.5 1.5 0 0 1 3 0V12', 'M16 12V8.5a1.5 1.5 0 0 1 3 0V15a6 6 0 0 1-6 6h-1a6 6 0 0 1-4.6-2.2L4.3 15.2a1.5 1.5 0 0 1 2.3-1.9L7 14'],
  'phone-off': [PHONE, 'M3 3l18 18'],
  'bell-off': [...BELL, 'M3 3l18 18'],
  coffee: ['M5 8h12v6a5 5 0 0 1-5 5h-2a5 5 0 0 1-5-5z', 'M17 9h1.5a2.5 2.5 0 0 1 0 5H17', 'M9 2.5V5M13 2.5V5'],
  // v1.4 input
  clipboard: [...CLIPBOARD, 'M9 11h6M9 15h4'],
  snippet: ['M8 4H7a2 2 0 0 0-2 2v3a2 2 0 0 1-2 2a2 2 0 0 1 2 2v3a2 2 0 0 0 2 2h1', 'M16 4h1a2 2 0 0 1 2 2v3a2 2 0 0 0 2 2a2 2 0 0 0-2 2v3a2 2 0 0 1-2 2h-1', 'M9.5 12h5'],
  trackpad: ['M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z', 'M3 15h18', 'M12 15v5'],
  mouse: ['M12 3a6 6 0 0 1 6 6v6a6 6 0 0 1-12 0V9a6 6 0 0 1 6-6z', 'M12 7v4'],
  // v1.4 deck
  'folder-open': ['M3 18V6a2 2 0 0 1 2-2h4l2 3h6a2 2 0 0 1 2 2v2', 'M3 18l2.6-6.4A2 2 0 0 1 7.5 10H20a1 1 0 0 1 1 1.3L19 18a2 2 0 0 1-1.9 1.5H4.5A1.5 1.5 0 0 1 3 18z'],
  profile: [c(12, 8, 4), 'M4 21a8 8 0 0 1 16 0'],
  'qr-code': ['M3 3h7v7H3z', 'M14 3h7v7h-7z', 'M3 14h7v7H3z', 'M14 14h3v3h-3z', 'M21 14v3', 'M17 21h4', 'M14 20.5h.01'],
  layers: ['M12 3 3 7.5l9 4.5 9-4.5z', 'M3 12l9 4.5 9-4.5', 'M3 16.5l9 4.5 9-4.5'],
  share: [c(18, 5, 3), c(6, 12, 3), c(18, 19, 3), 'M8.6 13.5l6.8 4', 'M15.4 6.5l-6.8 4'],
  import: ['M12 3v12', 'M7 10l5 5 5-5', 'M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4'],
  export: ['M12 15V3', 'M7 8l5-5 5 5', 'M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4'],
};

export function iconPaths(name: string | undefined): readonly string[] | undefined {
  return name !== undefined && Object.hasOwn(ICON_PATHS, name) ? ICON_PATHS[name as IconName] : undefined;
}
