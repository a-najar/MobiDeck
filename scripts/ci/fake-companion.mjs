// A fake MobiDeck companion for testing the CI smoke scripts (node:http upgrade + hand-written
// RFC 6455 frames): plays the handshake of protocol/PROTOCOL.md, correctly or with one fault.
//
//   node scripts/ci/fake-companion.mjs --port N [--fault <name>]...    (prints "Pairing code: 123 456",
//                                                                       runs until SIGTERM)
// Faults: welcomeVersion (welcome v:2), noLayout, wrongCloseCode (PAIRING_REQUIRED closes 1000),
// tokenOnHello, notJson, ignoreSigterm (CLI only). Test helper only: never part of a build.

import { createHash, randomUUID } from 'node:crypto';
import http from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const SERVER_ID = randomUUID();
export const TOKEN = 'tok_' + 'A'.repeat(40);
export const CODE = '123456';
export const LAYOUT = { type: 'layout', profile: { name: 'Default', columns: 5, rows: 3, pages: [{ keys: [] }] } };

function frame(opcode, payload) {
  const length = payload.length;
  const header = length < 126 ? Buffer.from([0x80 | opcode, length])
    : Buffer.from([0x80 | opcode, 126, length >> 8, length & 0xff]);
  return Buffer.concat([header, payload]);
}
const textFrame = (value) => frame(0x1, Buffer.from(JSON.stringify(value)));
function closeFrame(code) {
  const payload = Buffer.alloc(2);
  payload.writeUInt16BE(code);
  return frame(0x8, payload);
}

/** Decodes the client's (masked) frames from [buffer]; returns { frames, rest }. */
function readFrames(buffer) {
  const frames = [];
  let offset = 0;
  while (buffer.length - offset >= 2) {
    const opcode = buffer[offset] & 0x0f;
    let length = buffer[offset + 1] & 0x7f;
    let at = offset + 2;
    if (length === 126) { length = buffer.readUInt16BE(at); at += 2; }
    else if (length === 127) { length = Number(buffer.readBigUInt64BE(at)); at += 8; }
    if (buffer.length < at + 4 + length) break;
    const mask = buffer.subarray(at, at + 4);
    const payload = Buffer.from(buffer.subarray(at + 4, at + 4 + length)).map((b, i) => b ^ mask[i % 4]);
    frames.push({ opcode, payload });
    offset = at + 4 + length;
  }
  return { frames, rest: buffer.subarray(offset) };
}

/**
 * The handshake as the companion answers it; [faults] change one answer:
 * welcomeVersion, noLayout, wrongCloseCode, tokenOnHello, notJson, refuseOrigin.
 */
function companionAnswer(message, faults) {
  const refuse = (code, close) => ({ send: [{ type: 'error', code, message: code }], close });
  if (faults.notJson) return { raw: 'not json', close: 1000 };
  if (message.v !== 1) return refuse('UNSUPPORTED_VERSION', 4002);
  const welcome = (token) => ({ type: 'welcome', v: faults.welcomeVersion ?? 1, serverId: SERVER_ID, serverName: 'CI Runner', ...(token ? { token } : {}) });
  const then = faults.noLayout ? [] : [LAYOUT];
  if (message.type === 'hello') {
    if (message.token !== TOKEN) return refuse('PAIRING_REQUIRED', faults.wrongCloseCode ?? 4003);
    return { send: [welcome(faults.tokenOnHello ? TOKEN : undefined), ...then] };
  }
  if (message.type === 'pair') {
    if (message.code !== CODE) return refuse('BAD_CODE', 4004);
    return { send: [welcome(TOKEN), ...then] };
  }
  return refuse('NOT_AUTHENTICATED', 4001);
}

export async function startCompanion(faults = {}, port = 0) {
  const seen = [];
  const server = http.createServer((_, res) => res.writeHead(426).end());
  server.on('upgrade', (req, socket) => {
    if (req.headers.origin) { socket.end('HTTP/1.1 403 Forbidden\r\n\r\n'); seen.push({ origin: req.headers.origin }); return; }
    const accept = createHash('sha1').update(req.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
    socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
    let buffer = Buffer.alloc(0);
    socket.on('error', () => {});
    socket.on('data', (chunk) => {
      const { frames, rest } = readFrames(Buffer.concat([buffer, chunk]));
      buffer = rest;
      for (const { opcode, payload } of frames) {
        if (opcode === 0x8) { socket.end(closeFrame(1000)); return; }
        if (opcode !== 0x1) continue;
        const message = JSON.parse(payload.toString());
        seen.push(message);
        const answer = companionAnswer(message, faults);
        if (answer.raw) socket.write(frame(0x1, Buffer.from(answer.raw)));
        for (const out of answer.send ?? []) socket.write(textFrame(out));
        if (answer.close) socket.end(closeFrame(answer.close));
      }
    });
  });
  await new Promise((resolve) => server.listen(port, '127.0.0.1', resolve));
  return {
    port: server.address().port,
    seen,
    close: () => new Promise((resolve) => { server.closeAllConnections?.(); server.close(resolve); }),
  };
}

async function main(argv) {
  const faults = {};
  let port;
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--port') port = Number(argv[++i]);
    else if (argv[i] === '--fault') {
      const name = argv[++i];
      faults[name] = name === 'welcomeVersion' ? 2 : name === 'wrongCloseCode' ? 1000 : true;
    } else throw new Error(`fake-companion: unknown option ${argv[i]}`);
  }
  if (!Number.isInteger(port) || port <= 0 || port === 7710) throw new Error('fake-companion: --port N (never 7710)');
  const companion = await startCompanion(faults, port);
  console.log(`fake companion listening on 127.0.0.1:${companion.port}`);
  console.log(`Pairing code: ${CODE.slice(0, 3)} ${CODE.slice(3)}`);
  process.on('SIGTERM', () => {
    if (faults.ignoreSigterm) return;
    companion.close().then(() => process.exit(0));
  });
}

if (process.argv[1] && fileURLToPath(import.meta.url) === path.resolve(process.argv[1])) {
  await main(process.argv.slice(2));
}
