# KMP migration — fix backlog

All known follow-ups from the Compose Multiplatform migration (branch `feat/mobideck-kmp`),
collected in one place so they can be fixed together. Sources: the migration agents' open issues,
the two independent reviews, and the manual end-to-end test on 2026-12-02 (Android emulator +
iOS simulator, both paired with the desktop companion; keys confirmed working on the Mac).

Status legend: `[ ]` open · `[~]` in progress · `[x]` done

## P0 — blocks TestFlight

- [ ] **F1. First deep link dropped behind the system prompt (iOS).** `simctl openurl` →
  "Open in “MobiDeck”?" → Open: the pairing screen never appeared. A second link sent while the
  app was in the foreground worked. Check the SwiftUI `onOpenURL` → `handleDeepLink` path when the
  link arrives while the app is inactive/becoming active (link may be emitted before the Compose
  collector subscribes). Add a buffered/replayed pending-link holder + test.
  Files: `iosApp/iosApp/*.swift`, `shared/app/src/iosMain/.../MainViewController.kt`, `PendingDeepLinkEffect`.
- [ ] **F2. Full-screen deck on iOS.** `IosDisplayControl.ImmersiveMode` is a no-op; the SwiftUI
  host must drive `prefersStatusBarHidden` / `prefersHomeIndicatorAutoHidden`
  (+ `setNeedsUpdateOfHomeIndicatorAutoHidden`). Parity with Android immersive mode.
- [ ] **F3. Refused Local Network permission (iOS).** Today the user only sees a Settings hint
  under "Couldn't reach". Detect the denied state (NWBrowser/NSNetServiceBrowser error
  `-65555 NoAuth` / `kDNSServiceErr_PolicyDenied`) and show the same dedicated explainer Android
  shows, with an "Open Settings" action. Needs a real iPhone to confirm the reported error.
- [ ] **F4. Real-device pass on iPhone.** Not testable on the simulator: Local Network prompt,
  Bonjour browse, Keychain persistence across launches, QR scan via AVFoundation (incl. landscape
  rotation + the dropped-scan fix), haptics, iOS back swipe.

## P1 — should fix before wider release

- [ ] **F5. "Nearby computers" stays empty on both platforms.** `dns-sd -B _mobideck._tcp` on the
  Mac found nothing while the desktop app was running, so the desktop isn't advertising. Likely a
  desktop-companion issue (check `MOBIDECK_NO_MDNS`, `src/discovery.ts`, firewall), not the
  migration — but verify Android NSD and iOS Bonjour once it advertises.
- [ ] **F6. Bonjour on iOS uses deprecated `NSNetServiceBrowser`, IPv4 only.** Move to
  `NWBrowser` + `NWConnection` resolution; keep IPv4 preference.
- [ ] **F7. Keychain edits are not atomic.** `KeychainKeyValueStore` applies an edit key by key; a
  crash mid-`saveToken` can leave token saved but computers list stale (self-heals on next save).
  Consider one Keychain item holding the serialized pairing blob.
- [ ] **F8. Webcam mode on iOS** — tracked as release step 4 (see `release-plan.md`).
- [ ] **F9. Clipboard / file relay on iOS** — tracked as release step 4.

## P2 — cleanup

- [ ] **F10. Compose Multiplatform pinned to 1.12.2.** 1.13.x needs compileSdk 37.1; install the
  37.1 platform, bump `compileSdk` in every module, bump CMP.
- [ ] **F11. Ktor ships in the Android APK.** R8 strips almost all of it in release, but cleaner:
  a `ktorMain` source set shared only by iOS + desktop.
- [ ] **F12. Stale docs.** `.claude/skills/*` (clean-architecture, deck-design-system, …) and
  agent definitions still reference the old `:app` module path.
- [ ] **F13. Xcode linker warning.** Compose's ICU is built for iOS sim 18.5; app deploys to 17.0.
  Either raise the deployment target to 18 or accept the warning.
- [ ] **F14. Simulator name collision.** Three simulators are named "iPhone 17e"; scripts should
  target by UDID (`28A22BF7-…`).
- [ ] **F15. `JvmSynchronized` is a no-op on Kotlin/Native.** Fine while webcam is off on iOS;
  `CameraFramePacer` / `FrameRateMeter` need a real lock (atomicfu / `SynchronizedObject`) once
  webcam is enabled on iOS (covered by F8).
- [ ] **F16. DeckSymbols formatting.** Replacing `String.format` may differ by 0.01 in rare
  rounding cases from the old Java output — add a snapshot test if icon geometry matters.

## Dev environment notes

- iOS UI automation uses Meta's `idb` (Homebrew `idb-companion` + `~/.idb-venv/bin/idb`), because
  this Xcode install has no Simulator.app window.
- Emulator reaches the Mac's companion at `10.0.2.2:7710`; the iOS simulator at `127.0.0.1:7710`.
