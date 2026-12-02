# MobiDeck desktop companion

The "Stream Deck software" for the MobiDeck Android app. The phone shows a grid of keys; when
you press one, the phone sends "key X was pressed" and this companion runs the action you
configured for that key on your computer. Works on **macOS** and **Windows**.

The wire protocol is specified in [`../protocol/PROTOCOL.md`](../protocol/PROTOCOL.md)
(v1 plus the v1.1 key images, v1.2 Touch strip and v1.3 named icons extensions).

There are two ways to run it — they are interchangeable and share the same data directory
(`~/.mobideck`, or `$MOBIDECK_HOME`), so paired phones and your profile carry over:

- the **desktop app** (recommended): a menu-bar / notification-area app with a small window;
- the **command line** (`npm start`), handy for development.

Run only one at a time: both listen on port 7710.

## Desktop app

### Install

- **macOS**: open `MobiDeck-<version>-arm64.dmg` (Apple silicon) or `-x64.dmg` (Intel) and drag
  **MobiDeck** to Applications. Start it from Applications; it lives in the **menu bar** (no Dock
  icon).
- **Windows**: run `MobiDeck-Setup-<version>.exe`. MobiDeck lives in the **notification area**
  (left-click opens the window, right-click the menu). Allow it through Windows Defender Firewall
  on **Private networks** when asked.

### Menu bar / tray

The menu shows the status (*Running · 2 phones connected*) and has **Show pairing code…**,
**Open profile.json**, **Reveal config folder**, **Start at login** and **Quit MobiDeck**.

The window shows the computer's name, its LAN address(es) and port for manual entry on the phone,
the **pairing code** in large digits, your paired phones (with **Remove**, which unpairs and
disconnects the phone immediately), the most recent key failures, and on macOS the
**Accessibility** status. If port 7710 is taken — usually because the command-line companion is
still running — the window says so; quit the other one and press **Retry**.

### Add apps from the MobiDeck window

The easiest way to set up your keys: open the MobiDeck window (menu bar → **Edit deck…**). The
right side shows your deck exactly as the phone does — same pages, same grid, same icons.

- **Click an empty key** (or **Add key**) and stay on the **Apps** tab to pick one of the apps installed on this computer. The
  list shows each app's real icon; type to filter, use ↑/↓ and Enter to choose. The key gets the
  app's name as its label and the app's own icon — no emoji or picture to choose. **Refresh** in
  the picker re-scans after you install something new.
  - macOS: apps in `/Applications`, `/Applications/Utilities`, `/System/Applications` (and its
    `Utilities`), `~/Applications`, including one folder level down
    (`/Applications/Adobe X/X.app`).
  - Windows: the shortcuts in your Start Menu (all-users and your own), minus uninstallers,
    help and readme links.
- **Click a key** to rename it, **Change…** it to another app or action (see below), pick its
  **Icon…**, or remove it.
- **Drag** a key onto another key to swap them, or onto a page tab to move it to the first free
  key on that page. Use **＋** to add a page, **Rename page**, and **Delete page** (empty pages
  only).
- **Add key** fills the first free key on the current page, or (when it is full) an “Apps” /
  “Actions” page with room, starting a new one if needed.

Every change is saved to `profile.json` immediately and reaches connected phones within a
moment. The window writes the file safely (a temporary file renamed into place, still readable
only by you); if you edited `profile.json` by hand in the meantime, the window reloads your
version instead of overwriting it. The first time the window rewrites a hand-formatted file, the
previous version is kept as `profile.json.bak`. Fields the window doesn't know about are kept.

### Add actions from the window

Removed one of the example keys, or want a key that isn't an app? The same picker has an
**Actions** tab: a searchable list, grouped like this, each with the icon the phone will show.

| Group | Actions | macOS | Windows |
|---|---|---|---|
| Media | Play/Pause, Next track, Previous track | system media keys: controls whatever is playing (pick Music or Spotify in the form to always target that app) | media keys (whichever player is active) |
| Sound | Volume up, Volume down, Mute | system volume | media keys |
| System | Screenshot (selection) | ⌘⇧4 | opens Snipping (`ms-screenclip:`) |
| | Screenshot (full screen) | ⌘⇧3 | — |
| | Lock screen | ⌃⌘Q | `rundll32 user32.dll,LockWorkStation` |
| | Sleep display | `pmset displaysleepnow` (locks too if your Mac requires a password after the display sleeps) | — |
| | Wake display | `caffeinate -u -t 2`: screen on at the login prompt, ready for Touch ID / Apple Watch; never types a password | — |
| | Keep awake (on/off) | toggles a `caffeinate -dimsu -t 43200` (press again to stop; ends by itself after 12 h) | — |
| | Mission Control / Task view | ⌃↑ | Task view (shell CLSID) |
| | Show desktop | F11 | Show desktop (shell CLSID) |
| | Emoji & symbols | ⌃⌘Space | — |
| | Spotlight / Start & search | ⌘Space | Ctrl+Esc |
| Custom | **Keyboard shortcut…** | record it: click the box, press the keys | same (no Windows key: SendKeys can't press it) |
| | **Type text…** | multi-line text, up to 2000 characters | same |
| | **Open website…** | an `http(s)://` address (`example.com` gets `https://`) | same |
| | **Open file or folder…** | **Choose file…** / **Choose folder…** (the system dialog) | same |
| Advanced | **Run shell command…** | `/bin/sh`; read the warning | PowerShell |

Choosing an entry shows a short form with the **Label** (pre-filled: the shortcut, the site's
host name, the file name, …; up to 24 characters) and whatever that action needs; **Add** (or
**Save** when changing a key) writes it. System actions are written with both a `mac` and a
`windows` variant, like the example profile, so the profile also works on your other computer;
shortcuts, files and shell commands are written for this computer only. An entry this computer
can't do is greyed out (“Not available on Windows”). Keys get an id like `system-lock`,
`hotkey-cmd-c` or `url-github-com` (with `-2`, `-3`, … if it is taken), the entry's icon, no
glyph and no colours.

Safety: the window never sends an action. It sends the entry's name and the form's fields, and
the MobiDeck process builds the action itself from its own list, checks every field (web
addresses, text length, shortcut key names), validates the whole profile and only then writes it
(the same safe, conflict-checked write as above). A file or folder can only come from the
system dialog that MobiDeck itself showed in the last ten minutes, so nothing in the window can
point a key at another path. On macOS, files and folders open through `/usr/bin/open` with the
path quoted; an `.app` you choose opens as an app.

Some shortcuts never reach the recorder because the system takes them first (⌘Space, ⌘Tab,
Ctrl+Alt+Del); those are under **System**. Multi-step (`multi`) actions are still written in
`profile.json`.

**Icon…** on a key opens all 71 icons (searchable). Choosing one sets the key's `icon`; on an
app key or a key with a picture it also hides the picture (`"image": null`), because the phone
shows a picture before an icon. **Automatic** removes the chosen icon again (and brings an
app's picture back).

### Touch strip tab

The window's **Touch strip** tab (next to **Deck**) sets up the strip phones show along the deck
(see [Touch strip](#touch-strip) below): turn it on/off, the **Esc** key, the **function keys**,
and which **controls** sit on the right (tick to show, ↑/↓ to order). A live **preview** shows the
strip for the app currently in front on this computer, with its name and icon — switch to another
app and the preview follows (MobiDeck's own window is ignored). Changes are saved to
`profile.json` the same safe way as deck edits. Per-app buttons are defined in `profile.json`; the
tab shows how.

### Grant Accessibility to MobiDeck (macOS)

Hotkey and text keys send keystrokes, which macOS only allows for apps you approve. In the
window, click **Grant access…**: MobiDeck is added to *System Settings → Privacy & Security →
Accessibility* and that pane opens. Turn **MobiDeck** on, then quit and reopen MobiDeck. The
window re-checks whenever it gets focus and shows **Allowed** once it works.

This is the main reason to use the app instead of `npm start`: macOS grants the permission to the
app that *launched* the process, so with the CLI you would have to approve your terminal or IDE.

### Start at login

Tick **Start at login** in the menu (uses the OS login-item setting; untick to remove it).

### Building it

```sh
npm install
npm run app        # build and run in development (Electron)
npm run dist:mac   # release/MobiDeck-<v>-arm64.dmg and -x64.dmg   (run on macOS)
npm run dist:win   # release/MobiDeck-Setup-<v>.exe (NSIS)            (run on Windows)
npm run pack:mac   # just the .app in release/mac-<arch>/, faster
npm run icons      # regenerate assets/ (icons are committed)
```

Development-only environment variables for `npm run app`: `MOBIDECK_HOME` (data dir),
`MOBIDECK_PORT`, `MOBIDECK_ELECTRON_USER_DATA` (Electron's own cache), `MOBIDECK_NO_MDNS=1`
(don't announce on the network, so phones don't find a test instance),
`MOBIDECK_DEV_SCREENSHOT=<png>` / `MOBIDECK_DEV_PICKER_SCREENSHOT=<png>` /
`MOBIDECK_DEV_STRIP_SCREENSHOT=<png>` (save the window / the app picker / the Touch strip tab), and `MOBIDECK_DEV_ADD_APPS="Calculator,Safari"` (+ optional
`MOBIDECK_DEV_ADD_APPS_AFTER_MS`) to add installed apps through the same code path as the picker,
`MOBIDECK_DEV_ADD_ACTIONS='[{"entryId":"mute"},{"entryId":"open-website","params":{"url":"github.com"}}]'`
(+ optional `MOBIDECK_DEV_ADD_ACTIONS_AFTER_MS`, and `MOBIDECK_DEV_PICK_PATH=<path>` to stand in
for the open dialog) to add actions the way the Actions tab does, and
`MOBIDECK_DEV_ACTIONS_SCREENSHOT` / `MOBIDECK_DEV_FORM_SCREENSHOT` / `MOBIDECK_DEV_ICONS_SCREENSHOT`
(with `MOBIDECK_DEV_SCREENSHOT`) to save the Actions tab, the shortcut recorder and the icon
chooser. The `…ADD_…` and `…PICK_PATH` variables are ignored in packaged builds.

**Code signing.** The signing identity is read only from the environment:
`CSC_NAME="Developer ID Application: …"` (from your keychain) or `CSC_LINK` + `CSC_KEY_PASSWORD`
(a `.p12`); `WIN_CSC_LINK` for Windows. Without them, macOS builds are **ad-hoc signed** and
Windows installers are unsigned — fine for trying it locally, but:

- macOS ties the Accessibility grant to the app's signature. An ad-hoc signature changes with
  **every rebuild**, so each new build loses the grant (remove the stale MobiDeck entry and add
  it again). A **Developer ID** signature stays the same across versions, so users grant it once.
  It is also what Gatekeeper expects for downloaded apps (notarize it for distribution).
- Unsigned Windows installers trigger a SmartScreen warning.

macOS builds use the hardened runtime with `build/entitlements.mac.plist`
(`com.apple.security.automation.apple-events` for media/keystroke Apple Events; the
`NSAppleEventsUsageDescription` string is set in Info.plist). Ad-hoc builds use
`build/entitlements.adhoc.mac.plist`, which adds `disable-library-validation` (required for
ad-hoc signing under the hardened runtime).

## Command line

Requires Node.js 24 or newer (TypeScript runs directly through Node's built-in type stripping;
there is no build step).

```sh
npm install
npm start
```

On start the companion prints:

- the server name (your computer's name),
- every LAN IPv4 address with the port (default **7710**) for manual entry on the phone,
- the 6-digit **pairing code**.

It also advertises itself over mDNS as `_mobideck._tcp`, so the phone normally finds it
without typing anything.

On first run it creates `~/.mobideck/profile.json` from
[`examples/profile.example.json`](examples/profile.example.json). To add apps, use the desktop
app's window (see *Add apps from the MobiDeck window*). Editing `profile.json` by hand is the
advanced path, for every other kind of action: the companion reloads it as soon as you save and
pushes the new layout to connected phones. If an edit is invalid, the error is printed and the
last good profile stays active.

### Commands

| Command | What it does |
|---|---|
| `npm start` / `node src/main.ts [start] [--port <n>]` | Run the companion (default). |
| `node src/main.ts devices` | List paired phones (id, name, paired at, last seen). |
| `node src/main.ts revoke <deviceId>` | Unpair a phone. A connected phone is disconnected on its next key press. |

Environment: `MOBIDECK_HOME` overrides the data directory (default `~/.mobideck`),
`MOBIDECK_PORT` overrides the port.

## Pairing

1. Start the companion; it prints a 6-digit code.
2. On the phone, pick the computer (or enter `IP:7710`) and type the code.
3. The phone receives a per-device token and stores it; from then on it reconnects without a code.

Rules:

- A code is **single-use**: it rotates after every successful pairing (the new code is printed).
- After **5 wrong codes** the code rotates, so guessing is not practical.
- Only a SHA-256 hash of each token is stored, in `~/.mobideck/devices.json`. The raw token
  exists only on the phone.
- Re-pairing the same phone replaces its old token.

## Profile reference (`~/.mobideck/profile.json`)

*Advanced.* For apps, the window writes this for you; a key added there looks like
`{ "id": "app-safari", "slot": 3, "label": "Safari", "action": { "mac": { "type": "openApp", "app": "/Applications/Safari.app" } } }`
(on Windows the `app` is the Start Menu `.lnk` path). The file is strict JSON — comments are not
allowed (the `jsonc` below is only for explanation).

Same shape as the wire Profile in PROTOCOL.md, plus a required `action` on every key. The
`action` never leaves your computer: the phone only receives labels, glyphs and colours.

```jsonc
{
  "name": "Streaming",          // 1..64 chars
  "columns": 5,                 // 1..8
  "rows": 3,                    // 1..6
  "pages": [                    // 1..20 pages
    {
      "id": "main",             // [A-Za-z0-9_-]{1,64}, unique
      "name": "Main",           // 1..32 chars
      "keys": [                 // at most columns × rows
        {
          "id": "obs-record",   // [A-Za-z0-9_-]{1,64}, unique across the WHOLE profile
          "slot": 0,            // 0..columns*rows-1, row-major, unique per page
          "label": "Record",    // ≤ 24 chars, may be ""
          "icon": "record",     // optional named icon (v1.3) — see Icons
          "glyph": "⏺",         // optional, 1..4 chars: a text/emoji fallback
          "background": "#C9303A", // optional #RRGGBB
          "foreground": "#FFFFFF", // optional #RRGGBB
          "image": "~/icons/obs.png", // optional: file, "app:<name>" or null — see Key images
          "action": { "type": "hotkey", "keys": ["cmd", "shift", "r"] }
        }
      ]
    }
  ]
}
```

Lengths are counted in UTF-16 code units (what JavaScript and Kotlin call `length`), so a
single emoji may count as 2. Unknown fields are ignored and are never sent to the phone.

### Key images

A key can show a real picture instead of its glyph (the glyph stays as the fallback while the
image loads or if it can't be loaded):

```jsonc
// A picture of your own: PNG, JPEG, ICNS or ICO. "~" is your home folder; a relative path is
// relative to the folder that holds profile.json.
{ "id": "obs", "slot": 0, "label": "OBS", "image": "~/icons/obs.png",
  "action": { "type": "hotkey", "keys": ["cmd", "shift", "r"] } }

// The real icon of an installed app. macOS: an app name or a .app path;
// Windows: an exe name or path, or a name Windows can find ("chrome", "notepad").
{ "id": "music", "slot": 1, "label": "Music", "image": "app:Spotify",
  "action": { "type": "media", "command": "playPause", "app": "Spotify" } }

// Automatic: a key whose action (or its variant for this OS) is a single openApp shows that
// app's icon without any "image" field.
{ "id": "notes", "slot": 2, "label": "Notes",
  "action": { "type": "openApp", "app": "Notes" } }

// null turns the automatic icon off and keeps the glyph.
{ "id": "calc", "slot": 3, "label": "Calc", "glyph": "🧮", "image": null,
  "action": { "type": "openApp", "app": "Calculator" } }
```

Images are converted to PNG of at most 256×256 px (macOS: `sips` and AppKit via `osascript`;
Windows: PowerShell + System.Drawing) and sent to the phone by content hash, so the phone caches
them. Conversion happens after the profile loads and again when you edit it (unchanged files are
not converted again). The layout never waits more than ~3 s for images: if they take longer,
the phone gets the layout without them and an update as soon as they are ready. An image that
can't be loaded (missing file, unknown app) is logged once and that key just keeps its glyph.

On Windows, app icons come from the executable's associated icon (32×32), and ICNS files are
not supported.

### Icons

Keys (and Touch strip items) can show a **named icon** that the phone draws in its own calm,
monochrome line style — the same on every phone, unlike emoji:

```jsonc
{ "id": "rec", "slot": 0, "label": "Record", "icon": "record", "action": { … } }
```

Names (the full list is in PROTOCOL.md, *v1.3*): `play-pause` `play` `pause` `stop` `previous`
`next` `rewind` `fast-forward` `shuffle` `repeat` · `volume` `volume-down` `volume-up` `mute` `mic`
`mic-off` · `brightness` `brightness-down` `brightness-up` `screenshot` `window` `grid`
`mission-control` · `escape` `lock` `sleep` `power` `settings` `search` `keyboard` `emoji` `fn` ·
`globe` `back` `forward` `reload` `new-tab` `close` `home` `link` `folder` `file` `download` ·
`copy` `paste` `cut` `undo` `redo` `bold` `italic` `underline` `checklist` `comment` `duplicate` ·
`terminal` `code` `run` `debug` `split` `clear` · `message` `mail` `camera` `record` `phone` ·
`star` `heart` `bolt` `bell` `text` `command`. Anything else is rejected when the profile loads.

A key with neither `image` nor `icon` gets an icon from its action automatically: media
play/pause/next/previous/volume/mute → the matching icon, `openUrl` → `globe`, `text` → `text`,
`shell` → `terminal`, screenshot shortcuts (⌘⇧3/4/5, Ctrl+Alt+S) → `screenshot`, ⌘/Ctrl +
C/V/X/Z/F/… → `copy`/`paste`/`cut`/`undo`/`search`/…, other hotkeys → `keyboard`, a `multi` →
its steps' common icon or `command`. `openApp` keys get the app's real icon instead. A `glyph` you
set is still sent as the fallback for older phones (newer phones prefer the icon), and `"image":
null` turns the automatic picture *and* icon off.

`background` / `foreground` colours still work, but phones (and the window) may show them as a
thin accent instead of filling the key. The example profile uses icons and no colours.

### Action types

```jsonc
// Keyboard shortcut: zero or more modifiers + exactly one key.
{ "type": "hotkey", "keys": ["cmd", "shift", "4"] }
```

- Modifiers: `cmd`, `ctrl`, `alt` (Option on macOS), `shift`, `win`.
  On macOS `win` is treated as `cmd`. **Windows cannot press the Windows/Command key** (SendKeys
  has no way to), so `cmd`/`win` inside a `windows` variant is a config error; in a shared action
  it reports "Not available on this computer" when pressed on Windows.
- Keys: `a`–`z`, `0`–`9`, `[`, `]`, `/`, `f1`–`f24`, `enter`, `tab`, `space`, `escape`,
  `backspace`, `delete`, `up`, `down`, `left`, `right`, `home`, `end`, `pageup`, `pagedown`.
  Case-insensitive.
  macOS has no F21–F24; Windows SendKeys only goes up to F16.
- Anything else is rejected when the profile is loaded.

```jsonc
{ "type": "openUrl", "url": "https://example.com" }   // http and https only
{ "type": "openApp", "app": "Spotify" }               // mac: `open -a` (name or .app path); windows: Start-Process (name, exe/.lnk path or alias such as "notepad")
{ "type": "media", "command": "playPause", "app": "Spotify" }
// command: playPause | next | previous | volumeUp | volumeDown | mute
// No `app`: play/pause/next/previous are the real media keys (whatever is playing; needs Accessibility).
// `app` (mac only, e.g. "Spotify") always sends them to that player instead.
// On Windows the system media keys are sent and `app` is ignored.
{ "type": "text", "text": "Hello!" }                  // types the text (≤ 2000 chars)
{ "type": "shell", "command": "say done" }            // mac: /bin/sh -c; windows: PowerShell -Command
{ "type": "multi", "actions": [ { … }, { … } ], "delayMs": 100 }
// runs actions in order, waiting delayMs (default 100, max 10000) between them; up to 20 actions, nested ≤ 3 deep.
// If any step can't run on this computer, nothing runs.
```

Per-platform variant — use a different action on each OS:

```jsonc
{
  "mac":     { "type": "hotkey", "keys": ["cmd", "shift", "4"] },
  "windows": { "type": "hotkey", "keys": ["ctrl", "alt", "s"] }
}
```

If the current OS has no variant, pressing the key answers `ok:false`, "Not available on this
computer". Each action process is killed after 15 s, so `shell` commands should hand off to
background work rather than run for a long time.

## Touch strip

Like the MacBook Pro Touch Bar (2016–2023), phones can show a **strip** along the deck (protocol
*v1.2*):

```
[ esc ]  [ fn ]  |  app buttons — follow the app in front on this computer  |  ☀︎━━  🔈━━  mute  ⏯
```

- **Esc** on the left, and **fn** to show F1–F12 in place of the app buttons.
- **App buttons** in the middle follow the computer's **frontmost app**. Built-in defaults, modelled
  on what Apple's own apps put on the Touch Bar:

  | App | Buttons |
  |---|---|
  | Safari, Chrome, Firefox, Arc, Edge, Brave | Back, Forward, Reload, Address bar (⌘L), New Tab, previous/next tab |
  | Finder | Back, Forward, Quick Look (space), New Folder |
  | File Explorer (Windows) | Back, Forward, Up, New Folder |
  | Terminal / Windows Terminal, iTerm2 | New Tab, Clear (⌘K), Split (⌘D) |
  | VS Code, Cursor | Run (Ctrl-F5), Debug (F5), Find, Comment line, Go to File |
  | Android Studio, IntelliJ, WebStorm and other JetBrains IDEs | Run, Debug, Find, Comment line, Go to File |
  | Messages, Slack, Discord, WhatsApp, Telegram | emoji scrubber |
  | Music, Spotify | previous / play-pause / next (sent to that player) |
  | Notes, TextEdit | Bold, Italic, Underline, Checklist (Notes), emoji scrubber |
  | anything else | previous / play-pause / next |

  On Windows the shortcuts use Ctrl (or the Windows convention, e.g. Alt+← for Back).
- **Controls** on the right: **Brightness** and **Volume** sliders, **Mute**, **Play/Pause** by
  default; **Previous** and **Next** are available too.

Switching to MobiDeck's own window doesn't change the strip. The frontmost app is only watched
while a phone is connected (or the window's Touch strip tab is open).

### Configuring it (`touchStrip` in profile.json)

Everything is optional; without a `touchStrip` block you get the defaults above.

```jsonc
"touchStrip": {
  "enabled": true,          // false: phones show no strip
  "escape": true,           // the Esc key on the left
  "functionKeys": true,     // fn → F1…F12
  "controls": ["brightness", "volume", "mute", "playPause"],   // order kept; also "previous", "next"
  "builtInApps": true,      // false: don't use the built-in per-app buttons
  "items": [                // your buttons for apps without their own list (default: media buttons)
    { "id": "obs", "label": "Record", "icon": "record", "action": { "type": "hotkey", "keys": ["cmd", "shift", "r"] } },
    "emoji"
  ],
  "apps": {                 // per app: app name, macOS bundle id, or Windows exe name ("chrome" / "chrome.exe")
    "Safari": [
      { "id": "reader", "label": "Reader", "icon": "file", "action": { "type": "hotkey", "keys": ["cmd", "shift", "r"] } }
    ],
    "com.microsoft.VSCode": [
      { "id": "faces", "kind": "scrubber", "label": "Faces", "icon": "emoji", "items": [
        { "glyph": "🙂", "action": { "type": "text", "text": "🙂" } },
        { "label": "LGTM", "action": { "type": "text", "text": "LGTM" } }
      ] }
    ]
  }
}
```

- An item is a **button** (`id`, `label` ≤ 24 chars, `action`, optional `icon`, `glyph`, `image`,
  `background`) or a **scrubber** (`"kind": "scrubber"`, a horizontal list of up to 64 entries, each
  with its own `action`). Actions are exactly the key actions above and never leave this computer.
- The strings `"emoji"` (a scrubber of 24 common emoji that types them), `"mute"`, `"playPause"`,
  `"previous"` and `"next"` place a built-in. Ids are unique per list; the built-in names and
  `esc` can't be used as ids.
- At most 12 items per list and 6 controls. Which list is used: your `apps` entry for the app →
  the built-in defaults for it → your `items` → media buttons.
- On the wire your ids get a `strip:` prefix (`back` → `strip:back`); function keys are `fn:f1` …
  `fn:f12`. A phone can only press ids of the strip it was last sent.

### Sliders

| | macOS | Windows (untested) |
|---|---|---|
| Volume | absolute: AppleScript `volume settings`, 1 % steps | Core Audio (`IAudioEndpointVolume`) through PowerShell |
| Brightness | **relative**: macOS has no public API to set it, so a slide becomes brightness-key presses (16 steps); the level is read through the private `DisplayServices` framework (read only) and is an estimate starting at 50 % if that isn't available | WMI `WmiMonitorBrightnessMethods` — laptop screens only; the slider only appears once a level could be read |

The levels are read about once a second while a phone is connected, so changes made with the
keyboard show up on the phone. Rapid slides are coalesced (one change at a time, always the
latest position), and the phone gets the value actually applied. Changing brightness uses
System Events keystrokes, so it needs the same Accessibility permission as hotkeys.

The helpers that watch the frontmost app and the levels are one long-running `osascript` (macOS)
or PowerShell (Windows) process each, with constant scripts; they stop when no phone is
connected and exit on their own if MobiDeck quits or crashes.

## v1.4 contract: live keys, toggles, gestures, folders, follow-app, snippets, remote input, profiles

The wire format is in [`../protocol/PROTOCOL.md`](../protocol/PROTOCOL.md) ("v1.4"). The work is split
into tracks ([`../protocol/v1.4-plan.md`](../protocol/v1.4-plan.md)). Everything below **validates**
today. Some of it doesn't **do** anything yet: those presses answer
"Not implemented yet in this version of MobiDeck".

### New key fields (`profile.json`)

| field | meaning |
|---|---|
| `holdAction`, `doubleAction` | a second / third action for press-and-hold / double-tap. The phone only waits for a double-tap on keys that have `doubleAction` |
| `toggle` | an on/off key: `{ "builtin": "mute" \| "micMute" \| "keepAwake" \| "doNotDisturb" \| "meetingMute" \| "meetingCamera" \| "meetingHand" }` or `{ "on": action, "off": action }`. Optional `onLabel`, `onIcon`. Can't be combined with `action` |
| `live` | a key that updates itself: `{ "source": "cpu" \| "memory" \| "battery" \| "clock" \| "nowPlaying" \| "unreadMail" }`, optional `intervalMs` (1000–300000). `clock` also takes `format` (`"24h"`/`"12h"`) and `seconds`. `nowPlaying` takes `artwork`. `unreadMail` takes `app`. `action` is optional |
| `folder` | `"<page id>"` of a **hidden** page: tapping opens it on the phone. No action |
| `back` | `true`: returns from a folder. Only allowed on hidden pages |

A key needs exactly one of `action`, `toggle`, `folder` or `back`, unless it is a `live` key
(where `action` is optional). Pages take `"hidden": true` for folder pages, and at least one page
must stay visible.

### New action types

```jsonc
{ "type": "multi", "delayMs": 0, "actions": [ { "type": "hotkey", "keys": ["cmd", "c"] }, { "type": "delay", "ms": 300 }, { "type": "hotkey", "keys": ["cmd", "v"] } ] }
{ "type": "meeting", "command": "toggleMute" }          // toggleMute | toggleVideo | raiseHand | leave; optional "app": zoom | teams | meet
{ "type": "snippet", "snippet": "signature" }          // a snippet from "snippets" (below)
{ "type": "pasteClip", "index": 0 }                    // 0 = newest clipboard item; needs clipboard history ON
```

A `delay` step (0–10000 ms) is only valid inside a `multi`. The pause before a step is the multi's
`delayMs` plus every `delay` step right before it. All pauses of one multi together are at most 60 s.

### New top-level blocks

```jsonc
"followApps": { "enabled": true, "apps": [ { "match": "Safari", "page": "browser" } ], "defaultPage": "main" },
"snippets": [ { "id": "signature", "name": "Signature", "text": "Best regards,\nAhmad — {date}" } ]
```

`match` follows the same rules as `touchStrip.apps`: app name, macOS bundle id, or Windows exe name,
case-insensitive. Snippet placeholders are `{date}`, `{time}`, `{datetime}` and `{clipboard}`; write
`{{` / `}}` for a literal brace. Any other `{…}` is an error.

### Machine settings (`~/.mobideck/settings.json`)

Privacy switches for **this computer**. They are never part of a deck file. If the file is missing or
invalid, everything below is off.

```jsonc
{ "clipboardHistory": { "enabled": false, "maxItems": 8 },   // OFF by default; keeps recent text in memory only
  "remoteInput": { "enabled": false, "pointerSpeed": 1 } }     // OFF by default; trackpad & keyboard mode from the phone
```

### Live keys, toggles and meeting controls (track T1)

Add them from the window: **Add a key → Actions → Live & toggles** or **Meetings** (or write the
fields by hand, see "New key fields"). Keep awake (System) is now a toggle that lights up while it
is on.

**Live keys** refresh only while a phone is connected, and phones only get updates for keys in the
current profile, at most 10 messages per second. A value is sent only when it changed.

| source | shows | default refresh | how it is read |
|---|---|---|---|
| `cpu` | load in %, gauge | 2 s | Node `os.cpus()` tick counters |
| `memory` | % and GB in use, gauge | 5 s | macOS `vm_stat` (app + wired + compressed, like Activity Monitor); Windows `os.freemem()` |
| `battery` | level, gauge, charging icon; "No battery" on desktops | 30 s | macOS `pmset -g batt`; Windows `Win32_Battery` |
| `clock` | time (label) and date (caption) | on the minute (or second with `"seconds": true`) | the computer's clock |
| `nowPlaying` | title, artist, artwork (macOS) | 3 s | Spotify / Music, **only if already running** (never launched); Spotify artwork from its CDN, Music artwork from the track. Not available on Windows |
| `unreadMail` | count as a badge | 30 s | macOS Mail or Microsoft Outlook (`"app": "Outlook"`), Windows Outlook, **only if already running** |

The now-playing key from the picker also plays/pauses on tap.

**Toggles** light up on the phone while on (the phone never flips a key by itself: what you see is
what the computer reports). States are re-read every 2 s and right after a press.

| builtin | macOS | Windows |
|---|---|---|
| `mute` | reads and flips output mute | mute key, no state shown |
| `micMute` | input volume 0 = muted; a press restores the previous level | not available |
| `keepAwake` | lit while MobiDeck's `caffeinate` runs (12 h max) | not available |
| `doNotDisturb` | shows Focus when macOS lets MobiDeck read it (Full Disk Access); can't be switched from the phone | not available |
| `meetingMute` / `meetingCamera` / `meetingHand` | Zoom's shortcut, or Teams' if Zoom isn't running; lit from Zoom's Meeting menu (needs Accessibility) | same shortcuts; no state shown |

A custom toggle (`{ "on": action, "off": action }`) runs `on` and `off` alternately. The computer
remembers its state while the companion runs (it starts off), and a failed action doesn't flip it.

**Meeting controls** use each app's documented shortcuts. Zoom and Teams are brought to the front
first, but only if they are already running. Meet runs in the browser, so its shortcuts go to the
window in front, which must be the Meet tab.

| | Zoom | Teams | Meet |
|---|---|---|---|
| mute | ⇧⌘A / Alt+A | ⇧⌘M / Ctrl+Shift+M | ⌘D / Ctrl+D |
| camera | ⇧⌘V / Alt+V | ⇧⌘O / Ctrl+Shift+O | ⌘E / Ctrl+E |
| raise hand | ⌥Y / Alt+Y | ⇧⌘K / Ctrl+Shift+K | ⌃⌘H / Ctrl+Alt+H |
| leave | ⌘W / Alt+Q (Zoom asks to confirm) | ⇧⌘H / Ctrl+Shift+H | no shortcut |

All of this needs the same Accessibility permission as hotkeys. Windows readers and meeting
scripts were written without a Windows PC and are **untested** there.

### Multi-step keys, hold and double-tap (T2)

Both are made in the window; you don't need to edit profile.json.

- **Steps…** (click a key) opens the step editor: add steps from the same Actions list (or Apps tab)
  as a key, add **pauses** (0–10000 ms), reorder with ↑ / ↓, delete with ✕, and set the **pause
  between steps** (0–10000 ms). It saves a `multi` action. Steps are numbered and checked as you add
  them, and the companion checks the whole list again when you save: at most 20 steps (pauses count),
  at least one step that isn't a pause, and at most 60 s of pauses in total. **Add key → Actions →
  Multiple steps…** makes a new key the same way. Keys with steps show a small `4×` mark in the grid.
- **Hold / 2×…** (click a key) sets a `holdAction` and a `doubleAction`: **Choose action…** picks one
  action, **Steps…** builds a multi-step one, **Remove** clears it. Keys show `H` / `2×` marks.
  Toggle keys can have both (their tap stays the toggle); folder and back keys can't.
- The window never sends an action. It sends catalogue entry ids with checked parameters, app paths
  from the companion's own app scan, pause lengths, and `{ "keep": n }` for a step the key already has.
  The companion builds the action and validates it like a hand edit. On a key that has separate `mac` and
  `windows` actions, only this computer's side changes.
- Phones get `"gestures": ["hold", "double"]` on such keys (only for the gestures the key has). The phone
  fires **hold** after 500 ms while the finger is still down. It waits 300 ms for a second tap only on
  keys that have a double-tap action, so every other key still answers right away. A gesture the key
  doesn't have is answered `ok:false`. Touch strip items stay tap only.

### Folders and follow the frontmost app (track T3)

**Folders.** In the deck editor, **New folder** puts a folder key on the current page and creates a
hidden folder page with a **Back** key in its first slot, then opens that folder for editing. Folder
pages show in the page tabs with a dashed border and a folder icon, and the line under the tabs shows
where the folder lives (`Main › Tools`). Drag any key onto a folder key to move it into that folder
(or onto the folder's tab). Folders can nest. A folder key's menu has **Open folder**; **Remove** (or
**Delete folder** on the folder page) deletes the key and its page once the folder holds nothing
but its Back key. On the phone, folder pages are not part of the swipe: a folder key opens the
folder, and the Back key, the phone's Back gesture or the folder bar's back button leave it. No
press is sent to the computer for folder and back keys.

**Follow the frontmost app.** Below the page actions, *Show "<page>" when … is in front* maps apps to
the current page (pick an installed app, or type a bundle id / Windows exe name). *Other apps* picks a
page for every unmapped app, or keeps the phone where it is. *Switch pages with the app in front*
turns it all off (`followApps.enabled`). While a phone is connected, the companion watches the
frontmost app with the **same** watcher the Touch strip uses (one helper process, shared) and sends
`showPage` when the app changes to one that maps to a page different from the last one it sent; a
phone that connects gets the page of the app that is in front right then. MobiDeck's own window is
ignored. The phone jumps unless its user turned *Follow the computer's app* off in Deck settings
or is holding a key.

```jsonc
"followApps": {
  "enabled": true,
  "apps": [ { "match": "Safari", "page": "browser" }, { "match": "com.microsoft.VSCode", "page": "code" } ],
  "defaultPage": "main"
}
```

Deleting a page also removes the follow-app entries that point at it.

### Clipboard history and snippets (track T4)

**Snippets** are saved texts in the profile (`"snippets"`, above). In the window: **Snippets** (left
column) › **Add** / **Edit** to write one (the `{date}` `{time}` `{datetime}` `{clipboard}` buttons insert
placeholders; deleting a snippet a key still uses is refused). Put one on a key with **Add key ›
Actions › Clipboard & snippets › Snippet…**. At press time the desktop expands the placeholders
(`{date}` → `2026-03-07`, `{time}` → `09:05`, local time; `{clipboard}` → the clipboard's current
text, read once per press) and types the result through the same Unicode typing path as a `text`
key, so emoji and other scripts come out intact. The text is passed in an environment variable and
is never part of a script. Nothing about a snippet goes on the wire except the key's label.

**Clipboard history** is **off by default** and can only be switched on in the window (**Clipboard
history** card). The card says plainly that previews travel to the paired phones **without
encryption**. While it is on **and** a phone is connected, the desktop checks the clipboard about
once a second (macOS: the pasteboard's change count, so the text is read only when something new
was copied; Windows: every 2 s) and keeps the last *n* texts (1–20, default 8):

- in memory only — never written to disk or the log, and forgotten when it is switched off or
  MobiDeck quits;
- text only, at most 2000 characters, newest first, without duplicates;
- **never** items a password manager marks as private (`org.nspasteboard.ConcealedType` /
  `TransientType` / `AutoGeneratedType`, 1Password's marker; Windows'
  `ExcludeClipboardContentFromMonitorProcessing` / `CanIncludeInClipboardHistory`). Their text is
  not even read.

Keys with `{ "type": "pasteClip", "index": n }` (made with **Paste recent clipboard item…**, or all at
once with **Add a Clipboard page to the deck**) get a preview of item *n* — at most 24 characters,
never the full text — as their label via `keyState`, and only on phones that render `keyState`.
Pressing one types the full text in the app in front (the user's clipboard is left as it is). With
history off, no clipboard data is sent at all and these keys answer "Clipboard history is off on
the computer". Typing needs the Accessibility permission on macOS, like `text` keys.

Code: `src/clipboard/history.ts` (the service), `src/clipboard/os-reader.ts` (the constant read-only
JXA / PowerShell readers; tests only build them and feed canned output), `src/snippets/expand.ts`,
`src/actions/prepare.ts` (snippet / pasteClip → `text` at press time), `src/snippets/edit.ts` and
`src/clipboard/page-edit.ts` (editor edits), `app/clipboard-model.ts` and `app/renderer/clipboard.ts`
(window).

### Remote input: trackpad & keyboard mode

Turn on **Remote input** in the MobiDeck window's sidebar. It's off by default, and the
**Pointer speed** slider (0.25×–4×) sits under the switch. Both are saved to `settings.json`. While
remote input is on, the desktop advertises the `pointer` and `keyboard` features, and phones show a
trackpad button in the deck's rail. While it is on, **every paired phone** can move the pointer,
click and type on this computer. Switching it off releases any held button straight away.

- **What the phone sends.** `pointer` and `scroll` carry relative moves, which the desktop scales
  by the pointer speed. Fractions of a pixel are carried over, so slow moves don't get lost.
  `click` has three states: `click`, and `down` / `up` for drags. A button left down is released
  after 10 s, or when the phone disconnects. Text arrives as `typeText`, and Return, Tab, the
  arrow keys, Backspace and shortcuts arrive as `typeKey`. The server clamps every value and
  rate-limits it: 120/s for pointer and scroll, 30/s for clicks and typing.
- **How events are posted.** One long-lived helper process is started the first time it's
  needed and stopped when you switch remote input off. It reads one command per line on stdin,
  so events keep their order and each one takes well under a millisecond (`src/remote-input/`).
  - **macOS:** `osascript -l JavaScript` posts CGEvents. Moves become drags while a button is
    held, double-clicks are counted the way macOS counts them, scrolling is pixel-precise, text
    is typed as Unicode (emoji included), and shortcut keys go by key position.
  - **Windows:** PowerShell calls `SendInput`. Windows doesn't deliver input to elevated
    (administrator) windows, and says so.
  - The script is a constant. Phone input only ever reaches it as numbers, whitelisted letters
    or base64 text, never as script source.
- **Accessibility (macOS).** Remote input needs the same permission as hotkey keys. Without it,
  the window shows the Accessibility card. The phone gets one error, at most every 2 s, instead
  of one for every pointer move.
- **Development.** Tests use a fake backend and a fake child process, so nothing is ever posted.
  To check that the real macOS script builds its events, start it with `MD_INPUT_DRY_RUN=1`
  (`macInputHelperSpawn({ dryRun: true })`). It then builds every CGEvent, doesn't post it, and
  answers `ok dry <event summary>`.

### Decks (profiles), deck files and QR pairing (track T6)

**Several decks.** Your existing `~/.mobideck/profile.json` is the deck with id `default`. Nothing
moves when you upgrade, so it stays active until you pick another deck. Every other deck is
`~/.mobideck/profiles/<id>.json`. Each one uses the same format and the same validation as
profile.json, and has the same private permissions. A deck's name is the `name` inside its file.
Its id is made from that name when the deck is created (`Streaming Setup` → `streaming-setup`) and
never changes. You can have up to 50 decks. The active deck is saved as `activeProfile` in
`settings.json`. If that file is missing or invalid, MobiDeck starts on profile.json and logs why.

- **Window → Decks:** **Use** switches the deck shown on every phone. **New deck** makes one empty
  page with the current grid size. **Rename** and **Duplicate** do what they say. **Delete**
  needs a second click to confirm. profile.json can't be deleted. If you delete the active deck,
  every phone switches to profile.json first. The deck editor and the file watcher always work
  on the active deck's file. The tray's "Open profile.json" opens the active deck's file too.
- **From the phone:** Deck settings list the decks (`profiles` message), and tapping one sends
  `selectProfile`.
- **The active deck is global, not per phone.** A key runs its action on this one computer, so
  if two phones showed two different decks, what a key does would depend on which phone you hold.
  PROTOCOL.md §Profiles defines it as global too. A switch from any phone or from the window sends
  every phone the new `layout` (with `profile.id`), its key state and a new `profiles` list.
  `selectProfile` counts toward the press rate limit. An unknown id gets `UNKNOWN_PROFILE`, and a
  deck with errors is never offered or switched to.

**Export a deck (Export…).** This writes one file, `<name>.mobideck.json` (PROTOCOL.md "Deck
file"). Every key and Touch-strip picture **file** is embedded as PNG and its path is replaced by
`bundle:<sha256>`, so no local path (which may contain your user name) leaves the computer.
`app:<name>` icons stay as references, and the other computer draws its own. A picture that
can't be loaded is left out, and the window says so. The file is at most 8 MiB and holds at most
200 images. `settings.json` (clipboard history, remote input, the active deck) is **never**
included. The file **does** contain your actions, including shell commands, so share it only with
people you trust.

**Import a deck (Import…).** You pick the file in the system's open dialog; the window can't name
a path itself.

- **Validation:** the file must be at most 8 MiB and a valid profile. Every image's bytes must
  match its hash, and every `bundle:` reference must name an image in the file. If anything is
  wrong, nothing is imported.
- **Nothing runs and nothing is saved during the preview.** The window lists every `shell` and
  `openApp` action, from keys (including hold, double-tap, toggles and multi steps) and from the
  Touch strip. Each one must be confirmed with "I checked these and trust this deck" before
  **Import** is enabled. The main process refuses the save without that confirmation.
- **Saving:** images go to `~/.mobideck/images/<sha256>.png`, and the deck becomes a new,
  inactive deck. Your phones keep the current deck until you press **Use**. The preview token is
  single-use and expires after 10 minutes.

**QR pairing.** The pairing card shows a QR code of
`mobideck://pair?v=1&host=…&port=…&id=<serverId>&name=…&code=<current code>` (PROTOCOL.md "Pairing
link"), with up to four LAN addresses. The code inside is the normal pairing code. It is still
single-use, it rotates after every pairing and after 5 wrong tries, and the QR is redrawn every
time it rotates. The phone never pairs silently: it shows this computer's name and addresses and
pairs only after you tap **Pair**. It also drops the connection, and keeps no token, if the
computer that answers has a different `serverId`. The QR encoder (`src/profiles/qr.ts`) is a small
built-in one (byte mode, error correction M), so there is no new dependency. Its tests decode the
output again and check the Reed–Solomon codes.

## Webcam: the phone as this Mac's camera (v1.5, macOS)

Open **Webcam** mode from the phone's deck rail and pick **MobiDeck Camera** in any video app
(FaceTime, Zoom, Meet, OBS…). The phone streams only while both are true: Webcam mode is open on
the phone **and** a Mac app is using the camera. Everything else is idle — no camera, no traffic.

- **Pieces.** The macOS Camera Extension (`../mac-camera/`, installed with the app) is what Mac apps
  see. The companion relays between it and the phone: it connects to the extension on
  **127.0.0.1:7719** (loopback only; the extension listens, the companion never does) and keeps
  reconnecting in the background (1 s back-off growing to 10 s), so the order in which things start
  doesn't matter. The relay is always on for macOS; the desktop then advertises the `camera` feature.
- **What flows.** The extension tells the companion when an app starts or stops using the camera and
  at what size (`cameraDemand` to phones, default 1280×720 @ 30). The phone answers with
  `cameraStatus` and sends one JPEG per binary WebSocket message; the companion forwards each frame
  to the extension byte-for-byte. Limits: ≤ 1 MiB per frame, ≤ 30 frames/s, must be a JPEG, only
  from the one phone currently streaming (the most recent one to start wins). Frames are dropped,
  never queued, when the extension can't keep up. See `protocol/PROTOCOL.md` § v1.5.
- **Window.** The sidebar's **Webcam** card shows whether the extension is connected, whether a Mac
  app wants the camera (and the size), whether the Webcam window is open, how many stream viewers are
  connected, which phone streams with which camera, and the frame rate. It has the **Webcam window**
  button and the copyable stream URL for OBS.
### Without the camera extension: the OBS route

The Camera Extension needs a paid Apple developer team to sign. Without it, MobiDeck exposes the
phone's video locally and **OBS's built-in Virtual Camera** turns it into a webcam:

1. On the phone, open **Webcam** mode from the deck rail.
2. In OBS, add a **Browser Source** with URL `http://127.0.0.1:7720/webcam`, width **1280**, height
   **720** (the card's **Copy** button copies the URL). *Or* click **Webcam window** in the card and
   add a **Window Capture** of “MobiDeck Webcam”.
3. In OBS, click **Start Virtual Camera**.
4. In Zoom, Meet or FaceTime, pick **OBS Virtual Camera**.

How it works:

- `GET /webcam.mjpg` is `multipart/x-mixed-replace`: each part is one phone JPEG exactly as received
  (never re-encoded). `GET /webcam` is a black page with that stream centred and letterboxed
  (`object-fit: contain`), made for a 1280×720 Browser Source; its CSP only allows images from
  `http://127.0.0.1:<port>`.
- **Loopback only.** The server binds `127.0.0.1` (never `0.0.0.0`) on port **7720**
  (`MOBIDECK_WEBCAM_HTTP_PORT` overrides it) and answers **403** to any request whose `Host` isn't
  `127.0.0.1` / `localhost`, so web pages can't reach it through DNS rebinding. If the port is taken,
  only this route is off (a warning is logged).
- **Demand.** The phone streams while anything watches: the extension, the open Webcam window, or at
  least one stream viewer. Local consumers ask for 1280×720 @ 30; when the extension asks, its format
  wins. Closing OBS (or the window) turns the phone's camera off again.
- At most **4** viewers at once (**503** beyond). A viewer that can't keep up loses frames; nothing is
  queued for it. While there is no video (no phone streaming, or no frame for over 1.5 s) viewers get
  a calm placeholder asking you to open Webcam mode on the phone (`assets/webcam-placeholder.jpg`).
- The Webcam window is 1280×720 content, resizable, black, without a title bar on macOS (the window
  buttons appear on hover; drag it anywhere). It just shows the `/webcam` page.

- **Privacy.** Frames go phone → this Mac over your LAN (plaintext `ws://`, like everything in v1)
  and are never stored or logged. Only paired phones can stream.
- **Development.** `MOBIDECK_CAMERA_PORT=<port>` points the relay at another port (e.g. a fake
  extension). Tests use a fake extension on an ephemeral port (`src/testing/fake-camera-extension.ts`)
  and fake "JPEGs"; nothing binds 7719 or 7720 or opens a camera (the stream tests use an ephemeral
  port). Code: `src/camera/` (`relay-framing.ts` the loopback framing, `relay-client.ts` the
  reconnecting client, `service.ts` the demand union and what the server and window use,
  `mjpeg-server.ts` the loopback stream for OBS), `app/webcam-model.ts` + `app/renderer/webcam.ts`
  (the card).

## Platform notes

### macOS — Accessibility permission

`hotkey` and `text` send keystrokes through System Events, which macOS only allows for apps you
have approved — and it attributes them to the **app that launched the companion**: *MobiDeck*
for the desktop app (see above), or your terminal / IDE for `npm start` (e.g. *Terminal*,
*iTerm*, *Android Studio*). Open **System Settings → Privacy & Security → Accessibility**, enable
that app, then **quit and reopen that app** (macOS only reads the grant when it starts).

The companion works out which app that is at startup (by walking up the parent processes to the
first `.app` bundle) and names it in the error the phone shows, e.g. *"macOS blocked the
keystroke. Allow "Android Studio" in System Settings > Privacy & Security > Accessibility, then
quit and reopen Android Studio."*

Media play/pause/next/previous may also trigger a one-time **Automation** prompt
("… wants to control Music"); allow it.

### Windows — firewall

On first run Windows Defender Firewall asks whether Node.js may accept connections. Tick
**Private networks** (your home Wi-Fi) and allow it; otherwise the phone cannot connect. If you
dismissed the prompt, allow `node.exe` under *Windows Security → Firewall → Allow an app*.
Make sure your Wi-Fi is set to a *Private* network profile.

### Other platforms

The server runs (useful for development), but every key press answers "Unsupported platform".

## Security model

- **The desktop owns every action.** The phone can only say "key X was pressed"; there is no
  message that runs a command, opens a URL or edits config. Actions live only in your profile file.
- **Pairing** proves the person can see this computer's screen. Each phone gets its own token,
  stored here only as a SHA-256 hash; revoke any phone with `revoke <deviceId>`.
- **No string interpolation of values into scripts.** Text, app names and URLs travel to
  `osascript`/PowerShell as environment variables or as separate argv entries, never inside the
  script source; hotkeys are built only from a fixed whitelist. Processes are started with
  `execFile` (no shell). The only shell is the explicit `shell` action, whose command comes from
  your own profile file.
- **Files**: `~/.mobideck` is `0700`, files inside are `0600`.
- **Images**: the phone only ever receives image *hashes* and PNG bytes — never your file paths.
  Only images of the current profile are served, only after pairing, at most 64 requests per
  second. Paths and app names reach `sips`/`osascript`/PowerShell as argv entries or environment
  variables (constant scripts), in a private temp directory that is deleted afterwards.
- **Desktop app window**: sandboxed renderer, context isolation, no Node integration, a strict
  Content-Security-Policy, no remote content; navigation and new windows are blocked, and the
  main process only accepts IPC from its own page.
- **Limits**: 64 KiB per message, 20 presses and 30 slider moves per second per connection, 10 s to authenticate.
- **Touch strip**: like keys, every strip button is defined here; a phone can only press or slide ids of the strip it was last sent. The frontmost-app name and icon are sent to paired phones only while one is connected.
- **v1 traffic is plaintext `ws://` on your LAN.** Someone on the same Wi-Fi could sniff and replay
  a token. Don't run it on untrusted networks; TLS with certificate pinning is planned for v2.

## Troubleshooting

- **The phone doesn't find the computer.** mDNS is often blocked on corporate/guest Wi-Fi and
  some routers. Enter one of the printed `IP:port` addresses on the phone instead. Phone and
  computer must be on the same network. On macOS 15+, MobiDeck also needs **System Settings >
  Privacy & Security > Local Network** switched on; until then macOS refuses every mDNS packet
  and the log says *macOS is blocking MobiDeck from the local network* right at start-up.
  Only Wi-Fi / Ethernet addresses are advertised (WSL, Hyper-V, VirtualBox, VMware, Docker and VPN
  adapters are skipped). Replies leave through the OS's default multicast interface, so a computer
  whose primary network is not the phone's Wi-Fi may still not show; use the printed address then.
- **"Port 7710 is already in use"** — another companion is running (the desktop app *and*
  `npm start` both use 7710); quit one of them, or use `--port` / `MOBIDECK_PORT`.
- **A key shows its glyph instead of the app icon** — the log says why (e.g. *Application not
  found*). Check the app name, or set `"image"` explicitly.
- **Keystrokes don't happen on macOS** — see Accessibility above.
- **"Not available on this computer"** — the key only has a variant for the other OS, or the
  hotkey uses a key this OS can't send.
- **Phone says it must pair again** — the device was revoked, re-paired elsewhere, or
  `~/.mobideck/devices.json` was deleted. Pair again with the current code.
- **My edit didn't apply** — check the terminal; invalid profiles are reported with the exact
  path of the problem (e.g. `pages[0].keys[3].slot`) and the previous profile stays active.

## Development

```sh
npm test          # node --test; no OS actions are executed (one test really extracts an icon on macOS)
npm run typecheck # tsc for src/ (no emit) and for the desktop app
```

Source layout (`src/`): `protocol.ts` (wire types + message validation), `config.ts` (profile
validation, wire profile, hot reload), `pairing.ts` + `device-store.ts`, `actions/` (key
whitelist, action validation, pure `buildCommands`, process executor), `images/` (image source
rules, pure conversion commands, resolver + cache, layout publisher), `icons.ts` (v1.3 icon names
and the automatic icon of an action), `strip/` (v1.2 Touch strip: `config.ts` validation,
`app-defaults.ts` the per-app table, `compose.ts` the pure strip builder, `frontmost.ts` and
`levels.ts` the OS watchers and slider backends, `sliders.ts` coalescing, `service.ts` what the
server talks to), `server.ts` (WebSocket wiring), `discovery.ts` (mDNS), `responsible-app.ts` (who gets the Accessibility grant),
`companion.ts` (`startCompanion()`, the reusable start-up), `main.ts` (CLI).

Desktop app (`app/`): `main.ts` (Electron main process, ESM: tray, window, IPC), `preload.cts`
(sandboxed preload, CommonJS), `model.ts` (pure view state, unit-tested), `renderer/` (the
window: HTML, CSS, TS; `icons.ts` is the window's line-icon set for the v1.3 names). `tsconfig.app.json` compiles `app/` and `src/` to `dist/` with
`rewriteRelativeImportExtensions`, so `src/` stays runnable by plain Node with `.ts` imports.
For development, `MOBIDECK_ELECTRON_USER_DATA` redirects Electron's own profile directory and
`MOBIDECK_DEV_SCREENSHOT=<file.png>` saves a capture of the window after start-up.
