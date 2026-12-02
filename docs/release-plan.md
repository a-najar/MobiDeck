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
- TestFlight internal group for the team; first build review is usually same-day.
- Real-device pass (F4) on the first TestFlight build.

### 4. iOS feature parity — ~1–2 days (in progress)
- **Webcam mode on iOS:** AVCaptureSession → JPEG frames → existing camera wire protocol;
  real locks for the frame pacer (F15); camera permission flow; advertise `camera` only when on.
- **Clipboard / file relay on iOS:** relay send/receive via existing `RelayHub`/`RelayRouter`;
  iOS has no foreground service, so transfers run while the app is foregrounded, with
  `beginBackgroundTask` to finish an in-flight transfer; files via share sheet / Files picker;
  advertise `relay` only when on.

### 5. Android release
- Android is functionally unchanged; ship from the same branch after the PR lands
  (`:androidApp:bundleRelease`, existing signing). Smoke-test on a real phone: pairing, webcam,
  relay, deep link, NSD.

### 6. App Store (iOS) — after TestFlight feedback
- Privacy manifest (`PrivacyInfo.xcprivacy`), App Privacy answers (local network, camera; no
  tracking), screenshots, review notes explaining the desktop companion requirement
  (reviewers need a demo path — consider a demo mode).
- Apple review: typically 1–3 days.

### 7. Desktop companion → Compose Desktop — multi-day, phased
- Per "Next: Compose Desktop companion" in `kmp-architecture.md`; reuse `:shared:core` and
  `:shared:designsystem` via the `jvm("desktop")` target. Electron stays shipping until parity.

## Risks
- Apple review of a local-network remote-control app: be explicit about the companion and LAN use.
- Local Network permission UX on iOS (F3) is the most likely first-run failure in the field.
- CMP pinned to 1.12.2 (F10) — upgrade before the next large UI change, not during release.
