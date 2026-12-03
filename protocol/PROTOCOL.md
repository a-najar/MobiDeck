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
| `TOO_MANY_ATTEMPTS` | 5 failed codes since the code was issued → code rotates; also any `pair` while pairing is paused (below) | closed (4005) |
| `NOT_AUTHENTICATED` | anything other than hello/pair before auth | closed (4001) |
| `BAD_MESSAGE` | malformed JSON / missing fields / unknown type | closed if not authenticated |
| `UNKNOWN_KEY` | `press` for a keyId not in the current profile | stays open (also sent as `pressResult ok:false`) |
| `RATE_LIMITED` | > 20 presses per second | stays open |

The pairing code is 6 digits, printed by the companion, and rotates after each successful pairing
and after 5 failures.

**Brute-force guard (both companions).** Rotations forced by wrong
codes are counted across all connections. The first is free; after each further one the companion
pauses pairing for every client — any `pair`, even with the right code, gets `TOO_MANY_ATTEMPTS` +
close 4005 without the code being checked — for 30 s, doubling per rotation up to 15 min. A
successful pairing, or an hour without a wrong code, clears the count. `hello` with a token is never
paused. The error's `message` says which case it is ("A new code is shown on the computer." / "Try
again in N seconds."); clients that show their own text for `TOO_MANY_ATTEMPTS` must word it for both
(wait, then use the code shown now) — the phone apps do. The Kotlin companion's "New code" button
(the person at the computer) also lifts the pause and clears the count, and its window shows the pause.

**No browsers.** A WebSocket upgrade that carries an `Origin` header is refused with HTTP 403
before any message is read: browsers always send one, the phone apps (OkHttp, URLSession) never do.
Native clients must not set `Origin`.

**Keep-alive.** The Kotlin companion pings every 20 s and closes a connection whose pong is 20 s
late. Clients must answer pings (OkHttp and `NSURLSessionWebSocketTask` do so automatically).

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
| live | `cpu` `memory` `battery` `battery-charging` `clock` `calendar` `timer` `music` |
| meeting | `camera-off` `hand` `phone-off` `bell-off` `coffee` |
| input | `clipboard` `snippet` `trackpad` `mouse` |
| deck | `folder-open` `profile` `qr-code` `layers` `share` `import` `export` |

---

# v1.4 — live keys, toggles, gestures, folders, follow-app, remote input, profiles (additive)

Backward compatible like v1.1–v1.3: the handshake still says `"v": 1`. Old clients ignore
unknown fields and unknown server message types; old servers never send anything below. The
one new rule that makes this safe in the *other* direction: **a client sends a v1.4
client→server message (or a non-`tap` `gesture`) only when the server advertised the matching
feature** (an older server would answer `BAD_MESSAGE`).

The trust model is unchanged: the desktop defines what every key does. v1.4 adds **remote
input** (pointer and typing), which a phone can only use when the user switched it on *on the
desktop* — see §Remote input.

## Features (capability negotiation)

```jsonc
// client → server: optional on hello and pair. Informational: what the client can render.
{ "type": "hello", "v": 1, …, "features": ["keyState", "gestures", "folders", "followApp", "profiles", "pointer", "keyboard"] }

// server → client: optional on welcome, and a `features` message whenever the set changes
// (e.g. the user enabled remote input). Each message REPLACES the previous set.
{ "type": "welcome", "v": 1, …, "features": ["gestures", "profiles"] }
{ "type": "features", "features": ["gestures", "profiles", "pointer", "keyboard"] }
```

| server feature | allows the client to send |
|---|---|
| `gestures` | `press` with `gesture` `"hold"` / `"double"` |
| `profiles` | `selectProfile` |
| `pointer` | `pointer`, `scroll`, `click` |
| `keyboard` | `typeText`, `typeKey` |

- Feature names match `^[a-zA-Z]{1,32}$`; at most 32 per list; unknown names are ignored by both
  sides. A missing `features` means the empty set.
- Server→client messages (`keyState`, `showPage`, `profiles`) need no feature: old clients ignore
  them. Servers *may* skip sending them to a client that did not list `keyState` / `followApp` /
  `profiles`, and **must not** send clipboard contents (§Clipboard) to a client that did not
  list `keyState`.
- A client message whose feature is not currently advertised → `error` `FEATURE_DISABLED`
  (connection stays open). Before authentication every v1.4 type → `NOT_AUTHENTICATED`, close 4001.

## Layout additions

```jsonc
{
  "id": "streaming",                       // profile: optional profile id (§Profiles)
  "pages": [
    { "id": "main", "name": "Main", "keys": [
      { "id": "mute", "slot": 0, "label": "Mute", "icon": "mic", "toggle": true },
      { "id": "cpu",  "slot": 1, "label": "CPU",  "icon": "cpu" },
      { "id": "obs",  "slot": 2, "label": "Scene", "gestures": ["hold", "double"] },
      { "id": "apps", "slot": 3, "label": "Apps", "icon": "folder", "folder": "apps-folder" }
    ]},
    { "id": "apps-folder", "name": "Apps", "hidden": true, "keys": [
      { "id": "apps-back", "slot": 0, "label": "Back", "icon": "back", "back": true }
    ]}
  ]
}
```

| where | field | meaning |
|---|---|---|
| profile | `id` | optional, `[A-Za-z0-9_-]{1,64}`: the active profile's id |
| page | `hidden` | `true` → a **folder page**: not part of the normal page swipe / indicator; reachable only through a `folder` key or `showPage` |
| key | `toggle` | `true` → the key has an on/off state; render it **off** until a `keyState` says `on: true` |
| key | `gestures` | subset of `["hold", "double"]` the key reacts to (tap is always implied). Unknown entries ignored |
| key | `folder` | page id: tapping opens that page **on the phone**; no `press` is sent |
| key | `back` | `true` → tapping returns from the current folder **on the phone**; no `press` is sent |

- `folder` must name a page of the same profile; a client ignores a `folder` key whose page it
  doesn't have. Folders may nest; the client keeps a stack (max depth 8) and `back` pops it.
  The Android system Back also pops it. A client must always offer a way out of a hidden page,
  even when it has no `back` key. The stack is cleared on every `layout`.
- Old clients show hidden pages as normal pages and send `press` for folder/back keys; servers
  answer that `press` with `pressResult ok:false` ("update the app") and do nothing else.

## Gestures (hold and double-tap)

```jsonc
{ "type": "press", "keyId": "obs", "requestId": "r-43", "gesture": "hold" }   // "tap" | "hold" | "double"; absent = "tap"
```

- Timing (client): **hold** fires once the finger has been down for **500 ms** (the release then
  sends nothing); **double** is a second tap starting within **300 ms** of the first release.
- A client waits for a possible double-tap **only** on keys whose `gestures` contains
  `"double"`; every other key fires `tap` on release with no added latency. Keys without
  `"hold"` fire `tap` however long they are held.
- Server: a gesture the key doesn't advertise → `pressResult ok:false` (no `error` frame). An
  unknown `gesture` string → `BAD_MESSAGE`. Strip ids only accept `tap`.

## Key state (live keys and toggles)

Server → client. Partial **overrides** of what the layout says about a key, keyed by key id.

```jsonc
{ "type": "keyState", "replace": true, "keys": [
  { "id": "cpu",   "label": "CPU", "caption": "42%", "value": 0.42 },
  { "id": "mute",  "on": true, "icon": "mic-off" },
  { "id": "music", "label": "Song title", "caption": "Artist", "image": "<sha256>" },
  { "id": "mail",  "badge": 3 }
]}
```

| field | type | meaning |
|---|---|---|
| `id` | string | key id of the current layout (others are ignored) |
| `on` | boolean | toggle state; clients render "on" as lit |
| `label` | string ≤ 24 | replaces the key's label |
| `caption` | string ≤ 24 | small secondary line (value, artist, time…) |
| `icon` | icon name | replaces the key's icon (unknown name → keep the layout's) |
| `image` | sha256 hex | replaces the key's image; fetched with `getImage` like any key image |
| `value` | number 0..1 | a level to draw as a gauge (CPU, battery…); clamped |
| `badge` | integer 0..99999 | a count to badge the key with (unread mail); clients may show "99+"; 0 hides it |

- **Replacement rule:** each entry *replaces* the previous override of that key as a whole.
  An entry with only `id` clears the override. Absent fields mean "use the layout's value".
- `replace: true` → the message is the complete override set: clear every override not listed.
  Servers send one `replace: true` `keyState` right after every `layout` (and on connect) when any
  override exists. All overrides are dropped on every `layout` and on disconnect.
- Limits: ≤ 128 entries per message; servers send at most **10 `keyState` messages per second**
  per connection (coalescing per key: latest wins). Clients clamp/truncate rather than fail;
  malformed entries are skipped individually.
- Pressing a toggle key is an ordinary `press`; the desktop flips the state and pushes `keyState`.
  Clients must **not** flip `on` locally (they may show pending feedback).
- `image` hashes in `keyState` are served by `getImage` for as long as the override is current
  (now-playing artwork, ≤ 256×256 PNG like every image).

## Follow the frontmost app

```jsonc
// server → client: the computer's frontmost app changed and the profile maps it to a page.
{ "type": "showPage", "pageId": "browser", "reason": "app", "app": "Safari" }
```

- `reason` is `"app"` (unknown reasons: treat as `"app"`); `app` (optional, ≤ 64 chars) is for
  display only. Sent only on a change of frontmost app that maps to a page different from the
  last hint, never repeatedly.
- The client switches to the page **unless** the user turned "Follow computer's app" off on the
  phone (default on), or a key is currently held. Unknown page ids are ignored. Jumping clears
  the folder stack. Hidden pages may be targets.

## Profiles

```jsonc
// server → client: after `layout` on connect (when the server has the `profiles` feature) and on change.
{ "type": "profiles", "active": "streaming", "profiles": [ { "id": "streaming", "name": "Streaming" }, { "id": "code", "name": "Coding" } ] }

// client → server (feature `profiles`)
{ "type": "selectProfile", "id": "code" }
```

- ≤ 50 profiles; `id` `[A-Za-z0-9_-]{1,64}`, `name` ≤ 64 chars. The active profile is **global
  to the desktop**: every connected phone gets the new `layout` (with `profile.id`), its
  `keyState`, and a new `profiles` message.
- Unknown `id` → `error` `UNKNOWN_PROFILE` (stays open). `selectProfile` counts toward the
  `press` rate limit.

## Remote input (trackpad and keyboard mode)

Client → server. Accepted **only** while the user has enabled remote input in the desktop app
(it is off by default; the server then advertises `pointer` / `keyboard`).

```jsonc
{ "type": "pointer",  "dx": 12.5, "dy": -3 }                       // relative move, logical px
{ "type": "scroll",   "dx": 0, "dy": 40 }                          // dy > 0 scrolls towards the end of the document
{ "type": "click",    "button": "left", "state": "click" }         // button: left|right|middle; state: click|down|up (default click)
{ "type": "typeText", "text": "hello\n" }                          // 1..256 UTF-16 units
{ "type": "typeKey",  "key": "enter", "modifiers": ["cmd"] }       // a hotkey key name + unique modifiers
```

- `dx`, `dy` must be finite numbers; servers clamp each to ±1000 per message and scale by the
  desktop's pointer speed setting. Clients coalesce moves to **≤ 60 messages/s** (sum deltas).
- `typeText` rejects control characters other than `\n` and `\t` (`BAD_MESSAGE`).
- `typeKey.key` is one key name from the hotkey vocabulary (`a`–`z`, `0`–`9`, `f1`–`f24` (F21–F24 do not exist on macOS),
  `enter`, `tab`, `space`, `escape`, `backspace`, `delete`, `up`, `down`, `left`, `right`, `home`,
  `end`, `pageup`, `pagedown`, `[`, `]`, `/`); `modifiers` ⊆ `cmd` `ctrl` `alt` `shift` `win`,
  unique, ≤ 4.
- Rate limits (connection stays open): `pointer` + `scroll` together **120/s**; `click` +
  `typeText` + `typeKey` together **30/s**. Excess messages are dropped; the server sends
  `RATE_LIMITED` at most once per second.
- Safety: a button left `down` is released by the server when the connection closes or after
  10 s without the matching `up`.

## Clipboard history and snippets

Both are **desktop-side key actions**; they add no client→server message.

- **Clipboard history** is **off by default** and can only be enabled on the desktop. When on,
  keys bound to "paste recent clipboard item *n*" receive their preview (≤ 24-char `label` /
  `caption`, never the full text) via `keyState`; pressing one is an ordinary `press`. When off,
  servers send no clipboard-derived data at all and such presses answer `ok:false`. v1 traffic
  is plaintext on the LAN — the desktop must say so where the user enables it.
- **Snippets** are texts in the desktop profile with placeholders `{date}`, `{time}`,
  `{datetime}`, `{clipboard}` (`{{` / `}}` are literal braces). Expanded on the desktop at press
  time; nothing about them goes on the wire except the key's label.

## Pairing link (QR code)

The desktop window may show a QR code of a **pairing link**. The phone's camera app opens it in
MobiDeck:

```
mobideck://pair?v=1&host=192.168.1.20&host=10.0.0.5&port=7710&id=<serverId>&name=<url-encoded name>&code=123456
```

| param | rule |
|---|---|
| `v` | must be `1` |
| `host` | 1..4 occurrences; IPv4 dotted quad or a DNS name `[A-Za-z0-9.-]{1,253}` |
| `port` | integer 1..65535 |
| `id` | server UUID (as in `welcome.serverId`) |
| `name` | display name, ≤ 64 chars after decoding, no control characters |
| `code` | 6 ASCII digits — the code currently shown on the desktop |

- Anything malformed → the link is rejected as a whole; unknown params are ignored.
- **Never auto-trust:** the app shows the desktop name and address and pairs only after the user
  confirms. It tries the hosts in order and must abort (no token stored) if `welcome.serverId`
  differs from `id`. The QR is regenerated whenever the code rotates.

## Deck file (export / import)

A desktop-only format (never sent to the phone): one UTF-8 JSON file, `*.mobideck.json`, ≤ 8 MiB.

```jsonc
{ "format": "mobideck-deck", "version": 1, "exportedAt": "2026-12-01T10:00:00Z",
  "profile": { /* profile.json, with every image path replaced by "bundle:<sha256>" */ },
  "images": { "<sha256>": "<base64 PNG>" } }   // ≤ 200 images, each ≤ 512 KiB; hash verified
```

- Import validates the profile like `profile.json`, verifies every image hash, rejects
  `bundle:` references with no image, and **lists every `shell` and `openApp` action for the user
  to confirm** before saving. Machine settings (clipboard history, remote input) are never part
  of a deck.

## Error codes (v1.4)

| code | when | connection |
|---|---|---|
| `FEATURE_DISABLED` | a v1.4 client message whose feature isn't currently advertised | stays open |
| `UNKNOWN_PROFILE` | `selectProfile` with an id the desktop doesn't have | stays open |

## Icons

v1.4 appends the rows `live`, `meeting`, `input` and `deck` to the v1.3 icon table above. A
client that predates them falls back to `glyph` / label exactly as for any unknown name.

---

# v1.5 — phone as the Mac's webcam (additive)

The phone's camera becomes a camera on the Mac ("MobiDeck Camera", a macOS Camera Extension).
Backward compatible like v1.4: the handshake still says `"v": 1`, and the gating rule is the same —
a client sends `cameraStatus` (or a binary frame) **only** while the server advertises `camera`.

```
phone ──(WebSocket: cameraStatus + binary JPEG)──▶ companion ──(loopback TCP)──▶ Camera Extension ──▶ Mac apps
phone ◀──────────(cameraDemand)────────────────── companion ◀──(demand)─────── Camera Extension
```

The trust model is unchanged: the phone still never sends a command. It only ever sends pictures,
and only while a Mac app is actually using the camera and the user has Webcam mode open on the phone.

## Features

| side | feature | meaning |
|---|---|---|
| server | `camera` | advertised on macOS whenever the companion runs its camera relay (always, on macOS); never on other platforms. Allows `cameraStatus` and binary frames |
| client | `camera` | the client has a Webcam mode. Only such clients get `cameraDemand` |

## Server → client: `cameraDemand`

```jsonc
{ "type": "cameraDemand", "want": true, "width": 1280, "height": 720, "fps": 30 }
```

- Sent right after the connect-time messages (`layout`, `strip`, `profiles`) to a client that listed
  `camera` (when the server advertises it), and again whenever the demand that client should follow
  changes. Each message **replaces** the previous demand.
- `want` — a Mac app is using the camera and **this** phone may stream. `width` / `height` / `fps` are
  the consumer's preferred size and rate (default **1280×720 @ 30**; `fps` ≤ 30). Clients treat them as
  a target, not a contract: send what the camera gives that is closest, never more than 30 fps.
- While one phone streams, every other phone gets `want: false` (see "One phone at a time").
- When the extension isn't running, `want` is `false` — unless a local consumer wants video (below).
- **Local consumers (no wire change).** The demand may also come from consumers on the Mac itself:
  the desktop's "MobiDeck Webcam" window while it is open, and viewers of the companion's loopback
  MJPEG stream (`http://127.0.0.1:7720/webcam.mjpg`, used through OBS's Virtual Camera). The demand
  phones get is the union: when the extension asks, its size and rate are used; otherwise a local
  consumer asks for **1280×720 @ 30**. Phones can't tell the sources apart and need no change.

## Client → server: `cameraStatus` (feature `camera`)

```jsonc
{ "type": "cameraStatus", "streaming": true, "facing": "back" }   // facing: "front" | "back"
```

- `streaming: true` — the client starts (or keeps) sending frames; re-sent with the new `facing` when
  the user flips cameras. `streaming: false` — it stopped (Webcam mode closed, demand gone, paused).
- Malformed → `BAD_MESSAGE` (stays open). Without the `camera` feature → `FEATURE_DISABLED`.
  More than 10 per second are dropped (`RATE_LIMITED`, at most once per second).

## Frames: binary WebSocket messages

- Every **binary** message from a client is **one complete JPEG** (starts with `FF D8`). No header,
  no wrapper; frames are forwarded to the Mac byte-for-byte and never re-encoded.
- A frame is accepted only when **all** hold: the client is authenticated; its latest `cameraStatus`
  said `streaming: true`; it is the current streamer; the server advertises `camera`; and the current
  demand's `want` is `true`. Any other binary message from an authenticated client is **dropped
  silently** (a few frames in flight while the demand turns off are normal). A binary message before
  authentication is `BAD_MESSAGE` and closes 4001, like any other message before `hello`/`pair`.
- **Size:** ≤ **1 MiB** per frame. A larger frame is dropped and answered with `error` `BAD_MESSAGE`
  (at most one such error per second, connection stays open). Binary messages over **2 MiB** close the
  connection with 1009. The 64 KiB limit for **text** frames is unchanged (1009).
- **Rate:** ≤ **30 frames per second** (sliding one-second window). Excess frames are dropped silently.
- **Not JPEG** (no `FF D8`): dropped with `BAD_MESSAGE` (at most one per second). **Changed in v1.6:** a binary
  frame starting `MDX1` is a relay chunk (§v1.6), and anything that is neither `MDX1` nor `FF D8` is dropped
  silently, without an error.
- **Orientation:** frames are upright for how the phone is held (a phone held in landscape sends
  landscape frames), scaled to fit inside the demanded `width × height`. The front camera is **not**
  mirrored: the Mac shows what others see. (Video apps mirror the self-view themselves.)
- **Backpressure (client):** a client must never queue more than about two frames; it drops new frames
  while the socket's send queue is backed up rather than buffering. Latency beats completeness.

## One phone at a time

The most recent `cameraStatus streaming: true` wins. The previous streamer (and every other camera
client) gets `cameraDemand want: false` and must stop; its frames are dropped. When the streamer sends
`streaming: false` or disconnects, the others get the real demand back and may start again.

## Companion ↔ camera extension (loopback, macOS)

Not part of the phone protocol; documented here because both ends live in this repository
(`desktop-companion/src/camera/`, `mac-camera/`).

- The **extension** listens on **127.0.0.1:7719** only. The companion connects as a client and
  reconnects forever with back-off 1 s → 2 s → 4 s → 8 s → 10 s (capped) while it runs; it never
  listens on that port. (`MOBIDECK_CAMERA_PORT` overrides the port for development.)
- Framing, both directions: `[1 byte type][4-byte big-endian length][payload]`, payload ≤ **2 MiB**;
  a larger length closes the connection. Unknown types are ignored.

| type | direction | payload |
|---|---|---|
| `0x02` | companion → extension | UTF-8 JSON control. The **first** message on every connection is `{"hello":"mobideck","v":1}`; then `{"source":"<phone name>"}` / `{"source":null}` whenever the streaming phone changes (also right after the hello) |
| `0x01` | companion → extension | one JPEG frame, exactly as the phone sent it |
| `0x10` | extension → companion | UTF-8 JSON `{"want":bool,"width":int,"height":int,"fps":int}` whenever a client app starts/stops using the camera (it may also send the current state right after the hello). The companion turns it into `cameraDemand` |

- The companion drops frames instead of queueing more than ~2 MiB on this socket.
- The companion sends frames to the extension only while the extension's own demand says `want: true`
  (frames that only local consumers asked for are not forwarded to it).
- While the companion is not connected, it treats the demand as `want: false`.
- Golden vectors: `protocol/fixtures/camera-relay/` (frames, control JSON byte for byte, demand
  parsing with clamping / defaults, the oversized header), checked by the Electron companion
  (`src/camera/relay-framing-fixtures.test.ts`) and the Kotlin one (`CameraRelayFramingTest`).

## Error codes (v1.5)

No new codes: `BAD_MESSAGE` (bad `cameraStatus`, oversized or non-JPEG frame — connection stays open)
and `FEATURE_DISABLED` (`cameraStatus` without the `camera` feature).

# v1.6 — two computers at once: clipboard and files between them (additive)

The phone connects to several computers at once (up to 3) and **routes** clipboard copies and files
between them over its existing connections. Computers never talk to each other directly. The handshake
still says `"v": 1`; everything below is gated by the feature `relay`.

```
computer A ──(xferOffer, MDX1 chunks, xferEnd)──▶ phone ──(same, `to` → `from`)──▶ computer B
computer A ◀──(xferAccept, xferProgress, xferDone)── phone ◀────────────────────── computer B
```

## Features

| side | feature | meaning |
|---|---|---|
| server | `relay` | the computer can send and receive transfers. Allows the client to send `peers`, `clipRequest`, the `xfer*` messages and `MDX1` binary frames |
| client | `relay` | the phone routes transfers. Only such clients get `xfer*` messages from the server and may trigger `sendClipboard`/`sendFiles` keys |

Both ends must list `relay`; otherwise none of the messages below are sent on that connection. A relay
message from a client without `relay` in its `hello`/`pair` features, or while the server does not
advertise it → `error` `FEATURE_DISABLED` (connection stays open).

## Identifiers

- A computer: its `serverId` (UUID from `welcome`; compared case-insensitively, sent lowercase) and
  `serverName`.
- A transfer: `id`, a **lowercase** UUID (36 chars) chosen by the sending computer.

## Messages (JSON text frames, ≤ 64 KiB as always)

phone → computer:

```jsonc
{ "type": "peers", "peers": [{ "id": "<serverId>", "name": "<serverName>" }] }   // ≤ 8 entries, name 1..128 chars, no control chars
{ "type": "clipRequest", "requestId": "<1..128 chars>", "to": "<serverId>" }
```

- `peers`: the *other* relay-capable computers connected right now. Sent after `welcome`/`layout` and
  whenever the set changes; each message replaces the previous list; `[]` = none. An entry with the
  receiving computer's own id is ignored. The list is forgotten when the connection closes.
- `clipRequest`: send this computer's clipboard to `to`. Answered by a clipboard `xferOffer` carrying the
  same `requestId`, or by `xferCancel` with a fresh random `id`, a reason and that `requestId`.
  Rate-limited like `press` (excess dropped, `RATE_LIMITED` at most once per second).

computer ↔ phone ↔ computer (the phone forwards each to the other side; for `xferOffer` it replaces `to`
with `from`):

```jsonc
// sender → phone
{ "type": "xferOffer", "id": "<uuid>", "to": "<serverId>", "purpose": "files" | "clipboard",
  "files": [{ "path": "Holiday/beach.jpg", "size": 2109497 }], "total": 2109497,
  "clip": { "kind": "text" | "image" },          // purpose "clipboard" only (required there)
  "requestId": "<…>" }                            // optional: the clipRequest this answers
// phone → receiver: the same without "to", with "from": { "id": "<serverId>", "name": "<serverName>" }

{ "type": "xferAccept",   "id": "<uuid>", "resume": [{ "index": 0, "offset": 0 }] }   // receiver → sender
{ "type": "xferProgress", "id": "<uuid>", "received": 1048576 }                       // receiver → sender
{ "type": "xferEnd",      "id": "<uuid>", "sha256": ["<64 hex>", …] }                 // sender → receiver
{ "type": "xferDone",     "id": "<uuid>", "ok": true, "saved": "<file or folder name>" }
{ "type": "xferDone",     "id": "<uuid>", "ok": false, "reason": "<code>" }           // receiver → sender
{ "type": "xferCancel",   "id": "<uuid>", "reason": "<code>", "requestId": "<…>" }    // anyone; requestId optional
```

- `purpose: "clipboard"`: exactly one file, `clipboard.txt` (UTF-8, `clip.kind` `text`) or
  `clipboard.png` (`clip.kind` `image`). The receiver writes it to its clipboard instead of saving it.
- `xferAccept.resume`: one entry per file, the bytes already held (0 for new files).
- `xferProgress.received`: total bytes held over all files; sent at least every **1 MiB** and at the end.
- `xferEnd.sha256`: one lowercase hex SHA-256 per file, in `files` order, over the whole file.
- **Before** `xferEnd`, a failure is `xferCancel`; **after** it, `xferDone ok:false`
  (`HASH_MISMATCH`, `ERROR`, `UNSUPPORTED`).
- Reason codes (`^[A-Z_]{1,32}$`; unknown codes are accepted and shown generically):
  `CANCELLED`, `PEER_GONE`, `TOO_LARGE`, `NO_SPACE`, `BAD_PATH`, `HASH_MISMATCH`, `DISABLED`,
  `EMPTY_CLIPBOARD`, `UNSUPPORTED`, `TIMEOUT`, `ERROR`.
- The phone answers an `xferOffer` whose `to` isn't connected with `xferCancel PEER_GONE`.
- Malformed → `BAD_MESSAGE` (stays open). `xferAccept` for an id the computer doesn't know →
  `xferCancel ERROR`. A repeated `xferOffer` for a transfer the receiver has finished repeats its
  `xferDone`/`xferCancel`; the same id with different files → `xferCancel ERROR`.

## Data: binary frames `MDX1`

```
bytes 0..3    ASCII "MDX1"                      magic (camera frames start FF D8: no clash)
bytes 4..19   transfer id, 16 raw UUID bytes
bytes 20..23  file index, u32 big-endian
bytes 24..31  offset in that file, u64 big-endian
bytes 32..    payload, 1..262144 bytes (256 KiB)
```

- Both directions, on the existing WebSocket, only after authentication and only while both ends list
  `relay`. Servers advertising `relay` accept binary messages up to **256 KiB + 32 bytes** (more → close
  1009, unless the `camera` limit of 2 MiB applies); text frames stay at 64 KiB.
- Server dispatch of every client binary frame: `MDX1` → transfers; `FF D8` → camera (v1.5); anything
  else is **dropped silently**.
- The sender streams files in order from the `xferAccept` offsets. **Flow control is end to end:** the
  sender keeps at most **4 MiB** sent beyond the receiver's last `xferProgress.received`. The phone
  forwards chunks as they arrive, unchanged.
- The receiver writes chunks to `<downloadDir>/.partial/<id>/<index>`. A chunk that leaves a gap, has an
  unknown index, or ends past the file's declared size → `xferCancel ERROR` and the partial data is
  deleted. A chunk wholly or partly **below** what is already held is not an error: the held part is
  skipped (chunks in flight across a resume). A frame for an unknown or finished transfer, or a frame
  that isn't a valid `MDX1` frame and can't be tied to an active transfer, is dropped.

## Limits and safety (the receiver enforces; the sender pre-checks)

- `total` ≤ **2 GiB**; ≤ **1000** files; each `size` ≥ 0; the sizes sum to `total` (else `ERROR`).
  Over a limit → `TOO_LARGE`.
- Paths: relative, `/`-separated; each component 1..255 UTF-8 bytes; whole path ≤ 1024 bytes; no
  `.`/`..`, empty components, leading `/`, `\`, `:`, C0/C1 control characters or malformed Unicode;
  no Windows-reserved names (`CON`, `PRN`, `AUX`, `NUL`, `COM0`–`COM9`, `LPT0`–`LPT9`, with or without
  an extension, any case). Two paths equal after case folding and NFC, or a path that is both a file and
  a folder → `BAD_PATH`. Files are only written inside the download folder (re-checked after joining).
  A Windows receiver replaces `<>"|?*` and trailing dots/spaces with `_` when placing files.
- Free space on the download folder's volume ≥ `total` + **64 MiB**, else `NO_SPACE`.
- Clipboard text ≤ **16 MiB** and valid UTF-8; image ≤ **64 MiB** and a PNG. The clipboard is written only
  after the hash checks out. Clipboard data is kept in memory only, never on disk. A receiver that
  can't write images (the CLI) answers `UNSUPPORTED`.
- Placement after every hash checks out: one file → `<downloadDir>/<name>`; several files →
  `<downloadDir>/<from name> <YYYY-MM-DD HH.MM>/<path>`. Nothing is overwritten: ` (2)`, ` (3)`… go
  before the extension (or after a folder name). `xferDone.saved` is that file or folder name.
- Settings (machine-only, `settings.json`, never in deck bundles): `relay.receiveFiles` (default true),
  `relay.receiveClipboard` (default true), `relay.downloadDir` (default `~/Downloads/MobiDeck`). When the
  matching switch is off → `xferCancel DISABLED`.
- When a transfer finishes, the receiver shows a notification ("3 files from MacBook Pro",
  "report.pdf from MacBook Pro", "Clipboard from MacBook Pro: paste with ⌘V"). Notifications never
  contain file contents or clipboard text.

## Resume

- If a connection to the phone drops mid-transfer, both computers pause the transfer and keep its state
  for **10 minutes** (the receiver keeps its partial data and a manifest, so this also survives a restart
  of the receiving computer until the 24 h cleanup).
- When both are connected again, the phone re-sends the **same `xferOffer`** (same `id`) to the receiver;
  the receiver answers `xferAccept` with the bytes it holds; the sender continues from those offsets on
  the connection the accept arrived on. A partial file longer than declared is truncated.
- After 10 minutes paused, each computer gives up on its own (`PEER_GONE`; the receiver deletes its
  partial data), and the phone sends `xferCancel PEER_GONE` to whoever is still there. An offer nobody
  accepts within 10 minutes fails with `xferCancel TIMEOUT`.
- On startup, a receiver deletes partial transfers whose newest data is older than **24 h**.

## Key actions

```jsonc
{ "type": "sendClipboard", "to": "other" | "<serverId>", "toName": "Gaming PC" }   // toName optional, ≤ 64 chars
{ "type": "sendFiles",     "to": "other" | "<serverId>", "toName": "Gaming PC" }
```

- `"other"` means the only connected peer; with none or several, the press answers `ok:false` with a
  message saying so. A named peer must be connected now. Never this computer itself.
- `sendClipboard` sends text if there is any, else an image (PNG). `sendFiles` opens the computer's
  native picker (desktop app only; the CLI answers `ok:false` "needs the MobiDeck app"); the press is
  answered `ok:true` at once and the transfer starts after the user picks. Folders are sent as their
  files with relative paths; symlinks are never followed; unreadable files are skipped.
- Neither can be a step of a `multi` action.

## Error codes (v1.6)

No new `error` codes: `BAD_MESSAGE` (malformed relay message) and `FEATURE_DISABLED` (relay message
without `relay` on both ends). Transfer failures use the reason codes above, inside `xferCancel` /
`xferDone`.
