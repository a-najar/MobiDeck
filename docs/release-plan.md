# MobiDeck multiplatform — release plan

Branch: `feat/mobideck-kmp` → PR into `feat/mobideck`. Fix backlog: [`kmp-fixes.md`](kmp-fixes.md).
Architecture: [`kmp-architecture.md`](kmp-architecture.md).

## Where we are (2026-12-02)

| | Build | Tests | Launch | Pair | Live data | Keys |
|---|---|---|---|---|---|---|
| Android (Pixel 10 Pro emulator) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ confirmed on Mac |
| iOS (iPhone 17e simulator) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ confirmed on Mac |
| Desktop companion (Electron) | unchanged | 815/815 | ✅ | — | — | — |

## Steps

### 1. Land the migration — done when PR is merged
- Commit + PR `feat/mobideck-kmp` → `feat/mobideck`. Team review.

### 2. iOS fixes — ~½ day
- P0 items F1–F3 from `kmp-fixes.md`; F5 investigation on the desktop side.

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

## Risks
- Apple review of a local-network remote-control app: be explicit about the companion and LAN use.
- Local Network permission UX on iOS (F3) is the most likely first-run failure in the field.
- CMP pinned to 1.12.2 (F10) — upgrade before the next large UI change, not during release.
