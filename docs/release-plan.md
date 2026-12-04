# MobiDeck multiplatform — release plan

Branch: `feat/mobideck-kmp` → PR into `feat/mobideck`. Fix backlog: [`kmp-fixes.md`](kmp-fixes.md).
Architecture: [`kmp-architecture.md`](kmp-architecture.md).

**Everything left that needs you** (Apple account, real phones, this Mac's permissions, a Windows
PC, the switch-over and retiring Electron) is one ordered checklist:
[`final-test-plan.md`](final-test-plan.md). It includes F4, F17, F18 and steps 3, 5 and 6 below.
Open items and their status are on the [MobiDeck Roadmap](https://github.com/users/a-najar/projects/2) board.

## Where we are (2026-12-02)

| | Build | Tests | Launch | Pair | Live data | Keys |
|---|---|---|---|---|---|---|
| Android (Pixel 10 Pro emulator) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ confirmed on Mac |
| iOS (iPhone 17e simulator) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ confirmed on Mac |
| Desktop companion (Electron) | ✅ (source; installed app is the old build) | 830/830 | ✅ | — | — | — |

After the step-2 fix batch and its review (2026-12-02): Gradle gate, `xcodebuild` and
`npm test` pass. iOS simulator: a deep link from a terminated or backgrounded app opens the
pairing screen (F1); Nearby computers lists a companion running the fixed discovery code (F5/F6,
after fixing TLS on the resolve connection). Android emulator not re-run for this batch (F31).

## Steps

### 1. Land the migration — done when PR is merged
- Commit + PR `feat/mobideck-kmp` → `feat/mobideck`. Team review.

### 2. iOS fixes — done in code 2026-12-02 (device checks in F4)
- P0 items F1–F3 from `kmp-fixes.md`; F5 investigation on the desktop side.
- Done: F1, F2, F3, F5, F6, F7, F11, F12, F14, F16, F22, plus the review follow-ups (first-run
  Local Network alert not shown as a refusal, stale explainer, corrupt Keychain item, mDNS address
  filtering + start-up warning, Android subnet preference, readable strip-key names, iOS resolve
  without TLS, one entry per computer).
- Open: F4 (real iPhone: Local Network alert order, error codes, immersive mode, VoiceOver),
  F30 (multi-homed mDNS), F31 (Android emulator pass), F32; user: rebuild/reinstall MobiDeck.app
  and allow Local Network.

### 3. Get it on the team's iPhones — a few hours once the account exists
- Needs: Apple Developer account + team ID.
- Signing (automatic, team ID in `iosApp/Configuration`), version/build numbers from Gradle,
  app icon set, `Release` scheme, archive + upload script (`xcodebuild archive` → `-exportArchive`
  → `xcrun altool`/`notarytool`-style upload or Transporter).
- Privacy manifest — done: `iosApp/iosApp/PrivacyInfo.xcprivacy` (picked up by the synchronized
  `iosApp` group, so it is in the bundle) declares the required-reason APIs the app uses
  (UserDefaults CA92.1, system boot time 35F9.1, file timestamps C617.1), no tracking, no collected
  data. App Store Connect checks this on every upload, TestFlight included (ITMS-91053).
- TestFlight internal group for the team; first build review is usually same-day.
- Real-device pass (F4) on the first TestFlight build.

### 4. iOS feature parity — ~1–2 days (code done 2026-12-02; real-device check pending)
- **Webcam mode on iOS — done in code:** `IosWebcamCamera` (AVCaptureSession →
  `AVCaptureVideoDataOutput` → JPEG q70) behind the existing `WebcamCamera` port and the common
  pacer/gate; atomicfu locks verified on Kotlin/Native by `WebcamConcurrencyTest` (F15);
  existing camera permission flow; `camera` announced. Ktor's outgoing channels are rendezvous,
  so at most two frames are out of `queueSize()` on iOS and webcam frame dropping sees a slow
  socket (F23). Frames are encoded with Core Video / VideoToolbox / ImageIO objects released per
  frame (F25, verified on synthetic buffers in the simulator); interruptions surface as "camera
  failed" (F27). Simulator: Webcam screen opens, no crash; it has no camera, so streaming is
  unverified until the real-iPhone pass (F17).
- **Clipboard / file relay on iOS — done in code:** routing between two computers via the
  existing `RelayHub`/`RelayRouter`/`RelayWire`; while the app is open, plus a UIKit background
  task (`RelayBackgroundKeeper`) that lets an in-flight transfer finish, and cancels it about 10 s
  before the background time runs out, keeping the task until the cancels have left the phone
  (F24); `relay` announced. Share sheet / Files picker dropped: protocol v1.6 makes the phone a
  router only (Android has no such feature either) — a phone-as-peer feature would be a v1.7
  protocol change (F19). Not yet exercised end to end with two computers (F18).

### 5. Android release
- Android is functionally unchanged; ship from the same branch after the PR lands
  (`:androidApp:bundleRelease`, existing signing). Smoke-test on a real phone: pairing, webcam,
  relay, deep link, NSD.

### 6. App Store (iOS) — after TestFlight feedback
- App Privacy answers (local network, camera; no tracking; the privacy manifest is done in step 3), screenshots, review notes explaining the desktop companion requirement
  (reviewers need a demo path — consider a demo mode).
- Apple review: typically 1–3 days.

### 7. Desktop companion → Compose Desktop — multi-day, phased
- Per "Next: Compose Desktop companion" in `kmp-architecture.md`; reuse `:shared:core` and
  `:shared:designsystem` via the `jvm("desktop")` target. Electron stays shipping until parity.
  Plan and status: [`desktop-compose-plan.md`](desktop-compose-plan.md).
- **Phase 1 done (2026-12-02)** on `feat/mobideck-desktop-compose` (PR into `feat/mobideck`):
  `:shared:protocol` with golden fixtures, the Kotlin server (sessions, pairing, stores, mDNS, key
  actions, remote input) and the tray app running it in-process on 7711. Android and iOS pair and run
  keys against it; review fixes applied (pairing race, input backlog, URL/settings parity, UI notices).
- **Phase 2 done (2026-12-03)** on `feat/mobideck-desktop-app`: the window split into Status,
  Phones, Deck and Settings; the deck editor (pages, keys, folders, drag-and-drop, icons, action
  picker over the full catalogue, multi-step and hold / double-tap editors, installed apps), key
  images and app icons served to phones, decks (switch, create, rename, bundle import / export),
  the pairing QR and Settings (remote input, pointer speed, Accessibility, start at login). Two
  reviews' fixes applied (stale edits after a deck switch, editor following outside changes,
  settings.json writers, lost label drafts, layout at the default window size). Android checked end
  to end against 7711; gates: server 459, app 168, `npm test` 872, phone suites green.
- **Phase 3 done (2026-12-03)** on `feat/mobideck-desktop-p3`: key state and toggles, live keys
  (clock, CPU, memory, battery, now playing, mail, meetings), the touch strip with volume /
  brightness sliders, follow the frontmost app, remote input on / off with the Accessibility
  re-check, and the security follow-ups in both companions (pairing pause against brute force,
  browser `Origin` refused, WebSocket ping, one lock per deck file, "Open profile.json"). Two
  reviews' fixes applied (failed-start cleanup, shared toggle reads, input-off race, message order
  before `welcome`, pause banner + "New code" lifts it, Follow panel touch targets). Checked on the
  Android 17 emulator against a dry-run harness on 7712; gates: server 665, app 201, `npm test` 885,
  phone suites green.
- **Phase 4 done (2026-12-03)** on `feat/mobideck-desktop-p4`: clipboard history (native JXA /
  PowerShell reader that skips password-manager items, in memory only, the Clipboard page and
  `pasteClip`), snippet editing in the window, and the v1.6 relay in the Kotlin companion (clipboard
  and files between computers through a phone, MDX1 framing in `:shared:protocol`, resume, cancel,
  never-overwrite) with the Clipboard and Transfers screens. Two reviews' fixes applied (pruned
  receivers disposed, cancel while an offer is checked, atomic file and folder names, a re-offer
  during preparation, the clipboard helper's timeout, text before pictures, no history polling
  without a native reader, keyboard use of the snippet dialog). Checked with two dry-run harnesses
  and the Android emulator (clipboard, a 2 MB file, cancel, history) and the iOS simulator
  (clipboard); gates: server 826, app 235, `npm test` 915, phone suites green.
  Checks that need macOS permissions: `docs/final-test-plan.md`.
- **Phase 5 done (2026-12-03)** on `feat/mobideck-desktop-p5`: v1.5 webcam in the Kotlin companion
  (the `camera` feature, `cameraStatus` / `cameraDemand` and JPEG frames next to the relay's MDX1
  frames, the camera service with demand as the union of the extension, the window and stream
  viewers, the loopback link to the Camera Extension on 7719 with golden framing vectors shared with
  Node, the MJPEG server for OBS on 7720 with the placeholder, the Webcam card on Status and the
  "MobiDeck Webcam" window). Two reviews' fixes applied (MJPEG head deadline, connection cap and own
  thread pool, close racing an accept, cross-site stream requests refused, streamer / service
  ordering, failed-start cleanup, reused native bitmaps in the window, a stalled phone no longer
  freezes the window, clear vs. decode race, disclosure semantics). Checked with the harness (fake
  extension + MJPEG on dev ports) and the Android emulator's camera, the iOS simulator up to Webcam
  mode; gates: `:desktop:server:test` 910, `:desktopApp:test` 284, shared and phone suites green, `npm test` 933. Checks that need the user's Mac: `docs/final-test-plan.md` (D29).
- **Phase 6 done, agent side (2026-12-04)** on `feat/mobideck-desktop-p6`: macOS packaging of the
  Compose companion — `scripts/package-mac.sh` (jpackage + jlinked runtime, AppCDS archive built after
  the jars are signed, Info.plist usage strings, ULMO DMG of 71 MB), `sign-app.sh` (inside-out,
  hardened runtime, entitlements), `notarize-mac.sh` (keychain profile or API key, no secret on argv),
  the Camera Extension and its activator embedded with a Webcam-card status row, start at login
  through `SMAppService.agent` (the job is a small helper that opens the app, so switching it off
  never quits the app; LaunchAgent fallback; the stable build adopts the Electron app's login item),
  tray-only login start, one copy, the migration note and the stable channel (Electron's name, bundle
  ID and 7710) with the `switch-over.md` runbook. Two reviews' fixes applied (login job, Electron
  login item, fallback label, the extension's team-prefixed Mach service name, bundle checks,
  notarization credentials, runbook rollbacks). Checked ad hoc end to end: DMG mounted read-only,
  packaged launcher `--headless --no-os` paired with the Android emulator by deep link; gates:
  `:desktop:server:test` 962, `:desktopApp:test` 358, shared and phone suites green, `npm test` 933.
  **Needs the user** (`docs/final-test-plan.md`, D34–D37): Developer ID signing and notarization,
  the real Camera Extension activation, SMAppService approval and the login checks, then the stable
  switch.
- **Phase 7 done, agent side (2026-12-04)** on `feat/mobideck-desktop-p7`: Windows edges on
  PowerShell `-EncodedCommand` (scripts as resources, synced with the TS constants), the MSI
  (per-user, Start menu + desktop shortcut, Authenticode through `package-windows.ps1` /
  `sign-windows.ps1`), the Windows Defender Firewall prompt (one elevated netsh rule for the
  launcher, private + domain), start at login through `HKCU\…\Run`, mDNS without virtual / VPN
  adapters, one copy with hand-over, and the CI workflow (`.github/workflows/mobideck-desktop.yml`:
  macOS + Windows tests, DMG / MSI, packaged smoke test, Node job). Gates: `:desktop:server:test`
  1028, `:desktopApp:test` 390, shared and phone suites green, `npm test` 943. Not run on Windows
  (no PC here): the first CI run on a pull request is the first Windows run.
  Two reviews' fixes applied (2026-12-04): the firewall's "Allow" never opens Public networks and
  ignores a Public block rule on a Private network; UAC "No" detected in any language; "Remove…"
  takes the firewall rule back (an MSI uninstall cannot); PowerShell 5.1's CLIXML errors decoded for
  the phone and Settings; the Java Access Bridge for Windows screen readers; the one-copy files out
  of the stable install folder; `.gitattributes` keeps the scripts LF; CI writes the Gradle cache,
  keeps signing secrets to their steps, smoke-tests the launcher extracted from the MSI with
  pairing required and watches PowerShell children throughout; the test plan's Windows items
  corrected and A4 / B0 / x86_64 DMG added. Gates: `:desktop:server:test` 1035,
  `:desktopApp:test` 396, shared and phone suites green, `npm test` 943. Still unchecked on Windows:
  D38 (PowerShell behaviour fixed by reading), D39 (NVDA).
- **Next: the user's checklist** [`final-test-plan.md`](final-test-plan.md) A → E, then delete
  `desktop-companion/` (item E8). Open follow-ups in the plan; D16, D17, D19, D22, D27, D29, D32,
  D34, D35, D36, D38, D39 block the switch.

## Risks
- Apple review of a local-network remote-control app: be explicit about the companion and LAN use.
- Local Network permission UX on iOS (F3) is the most likely first-run failure in the field.
- CMP pinned to 1.12.2 (F10) — upgrade before the next large UI change, not during release.
