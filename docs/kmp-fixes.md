# KMP migration — fix backlog

All known follow-ups from the Compose Multiplatform migration (branch `feat/mobideck-kmp`),
collected in one place so they can be fixed together. Sources: the migration agents' open issues,
the two independent reviews, and the manual end-to-end test on 2026-12-02 (Android emulator +
iOS simulator, both paired with the desktop companion; keys confirmed working on the Mac).

Status legend: `[ ]` open · `[~]` in progress · `[x]` done

## P0 — blocks TestFlight

- [x] **F1. First deep link dropped behind the system prompt (iOS).** `simctl openurl` →
  "Open in “MobiDeck”?" → Open: the pairing screen never appeared. A second link sent while the
  app was in the foreground worked. Check the SwiftUI `onOpenURL` → `handleDeepLink` path when the
  link arrives while the app is inactive/becoming active (link may be emitted before the Compose
  collector subscribes). Add a buffered/replayed pending-link holder + test.
  Files: `iosApp/iosApp/*.swift`, `shared/app/src/iosMain/.../MainViewController.kt`, `PendingDeepLinkEffect`.
  Fixed: `DeepLinkInbox` keeps each delivery (with an id, so the same URL twice is two deliveries)
  until an atomic `take()`; `receiveEach` replays the waiting link to the first receiver and
  `PendingDeepLinkEffect` collects it directly in a `LaunchedEffect` instead of via
  `collectAsState` + recomposition (no frames while iOS is inactive). `DeepLinkInboxTest` covers
  cold launch, warm, restart, two receivers, repeated link. Simulator check (2026-12-02, after the
  review fixes): `simctl openurl` with the app terminated and with Settings in front both open the
  "Pair with this computer?" screen (`build/ios-f1-deeplink.png`). The simulator didn't show the
  "Open in “MobiDeck”?" prompt this time, so the link-behind-the-prompt case is part of F4.
- [x] **F2. Full-screen deck on iOS.** `IosDisplayControl.ImmersiveMode` is a no-op; the SwiftUI
  host must drive `prefersStatusBarHidden` / `prefersHomeIndicatorAutoHidden`
  (+ `setNeedsUpdateOfHomeIndicatorAutoHidden`). Parity with Android immersive mode.
  Fixed: `ImmersiveMode` opens a request on the common `SystemBarsRequests` (nested, released on
  dispose); ContentView's `SystemBarsModel` observes it via `observeSystemBars` and applies
  `.statusBarHidden` + `.persistentSystemOverlays(.hidden)`, which set the root hosting
  controller's `prefersStatusBarHidden` / `prefersHomeIndicatorAutoHidden` and request the updates
  (the Compose controller is a child, so its own preferences are never read). Tests:
  `SystemBarsRequestsTest`, `SystemBarsTest` (iOS). Visual check still to do: it needs a paired
  deck (pairing code from the Mac), so it moves to F4 / the next manual pass.
- [x] **F3. Refused Local Network permission (iOS)** — `nw_browser` waiting/failed with DNS error
  `-65570 PolicyDenied` / `-65555 NoAuth` → `DiscoveryState.LocalNetworkDenied` on the common
  `DesktopDiscovery` port (pure `browserReaction`, `BonjourBrowserStatesTest`) →
  `RemoteDeckUiState.localNetworkBlocked` → `localNetworkProblem()` shows the same
  `LocalNetworkPermissionScreen` as Android (`BlockedBySystem`: Open settings + Try again; re-browses
  on resume). Reported error codes still to confirm on a real iPhone (F4).
  Review fixes: iOS reports waiting + PolicyDenied while its own "Allow local network?" alert is
  still up, so a refusal from a *waiting* browser is now held by `LocalNetworkDenialGate` until
  1.5 s have passed **and** the app is active (the alert makes it inactive; re-checked on
  `UIApplicationDidBecomeActive`); Allow turns the browser ready and drops it unseen, and a ready
  after a shown refusal publishes results at once (`LocalNetworkDenialGateTest`). The flag is
  cleared when discovery stops, a retry only browses while discovery is wanted, and the explainer
  never covers a deck or a pairing link; it also offers "Enter an address instead" (VPN addresses
  still work). VM tests in `RemoteDeckViewModelTest`.
- [ ] **F4. Real-device pass on iPhone.** Not testable on the simulator: Local Network prompt,
  Bonjour browse, Keychain persistence across launches, QR scan via AVFoundation (incl. landscape
  rotation + the dropped-scan fix), haptics, iOS back swipe. Also: (a) the order of browser states
  around the first Local Network alert and whether the app really goes inactive while it is up
  (`LocalNetworkDenialGate` relies on it); Allow → nearby list, Don't Allow → explainer once the
  alert closes, no flash of the explainer behind the alert; (b) PolicyDenied vs NoAuth codes;
  (c) a deep link that arrives behind the "Open in MobiDeck?" prompt; (d) status bar / home
  indicator hidden on the deck (F2); (e) VoiceOver on the rail and strip (F22).

## P1 — should fix before wider release

- [x] **F5. "Nearby computers" stays empty on both platforms.** Root cause: macOS Local Network
  privacy refused every multicast send of the packaged app (`send EHOSTUNREACH 224.0.0.251:5353`
  in main.log; prompt never answered) — the app now declares `NSLocalNetworkUsageDescription` +
  `NSBonjourServices` and logs one actionable warning; the user must allow MobiDeck under Privacy &
  Security > Local Network. Also fixed: the SRV/A records claimed the Mac's own host name, which
  made macOS rename the computer (`…-N.local`) — now `mobideck-<id>.local`. Phone side (type,
  TXT `id`/`name`, SRV port) already matched; no change.
  Review fixes: only Wi-Fi / Ethernet IPv4 addresses are published (`advertisedIPv4Addresses`
  drops WSL/Hyper-V `vEthernet`, VirtualBox, VMware, Docker, `bridge*`, tunnels, AWDL and
  169.254.x; IPv6 off), because Android connects to the first IPv4 it gets; Android now also
  prefers an address on its own subnet (`preferredHost`, `PreferredHostTest`). A one-off query at
  start-up reports a refused multicast send right away (bonjour-service ignores probe/announce send
  errors), so the "macOS is blocking MobiDeck" line no longer waits for a phone to browse.
  Verified 2026-12-02 with the fixed code in a standalone advertiser: `dns-sd -B/-L/-G` list
  `F5 Check` → `mobideck-f5check0001.local:7799` → `192.168.1.29` only, and the iOS simulator lists
  it under Nearby computers (`build/ios-nearby.png`). The installed MobiDeck.app is still the old
  build (it doesn't advertise); rebuild/reinstall it and allow Local Network (needs the user).
  Not fixed: replies leave through one multicast interface (F30).
- [x] **F6. Bonjour on iOS on Network.framework** — `BonjourDesktopDiscovery` browses with
  `nw_browser` (TXT included) and resolves each service with an IPv4-only `nw_connection`, reading
  the path's remote endpoint (5 s timeout, then cancelled); same `DiscoveredDesktops` endpoints and
  port contract. No deprecated `NSNetService*` left. Real-device check is F4.
  Found in the simulator check: the resolve connection used TLS — Kotlin/Native re-wraps the
  `NW_PARAMETERS_DISABLE_PROTOCOL` sentinel block, so Network.framework configured TLS and sent a
  ClientHello (first byte 22) to the plain WebSocket port; the connection never became ready and
  nothing was ever listed. Now plain `nw_parameters_create()` + `nw_tcp_create_options()` + IPv4;
  the simulator lists the advertiser. Also: one computer seen under two instance names ("Name" and
  a stale "Name (2)" after a kill without goodbyes) is listed once, by TXT `id`
  (`DiscoveredDesktopsTest`).
- [x] **F7. Keychain edits are atomic** — `KeychainKeyValueStore` is now `SingleItemKeyValueStore`
  (commonMain) over the `SecureItems` port (`KeychainItems`): the whole store is one Keychain item
  (`mobideck.snapshot.v1`, JSON of the same logical keys), so an edit is one write. Per-key items of
  older builds migrate on first read (deleted only after the snapshot is written; crash leftovers
  dropped next launch); a locked/unreadable Keychain is never overwritten. Also fixed a crash: NSLog
  with a Kotlin `String` as `%@` segfaulted on any failed Keychain call. `SingleItemKeyValueStoreTest`
  (fake, all targets) + `KeychainKeyValueStoreTest` (iosTest; the test binary has no Keychain, so it
  checks the failure path).
  Review fixes: an item whose bytes aren't UTF-8 is `SecureRead.Corrupt`, not `Failed` ("can't read
  now"): a damaged snapshot reads as empty and the next edit repairs it, like bad JSON, instead of
  dropping every edit forever; a damaged legacy key is skipped during migration. Known limit,
  accepted: after the migration the per-key items are gone, so installing an **older** build on top
  (e.g. an older TestFlight build) starts unpaired with a new device id. Downgrades aren't supported.
- [x] **F8. Webcam mode on iOS** — `IosWebcamCamera` / `WebcamCaptureSession` (AVFoundation) behind
  the common `WebcamCamera` port; `webcam = true`, `camera` announced; `NSCameraUsageDescription`
  covers Webcam mode. Real-device check is F17.
- [x] **F9. Clipboard / file relay on iOS** — routing via the common relay; `RelayBackgroundKeeper`
  + `UIKitBackgroundTime` keep an in-flight transfer alive after backgrounding and cancel it ahead
  of expiry (F24); `relayFileTransfer = true`, `relay` announced; Ktor outgoing channels rendezvous
  (F23) so `RelayRouter`'s queue limit works. No Info.plist keys needed.
  Two-computer end-to-end check is F18.

## P2 — cleanup

- [ ] **F10. Compose Multiplatform pinned to 1.12.2.** 1.13.x needs compileSdk 37.1; install the
  37.1 platform, bump `compileSdk` in every module, bump CMP.
- [x] **F11. Ktor ships in the Android APK** — `:shared:core` has a `ktorMain` / `ktorTest` group
  (iOS + desktop only) holding `KtorDeckSocket` + Ktor deps and `KtorDeckSocketBackpressureTest`;
  Android host tests compile `ktorMain` in so the Ktor MockWebServer suites still run; `io.ktor.**`
  dropped from R8 `packageScope`; release runtime classpath lists no Ktor. `ktorTest` is compiled
  into `androidHostTest` too, so `:shared:core:testAndroidHostTest` alone still runs
  `KtorDeckSocketBackpressureTest`; the commonMain KDoc no longer links the ktorMain-only class.
- [x] **F12. Stale docs** — clean-architecture / clean-code / deck-design-system skills and the three
  agents now name the KMP modules (`:shared:core`, `:shared:designsystem`, `:shared:app`,
  `:androidApp`, `iosApp/`), source sets and current test tasks; rules unchanged.
- [ ] **F13. Xcode linker warning.** Compose's ICU is built for iOS sim 18.5; app deploys to 17.0.
  Either raise the deployment target to 18 or accept the warning.
- [x] **F14. Simulator name collision** — `iosApp/scripts/simulator.sh` (build / install / launch /
  openurl, `DRY_RUN=1`) targets `28A22BF7-2E7F-4FBF-913C-E3CF9F263407` by UDID or `SIMULATOR_UDID`;
  `SIMULATOR_UDID` also pins the Gradle `iosSimulatorArm64Test` device; `kmp-architecture.md` no
  longer uses `name=iPhone 17e` / `booted`.
- [x] **F15. Real locks for the frame pacer on Kotlin/Native.** `CameraFramePacer` /
  `FrameRateMeter` already use atomicfu's lock (real on Native, `synchronized` on the JVM);
  `WebcamConcurrencyTest` (core commonTest, 8 threads) proves it on iOS — it fails with the lock removed.
- [x] **F16. DeckSymbols formatting** — compared with `String.format(Locale.US, "%.2f")` for every
  float in ±64: only `-0.0` differed (`0.00` vs `-0.00`), now fixed. `formatPathNumber` is covered by
  a golden table on every target (`DeckSymbolsFormatTest`) and a JVM parity test against Java
  (`DeckSymbolsFormatJavaParityTest`: every x.xx5 boundary ±1 ulp in ±32 + a ~1M-float sweep).

## Found during release step 4 (2026-12-02)

- [ ] **F17. Webcam on a real iPhone.** The simulator has no camera. Check: frames reach the Mac
  (Webcam window + OBS), upright and unmirrored in all four orientations on both lenses, ~30 fps,
  frame dropping on bad Wi-Fi, camera released on Back / Stop / disconnect, interruptions (another
  app taking the camera, a call, Split View → "camera failed" + Resume, F27; backgrounding →
  resumes by itself), and Instruments (Allocations + dropped-frame reasons) at 30 fps for F25.
- [ ] **F18. Relay end to end on iOS with two computers.** Only one desktop was available, so no
  transfer was routed through the iOS phone (the relay entry correctly stays hidden with one
  computer). Also background the app mid-transfer on a device: the transfer finishes, or ~10 s
  before the background time ends both computers get `xferCancel CANCELLED` (F24) — check the
  receiver gets it on a slow link too.
- [ ] **F19. Product decision: phone as a relay peer.** iOS share sheet / Files picker and the
  phone's own clipboard are not possible under protocol v1.6 (the phone is a router only; Android
  doesn't do it either). Would need protocol v1.7 + desktop changes.
- [ ] **F20. iOS webcam 4:3 above VGA.** (The opposite case — a small 16:9 demand getting the 4:3
  VGA preset and arriving narrower — is fixed: F26.) A 4:3 request larger than 640x480 is captured with a
  16:9 session preset and scaled to fit; Android sends 4:3. Fix by picking `AVCaptureDevice`
  formats directly instead of session presets.
- [ ] **F21. Desktop JVM Ktor OkHttp engine still buffers outgoing frames without limit** inside
  OkHttp (documented in `KtorDeckSocket`). Matters for the Compose Desktop companion (step 7) if it
  ever sends webcam/relay data as a client.
- [x] **F22. Unlabelled rail button (a11y)** — `DeckIconButton` (rail chevrons, power, settings, …)
  now sets its description on the clickable node (icon decorative) instead of relying on merging the
  child image's; same for the strip's expand / collapse / close-slider buttons and strip buttons
  whose face is an icon or image (`StripSurface(contentDescription)`, `iconFaceName`). Audit test
  `DeckAccessibilityLabelsTest` (app iosTest, landscape + portrait deck with strip) fails on any
  clickable node with no own description and no text; `DeckIconButtonSemanticsTest` (designsystem).
  Still to confirm with VoiceOver / `idb ui describe-all` on the simulator (needs a paired deck; not
  reached on 2026-12-02, so F4). Not changed: a deck key with a blank label and only an icon is
  named by its click label only. Review fix: an icon-only strip key with a blank label was named by
  its wire id (could be a token like `k_3f9a`); now label → icon name as words ("Play pause") →
  "Touch Bar key" (`StripFaceNameTest`, audit test extended).

## Fixed after the step-4 review (2026-12-02)

- [x] **F23. Hidden webcam backlog on iOS.** With `DECK_OUTGOING_FRAMES = 2` per Ktor layer about
  six frames sat below `queueSize()` (2 in `DefaultWebSocketSession`, 1 in its processor, 2 in
  `DarwinWebsocketSession`, 1 in flight), so ~7–8 JPEGs could queue against PROTOCOL.md's "about
  two". Now rendezvous (`DECK_OUTGOING_FRAMES = 0`): at most `DECK_HIDDEN_FRAMES = 2` hidden.
  `KtorDeckSocketBackpressureTest` (core commonTest, fake Darwin-shaped engine) fails with the old
  value. Android unaffected (OkHttp socket factory).
- [x] **F24. Relay cancel on background expiry never went out.** The expiry handler only queued
  `xferCancel` and UIKit suspended the app right after. Now `BackgroundTime.remainingMs()` is
  polled; at ≤ 10 s left every running transfer is cancelled and the grant is held until
  `ComputerRelay.queuedBytes()` (new) is 0 or 1 s before the deadline; the expiry handler stays as
  a last resort. Tested with virtual time in `RelayBackgroundKeeperTest`. Remaining limit: the
  receiver's cancel still waits behind relay chunks already queued (up to 8 MiB); on a link that
  can't drain that in ~9 s the receiver may still pause instead — dropping queued chunks would need
  a per-transfer socket queue (not done). Device check: F18.
- [x] **F25. Webcam encoder memory.** The per-frame path used `CIImage`/`UIImage`/`NSData`, which
  Kotlin/Native keeps alive until GC — pinning camera pixel buffers (risking `OutOfBuffers` stalls)
  and ~8 MB bitmaps. Now `VTPixelTransferSession` → reused BGRA `CVPixelBuffer` →
  `VTCreateCGImageFromCVPixelBuffer` → `CGImageDestination` into `CFData`, all released before
  `encode` returns; the encoder is closed on the video queue on release. `WebcamJpegEncoderTest`
  runs it on synthetic 4:2:0 and BGRA buffers in the simulator. Instruments profile: F17.
- [x] **F26. Capture preset ignored the aspect ratio.** A 640×360 demand got VGA (4:3) and came
  out 480×360. The tier now picks 4:3 vs 16:9 first, like Android's selector; tests added.
- [x] **F27. Camera interruptions were silent.** `AVCaptureSessionWasInterruptedNotification` is
  now observed: any reason but backgrounding reports "camera failed" (Mac gets `stopped`, the user
  can Resume); backgrounding is left to AVFoundation's auto-resume, as CameraX does.
- [x] **F28. Dark edge row in portrait frames.** Scaling both axes by width left the crop up to
  1 px outside the image. The pixel-transfer scale hits the exact `frameSize`; the encoder test
  checks every edge pixel is white.
- [x] **F29. Privacy manifest before TestFlight.** `iosApp/iosApp/PrivacyInfo.xcprivacy` added
  (UserDefaults CA92.1, system boot time 35F9.1, file timestamps C617.1, no tracking); moved into
  release step 3.

## Found in the review of the fix batch (2026-12-02)

- [ ] **F30. mDNS replies leave through one interface.** multicast-dns sends every answer through
  one multicast interface (the OS default, usually en0). A computer whose primary network is
  Ethernet on another subnet than the phone's Wi-Fi never answers on the Wi-Fi. Fix: one responder
  per LAN interface, each publishing only that interface's address; needs a multi-homed test
  machine. Manual entry works meanwhile (README says so).
- [ ] **F31. Android emulator check of this batch.** No emulator was running, so the new
  `preferredHost` path and the Android app were only checked by unit tests, lint and assembleDebug.
  Run on the Pixel 10 Pro AVD: launch, Nearby computers with the rebuilt companion, no crash.
- [ ] **F32. Pairing-confirmation and blocked-explainer UI on iOS.** The "Enter an address instead"
  button on the Local Network explainer is new UI; check the layout on a small iPhone and that the
  connect screen it opens has no nearby list noise (real device, F4).

## Dev environment notes

- iOS UI automation uses Meta's `idb` (Homebrew `idb-companion` + `~/.idb-venv/bin/idb`), because
  this Xcode install has no Simulator.app window.
- Emulator reaches the Mac's companion at `10.0.2.2:7710`; the iOS simulator at `127.0.0.1:7710`.
