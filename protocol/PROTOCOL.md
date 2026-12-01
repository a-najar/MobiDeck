# MobiDeck protocol v1

Phone (client) ⇄ desktop companion (server), over a WebSocket on the local network.
This document is normative: the Android app and `desktop-companion/` both implement it.

## Trust model (read first)

- **The desktop owns every action.** Button definitions — what a key *does* — live only in the
  companion's config file. The phone receives labels/colours and sends "key X was pressed".
  There is no message that lets a client run a command, open a URL, or change config.
- A phone must be **paired** before it can do anything. Pairing proves the user can see the
  desktop's screen (6-digit code). It yields a per-device token; the server stores only its
  SHA-256 hash.
- v1 traffic is plaintext `ws://` on the LAN. Someone sniffing the same Wi-Fi could replay a
  token. Accepted for v1; TLS with certificate pinning is the planned v2 change.

## Transport & discovery

- WebSocket, UTF-8 JSON text frames, one message per frame. Default port **7710**, path `/`.
- Max frame size 64 KiB. Server closes with code 1009 on larger frames.
- mDNS/DNS-SD service type **`_mobideck._tcp`**, TXT records: `v=1`, `id=<serverId>`, `name=<serverName>`.
  Clients must also allow manual `host:port` entry (mDNS is often blocked on corporate Wi-Fi).
- Every message is an object with a string `type`. Unknown fields are ignored (forward-compatible);
  unknown `type` → `error` `BAD_MESSAGE` (connection stays open if authenticated).

## Handshake

The first client message must be `hello` or `pair`, within **10 s** of connecting, or the server closes (4001).

### Client → server

```jsonc
// Resume with a token from an earlier pairing
{ "type": "hello", "v": 1, "deviceId": "uuid", "deviceName": "Pixel 9", "token": "base64url" }

// Pair with the code shown on the desktop
{ "type": "pair",  "v": 1, "deviceId": "uuid", "deviceName": "Pixel 9", "code": "123456" }

// After authentication only
{ "type": "press", "keyId": "obs-record", "requestId": "r-42" }
```

`deviceId` is a random UUID generated once per app install. `deviceName` is display-only (≤ 64 chars).

### Server → client

```jsonc
// Authenticated. `token` is present ONLY in response to a successful `pair`; the client must persist it.
{ "type": "welcome", "v": 1, "serverId": "uuid", "serverName": "Ahmad's MacBook", "token": "base64url?" }

// Sent right after `welcome`, and again whenever the desktop config changes.
{ "type": "layout", "profile": Profile }

// Answer to every `press`.
{ "type": "pressResult", "requestId": "r-42", "keyId": "obs-record", "ok": true, "message": "optional, ≤ 200 chars" }

{ "type": "error", "code": ErrorCode, "message": "human readable" }
```

### Error codes

| code | when | connection |
|---|---|---|
| `UNSUPPORTED_VERSION` | `v` ≠ 1 | closed (4002) |
| `PAIRING_REQUIRED` | `hello` with unknown/revoked token | closed (4003) |
| `BAD_CODE` | `pair` with wrong code | closed (4004) |
| `TOO_MANY_ATTEMPTS` | 5 failed codes since the code was issued → code rotates | closed (4005) |
| `NOT_AUTHENTICATED` | anything other than hello/pair before auth | closed (4001) |
| `BAD_MESSAGE` | malformed JSON / missing fields / unknown type | closed if not authenticated |
| `UNKNOWN_KEY` | `press` for a keyId not in the current profile | stays open (also sent as `pressResult ok:false`) |
| `RATE_LIMITED` | > 20 presses per second | stays open |

The pairing code is 6 digits, printed by the companion, and rotates after each successful pairing
and after 5 failures.

## Profile (what the phone renders)

```jsonc
{
  "name": "Streaming",
  "columns": 5,              // 1..8
  "rows": 3,                 // 1..6
  "pages": [                 // 1..20 pages
    {
      "id": "main",
      "name": "Main",
      "keys": [              // 0..columns*rows keys
        {
          "id": "obs-record",        // unique across the whole profile, [A-Za-z0-9_-]{1,64}
          "slot": 0,                 // 0..columns*rows-1, row-major; empty slots render blank
          "label": "Record",         // ≤ 24 chars, may be ""
          "glyph": "⏺",              // optional, ≤ 4 chars (emoji or short text) shown large
          "background": "#C9303A",   // optional, #RRGGBB
          "foreground": "#FFFFFF"    // optional, #RRGGBB
        }
      ]
    }
  ]
}
```

Actions are **not** part of the wire profile. See `desktop-companion/README.md` for the config format.

---

# v1.1 — key images (additive)

v1.1 adds real images on keys: an app's actual icon, or a picture the user chooses. It is
**backward compatible**: the handshake still uses `"v": 1`; a v1 client ignores the new key
field (unknown fields are ignored) and never sends the new message; a v1 server never sets it.

## Profile: `image` on a key

```jsonc
{ "id": "spotify", "slot": 3, "label": "Spotify", "glyph": "🎵",
  "image": "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08" }
```

- `image` — optional, 64 lowercase hex chars: the **SHA-256 of the exact PNG bytes** the server
  will serve for it. Content-addressed: the same picture always has the same hash, a changed
  picture gets a new hash, so clients may cache an image **forever** by its hash.
- When `image` is present a client renders it (it takes precedence over `glyph`); `glyph` stays
  as a fallback while the image downloads or if it fails.

## Fetching images (after authentication only)

```jsonc
// client → server
{ "type": "getImage", "hash": "9f86d0…0a08" }

// server → client
{ "type": "image", "hash": "9f86d0…0a08", "mime": "image/png", "data": "<base64 PNG>" }
```

- Unknown hash → `error` `UNKNOWN_IMAGE` (connection stays open).
- Images are PNG, at most **256×256 px** and **512 KiB** decoded. (Server→client frames are not
  bound by the 64 KiB client→server limit.)
- **Clients must verify** `sha256(base64decode(data)) == hash` and discard the image otherwise.
- Clients should request each missing hash once per connection; servers may apply `RATE_LIMITED`
  above 64 `getImage` requests per second (connection stays open).

| code | when | connection |
|---|---|---|
| `UNKNOWN_IMAGE` | `getImage` for a hash not in the current profile | stays open |

---

# v1.2 — Touch strip (additive)

A strip along the deck modelled on the MacBook Pro Touch Bar (2016–2023): a fixed **Esc**
on the left, an **app region** in the middle whose contents follow the computer's
**frontmost app**, and a **control strip** on the right with system sliders (brightness,
volume) and buttons. Function keys F1–F12 can be summoned on demand.

Backward compatible like v1.1: the handshake still says `"v": 1`; a v1/v1.1 client ignores
`strip`/`sliderValue` (unknown types are ignored) and never sends `slide`; a server that never
sends `strip` never receives `slide`.

The trust model is unchanged: **every strip item is defined by the desktop**; the phone only
sends ids back. Strip ids live in their own namespace (`strip:` prefix, or `fn:f1`…`fn:f12`)
so they never collide with profile key ids.

## Server → client: `strip`

Sent after `layout` on connect, and again whenever its content changes (the frontmost app
changed, the profile was reloaded). Each message **replaces** the previous strip.

```jsonc
{
  "type": "strip",
  "app": { "name": "Safari", "image": "<sha256 or absent>" },   // or null: no app context
  "escape": { "kind": "button", "id": "strip:esc", "label": "esc" }, // or null
  "items": [ /* app region, left → right */ ],
  "controls": [ /* control strip, left → right */ ],
  "functionKeys": true            // true → client may offer F1–F12 (ids fn:f1 … fn:f12)
}
```

Item kinds (unknown kinds must be skipped by clients):

```jsonc
{ "kind": "button",   "id": "strip:back", "label": "Back", "glyph": "◀", "image": "<hash>?",
  "background": "#RRGGBB?" }
{ "kind": "slider",   "id": "strip:volume", "label": "Volume", "glyph": "🔊", "image": "<hash>?",
  "value": 0.42, "step": 0.0625 }            // value ∈ [0,1]; step > 0 is the device's granularity
{ "kind": "scrubber", "id": "strip:emoji", "label": "Emoji",
  "items": [ { "id": "strip:emoji/1", "label": "", "glyph": "😀" }, … ] }   // ≤ 64 items
```

- Pressing a `button`, a `scrubber` item, `escape` or a function key is an ordinary
  `press` with that id; the answer is an ordinary `pressResult`.
- `image` hashes are fetched with `getImage` exactly like key images.
- Limits: ≤ 12 `items`, ≤ 6 `controls`, labels ≤ 24 chars. Clients clamp/truncate rather than fail.

## Sliders

```jsonc
// client → server, while the finger moves (throttled by the client to ≤ 20/s; the final
// value when the finger lifts is always sent)
{ "type": "slide", "id": "strip:volume", "value": 0.55 }

// server → client: the authoritative value after applying it, and whenever it changes on
// the computer by other means (keyboard volume keys, …) while a client is connected
{ "type": "sliderValue", "id": "strip:volume", "value": 0.5625 }
```

- `value` is clamped to [0,1]; servers may round to `step`.
- Relative-only controls (e.g. brightness on systems without an absolute API) still use
  [0,1]: the server converts the change since the previous value into key steps and echoes
  its best estimate.
- `slide` for an unknown id → `error` `UNKNOWN_KEY` (stays open). `slide` before auth →
  `NOT_AUTHENTICATED`, close 4001. `slide` messages count toward a separate limit of 30/s
  → `RATE_LIMITED` (stays open).

## Client behaviour (normative where it says must)

- Clients must not send `slide` or strip `press` ids that the latest `strip` didn't define.
- The Touch Bar gestures clients should offer: **tap** a slider control to expand it across the
  strip (✕ or 3 s idle collapses it); **press-and-hold then drag** on a slider control adjusts it
  immediately without lifting the finger; a **scrubber** scrolls horizontally and taps send the
  item; **fn** shows F1–F12 in place of the app region.

---

# v1.3 — named icons, calm colours (additive)

Emoji render differently on every device and clash with the deck's monochrome line style.
v1.3 adds a **named icon** that clients draw from their own icon set.

- Keys **and** strip items (incl. `escape` and scrubber entries) may carry `"icon": "<name>"`.
- Precedence when rendering: `image` (real picture) → `icon` (client-drawn, monochrome) →
  `glyph` (legacy text/emoji fallback) → label only.
- A client that doesn't know an icon name falls back to `glyph`, then label. Servers should
  still send a `glyph` only for user-authored keys that set one; built-in defaults send `icon`
  and no emoji.
- `background` / `foreground` colours remain valid, but clients **may render them as a subtle
  accent** (e.g. a thin bar) instead of filling the key, to keep the deck visually calm.
  Built-in defaults set no colours.

The icon names (lowercase, kebab-case). Clients must support all of them:

| group | names |
|---|---|
| media | `play-pause` `play` `pause` `stop` `previous` `next` `rewind` `fast-forward` `shuffle` `repeat` |
| audio | `volume` `volume-down` `volume-up` `mute` `mic` `mic-off` |
| display | `brightness` `brightness-down` `brightness-up` `screenshot` `window` `grid` `mission-control` |
| system | `escape` `lock` `sleep` `power` `settings` `search` `keyboard` `emoji` `fn` |
| web / files | `globe` `back` `forward` `reload` `new-tab` `close` `home` `link` `folder` `file` `download` |
| edit | `copy` `paste` `cut` `undo` `redo` `bold` `italic` `underline` `checklist` `comment` `duplicate` |
| dev | `terminal` `code` `run` `debug` `split` `clear` |
| comms | `message` `mail` `camera` `record` `phone` |
| generic | `star` `heart` `bolt` `bell` `text` `command` |
