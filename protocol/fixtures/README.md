# Golden protocol fixtures

Canonical wire messages of [PROTOCOL.md](../PROTOCOL.md), one JSON file per message kind. They keep
the two implementations of the protocol in step while both companions exist:

- **Kotlin**: `:shared:protocol` commonTest (`GoldenFixturesTest`; relay and MDX1: `relay/RelayFixturesTest`). The files are embedded at build
  time by the `generateGoldenFixtures` Gradle task (never copied by hand) and checked on every
  target: decode → encode must give back the fixture.
- **Node**: `desktop-companion/src/protocol-fixtures.test.ts` reads this folder directly:
  `parseClientMessage` must return each client fixture unchanged, server fixtures must already be in
  the form the reference server sends (`normaliseKeyState`, `clampResultMessage`, known codes and
  features), and the pairing links must build and parse identically. Relay: `parseClientMessage` /
  `parseRelayMessage` return every message a computer receives unchanged (and the phone's forwarded
  form of every offer), `encodeChunk` / `decodeChunk` give the MDX1 frames and errors byte for byte.

| Folder | Direction | Contents |
|---|---|---|
| `client-to-server/` | phone → desktop | `<name>.json` = one message |
| `server-to-client/` | desktop → phone | `<name>.json` = one message |
| `pairing-link/` | QR code | `{ "link": {hosts, port, serverId, serverName, code}, "uri": "mobideck://pair?…" }` |
| `relay-to-computer/` | phone → desktop (v1.6 relay) | `<name>.json` = one message as a computer receives it (`peers`, `clipRequest`, `xferOffer` with `from`, …) |
| `relay-to-phone/` | desktop → phone (v1.6 relay) | `<name>.json` = one message as a computer sends it (`xferOffer` with `to`, …); an offer's forwarded form is the `relay-to-computer/` file of the same name |
| `mdx1/` | binary, both ways (v1.6 relay) | `{ "frame": "<hex>", "chunk": {id, index, offset, payload: "<hex>"} }` or `{ "frame": "<hex>", "error": {reason, id?} }` |
| `camera-relay/` | companion ↔ macOS Camera Extension (loopback, v1.5) | `{ "frame": "<hex>", … }` with one of `decoded: [{type, payload: "<hex>"}]` (decode ↔ encode), `control: {…}` (`encodeControl` gives `frame` byte for byte), `demand: {want,width,height,fps} \| null` (`parseDemand` with the 1280×720@30 defaults), `error: "TOO_LARGE"` (the decoder throws on the header), `incomplete: true` (a valid header, payload still to come). Checked by `desktop-companion/src/camera/relay-framing-fixtures.test.ts` and `:desktop:server` `camera/CameraRelayFramingTest` (not by `:shared:protocol`: phones never speak it) |

Rules:

- A fixture is **canonical**: every field the reference companion always sends (or fills in on
  parse, e.g. `features: []`, `gesture: "tap"`) is present; optional fields it leaves out are absent.
- Comparison is semantic: key order is irrelevant and numbers compare by value (`1` = `1.0`), but
  `null` is NOT the same as absent: the reference sends `strip.app` / `strip.escape` as explicit `null`, and leaves every other unset optional field out.
- If Kotlin and TypeScript disagree, the TypeScript companion is the reference: fix Kotlin.
- Adding a message kind to the protocol means adding its fixture here; both suites check that every
  kind they know has at least one fixture.
