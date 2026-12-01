// v1.4: the pairing link as a QR code next to the 6-digit code (PROTOCOL.md "Pairing link").
// The matrix is computed in main (src/profiles/qr.ts); this only draws it as one SVG path.

import type { AppState } from '../model.ts';

const SVG_NS = 'http://www.w3.org/2000/svg';
const QUIET_ZONE = 4;

let drawn: string | undefined;

export function renderPairingQr(state: AppState): void {
  const box = document.getElementById('pairing-qr');
  const hint = document.getElementById('pairing-qr-hint');
  if (!box || !hint) return;
  const qr = state.status === 'running' ? state.pairingQr : undefined;
  box.hidden = qr === undefined;
  hint.hidden = qr === undefined;
  if (!qr) {
    drawn = undefined;
    box.replaceChildren();
    return;
  }
  const key = qr.rows.join('');
  if (key === drawn) return;
  drawn = key;

  const total = qr.size + QUIET_ZONE * 2;
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('viewBox', `0 0 ${total} ${total}`);
  svg.setAttribute('shape-rendering', 'crispEdges');
  svg.setAttribute('class', 'qr-svg');
  svg.setAttribute('aria-hidden', 'true');
  const background = document.createElementNS(SVG_NS, 'rect');
  background.setAttribute('width', String(total));
  background.setAttribute('height', String(total));
  background.setAttribute('class', 'qr-light');
  let d = '';
  qr.rows.forEach((row, y) => {
    for (let x = 0; x < row.length; x++) if (row[x] === '1') d += `M${x + QUIET_ZONE} ${y + QUIET_ZONE}h1v1h-1z`;
  });
  const modules = document.createElementNS(SVG_NS, 'path');
  modules.setAttribute('d', d);
  modules.setAttribute('class', 'qr-dark');
  svg.append(background, modules);
  box.replaceChildren(svg);
}
