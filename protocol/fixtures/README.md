# Golden protocol fixtures

Canonical wire messages of [PROTOCOL.md](../PROTOCOL.md), one JSON file per message kind. They keep
the two implementations of the protocol in step while both companions exist:

- **Kotlin**: `:shared:protocol` commonTest (`GoldenFixturesTest`). The files are embedded at build
  time by the `generateGoldenFixtures` Gradle task (never copied by hand) and checked on every
  target: decode → encode must give back the fixture.
- **Node**: `desktop-companion/src/protocol-fixtures.test.ts` reads this folder directly:
  `parseClientMessage` must return each client fixture unchanged, server fixtures must already be in
  the form the reference server sends (`normaliseKeyState`, `clampResultMessage`, known codes and
  features), and the pairing links must build and parse identically.

| Folder | Direction | Contents |
|---|---|---|
| `client-to-server/` | phone → desktop | `<name>.json` = one message |
| `server-to-client/` | desktop → phone | `<name>.json` = one message |
| `pairing-link/` | QR code | `{ "link": {hosts, port, serverId, serverName, code}, "uri": "mobideck://pair?…" }` |

Rules:

- A fixture is **canonical**: every field the reference companion always sends (or fills in on
  parse, e.g. `features: []`, `gesture: "tap"`) is present; optional fields it leaves out are absent.
- Comparison is semantic: key order is irrelevant and numbers compare by value (`1` = `1.0`), but
  `null` is NOT the same as absent: the reference sends `strip.app` / `strip.escape` as explicit `null`, and leaves every other unset optional field out.
- If Kotlin and TypeScript disagree, the TypeScript companion is the reference: fix Kotlin.
- Adding a message kind to the protocol means adding its fixture here; both suites check that every
  kind they know has at least one fixture.
