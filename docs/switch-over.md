# Switch-over: Electron companion → Compose companion (macOS)

Runbook for plan item 5 of phase 6 (see [desktop-compose-plan.md](desktop-compose-plan.md)). Three
stages: the **beta side by side** with the shipping Electron app, the **stable switch** (the Compose
app takes the Electron app's name, bundle ID and port), and **Electron removed from the release
channel** (its code stays until phase 7, Windows, is done).

Nothing in this runbook is run by agents. Every step that installs, signs, notarizes, registers a
login item or touches `/Applications` and `~/.mobideck` is the user's, on their Mac.

## What the two apps share and what they don't

| | Electron app | Compose beta | Compose stable |
|---|---|---|---|
| Name / bundle | `MobiDeck.app` | `MobiDeck Beta.app` | `MobiDeck.app` |
| Bundle ID | `dev.youdroid.mobideck.companion` | `dev.youdroid.mobideck.companion.beta` | `dev.youdroid.mobideck.companion` |
| Port | 7710 | 7711 | 7710 |
| Data folder | `~/.mobideck` | `~/.mobideck` | `~/.mobideck` |
| Start at login | Electron login item (tray menu) | `SMAppService.agent` `dev.youdroid.mobideck.companion.beta.login`, fallback LaunchAgent `~/Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.plist` | same with `dev.youdroid.mobideck.companion.login` |
| Accessibility grant | its own | its own (other bundle ID) | the Electron app's entry, but a new code signature: expect to grant it again |

- **One data folder.** `server.json` (this computer's ID and name), `devices.json` (paired phones,
  token hashes only), `settings.json`, `profile.json` and `profiles/` are read and written by both
  builds; each rewrite keeps keys the other build doesn't know. Decks edited in one app show in the
  other; a phone paired in one works in the other.
- **Same computer ID.** Both apps advertise the same `serverId` over mDNS (the beta on 7711, the
  Electron app on 7710; the second advertisement may get a "(2)" name). Phones may list the computer
  twice while both run. That is expected during the beta only.
- **The Compose app's own file**: `~/.mobideck/desktop-app.json` (first run, migration note seen).
  The Electron app never reads it.
- **Build-time channel.** `-Pmobideck.channel=beta|stable` picks name, bundle ID and default port
  (`ReleaseChannel`, `BuildInfo`); a packaged beta can't be turned into the stable app by the
  environment. `MOBIDECK_PORT` still overrides the port of either.

## Stage 1: beta side by side

Build (agents may do this, ad hoc signed, never installed by them):

```sh
scripts/package-mac.sh            # PACKAGING: createDistributable → embed-login-helper → embed-camera-extension → sign-app → DMG
```

On the user's Mac:

1. Install `MobiDeck Beta.app` from the DMG into `/Applications` next to `MobiDeck.app`. Keep the
   Electron app running.
2. Open the beta. The **first-run note** appears at the top of the window ("MobiDeck Beta uses the
   same data folder as MobiDeck (~/.mobideck): N paired phones and M decks carried over…").
   "Got it" hides it for good. No note means the data folder was empty on the beta's first run.
3. Grant Accessibility to "MobiDeck Beta" (Settings › This computer).
4. Phones: add the computer on port 7711 (or let discovery find the beta); no new pairing is needed.
5. Settings › Start at login: switch on. With a Developer ID build on macOS 13+ it registers through
   `SMAppService.agent`; macOS may ask for approval — the row then says "Allow in the background"
   with **Allow in System Settings**. An ad-hoc build is usually refused by ServiceManagement and
   falls back to the per-user LaunchAgent (the toggle still turns on).
6. Log out and in: the beta starts in the menu bar only (`--at-login`, no window). If it was
   already running (e.g. the job was loaded at registration), the second copy quits at once.
7. Run the beta checks in [final-test-plan.md](final-test-plan.md) (every "Needs the user's Mac
   permissions" section, phases 3–6).

Rollback: quit the beta, switch its Start at login off first (or delete
`~/Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.plist`), drag it to the Trash.
The Electron app and the data folder are unaffected.

## Stage 2: the stable switch

Preconditions: stage 1 checks passed; the user's Developer ID identity is set up for
`scripts/mac/sign-app.sh` (`CSC_NAME`) and notarization (`scripts/notarize-mac.sh`).

1. Build the stable app — only now, only on the user's Mac, never by agents:
   ```sh
   ./gradlew :desktopApp:createDistributable -Pmobideck.channel=stable -Pmobideck.version=<x.y.z> -Pmobideck.jdk=<JDK with jpackage>
   ```
   via `scripts/package-mac.sh` with the same properties, then sign, notarize and staple. Check:
   `CFBundleIdentifier` = `dev.youdroid.mobideck.companion`, `CFBundleName` = `MobiDeck`, the
   login helper and `Contents/Library/LaunchAgents/dev.youdroid.mobideck.companion.login.plist`
   are inside, and `--headless start --dry-run` prints port 7710 (with a temp `MOBIDECK_HOME`,
   while the Electron app is **not** running).
2. In the Electron app: tray menu › **Start at login: off**. Its login item points at
   `/Applications/MobiDeck.app`; left on, it would open the new app at login with its window (no
   `--at-login`).
3. Quit the Electron app (it holds port 7710) and the beta (switch the beta's Start at login off
   first, then remove `MobiDeck Beta.app`).
4. Replace `/Applications/MobiDeck.app` with the stable build.
5. Open it. Users who never ran the beta get the stable note ("This MobiDeck replaces the previous
   version and kept your setup…"); beta users already dismissed it (shared `desktop-app.json`).
6. Grant Accessibility again if macOS lists MobiDeck but keys don't press (new signature).
7. Settings › Start at login: on (approve in System Settings if asked).
8. Phones keep working on 7710 without pairing again; phones that were moved to 7711 for the beta
   go back to the discovered entry.

Rollback: quit the stable app, put the last Electron DMG's `MobiDeck.app` back into
`/Applications`, switch its Start at login on again. The data folder works for both.

## Stage 3: Electron removed from the release channel

- Stop publishing `desktop-companion` DMGs (`npm run dist:mac` / `dist:win`); the stable Compose DMG
  is the macOS download. Windows keeps the Electron build until phase 7.
- `desktop-companion/` stays in the repository, with `npm test` green, as the behavioural reference
  until phase 7 is done; then it is deleted (plan: "Remaining to retire Electron").
- `desktop-companion/release` and `dist` are not touched by this switch.
- Release notes: the switch is in place (same data, same port, same name); Accessibility and Start
  at login may need to be switched on once more.

## Engineering notes

- Login item: `macLoginItem(userHome, channel)` (`S/settings/SmAppServiceLoginItem.kt`) picks
  `SmAppServiceLoginItem` (macOS 13+, helper and agent plist in the bundle) with the LaunchAgent as
  fallback, else the LaunchAgent alone; a development run gets `UnavailableLoginItem`. Enabling with
  SMAppService removes a fallback LaunchAgent left from before; disabling always removes it.
- Why `SMAppService.agent` and not `.mainApp`: `.mainApp` launches the app without arguments, and
  the login launch must be tray only. The bundled plist runs `Contents/MacOS/<executable> --at-login`.
- The helper (`desktopApp/packaging/macos/helpers/LoginItemHelper/main.swift`) lives in
  `Contents/MacOS/` so `Bundle.main` is the app; `scripts/mac/embed-login-helper.sh` builds and
  embeds it and the agent plist (packaging pipeline step 2). It must be signed with the app
  (inside-out, `scripts/mac/sign-app.sh`).
- One copy: `FileInstanceLock` (`$TMPDIR/<bundle ID>.lock`); a login launch that finds it held quits.
- Unit-level stable checks: `ReleaseChannelSwitchTest` (the Gradle channel table for both channels,
  7710 and the Electron bundle ID for stable), `BuildInfoTest` (the generated file for the channel built).
