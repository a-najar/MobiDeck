# MobiDeck Kotlin Multiplatform architecture

MobiDeck's phone app is one Compose Multiplatform (CMP) code base that ships as an **Android** app and
an **iOS** app. Domain, protocol and design system also compile for a **desktop JVM** target, which
is how a future Compose Desktop companion can replace the Electron one (see the last section).

Hard rules, enforced on every target (and in CI by `./gradlew architectureCheck`: `gradle/module-rules.gradle.kts`
for module dependencies, `architecture/` Konsist tests for imports and layers; see CONTRIBUTING.md):

- **No Material / Material3.** The UI is the Deck design system (`.claude/skills/deck-design-system`).
  The root `build.gradle.kts` excludes `androidx.compose.material*` and `org.jetbrains.compose.material*`
  from every configuration of every subproject, and `NoMaterialTest` scans every `*Main` source set.
- **`commonMain` is platform-free.** No `android.*`, `java.*`, `javax.*`, `okhttp3.*` or `platform.*`
  imports. A platform need is a **port** (interface in `commonMain`) with an Android / iOS
  implementation wired in `di/`. `expect`/`actual` is only used for tiny leaf utilities
  (`Uptime`, `DeckHaptics` factory, the container lookup).
- Packages stay `dev.youdroid.mobideck.*`. Clean-architecture layers are unchanged
  (`.claude/skills/clean-architecture`): `ui → domain ← data`, `ui → designsystem`.

## Module layout

```
MobiDeck/
├── shared/core          KMP library: domain/ + data/       android · iosArm64 · iosSimulatorArm64 · jvm("desktop")
├── shared/designsystem  KMP library: Deck theme/components android · iosArm64 · iosSimulatorArm64 · jvm("desktop")
├── shared/app           KMP library: ui/ + di/ + platform/ android · iosArm64 · iosSimulatorArm64
│                        → iOS static framework "MobiDeckShared"
├── androidApp           com.android.application shell (applicationId dev.youdroid.mobideck)
├── iosApp               Xcode project, SwiftUI host (bundle id dev.youdroid.mobideck, iOS 17+)
├── desktop-companion    Electron/TypeScript desktop companion (server side of the protocol)
├── mac-camera           macOS Camera Extension used by the companion's webcam route
└── protocol/PROTOCOL.md normative wire protocol (v1 … v1.6)
```

Dependencies: `androidApp → shared:app → shared:core, shared:designsystem`; `shared:core → shared:protocol`;
`desktopApp → desktop:server → shared:protocol` (+ `desktopApp → shared:designsystem`). `shared:core` never
depends on the design system in production code (its `commonTest` uses it for one icon-name check).

| Module | Plugins | What lives where |
|---|---|---|
| `:shared:core` | kotlin-multiplatform, `com.android.kotlin.multiplatform.library`, serialization | **commonMain**: `domain/remote/*` (models, ports `DeckRemote`/`PairingStore`/`DeckPreferences`/`KeyImageCache`/`DesktopDiscovery`, gestures, pacing, webcam state machine, relay domain), `data/remote/*` (`RemoteProtocolMapping` — phone-side mapping; the codec and message types are in `:shared:protocol` — `WebSocketDeckRemote` over the `DeckSocketFactory` port, `KeyValuePairingStore`, `KeyValueDeckPreferences`, `DiskKeyImageCache` on okio, `DiscoveredDesktops`, relay `RelayWire`/`RelayRouter`/`RelayHub`), `data/storage/KeyValueStore` port + `wipeOnFreshInstall`, `SingleItemKeyValueStore` (a whole store in one item of the `SecureItems` port, so edits are atomic). **androidMain**: `OkHttpDeckSocketFactory` (exposes OkHttp's real `queueSize()`, which webcam frame dropping and relay flow control need), `SharedPrefs*` stores (same prefs files and keys as before), `NsdDesktopDiscovery`, `DiskKeyImageCache(File)`. **iosMain**: `darwinDeckSocketFactory()`, `KeychainKeyValueStore` (`SingleItemKeyValueStore` over `KeychainItems`), `UserDefaultsKeyValueStore`, `BonjourDesktopDiscovery`, `IosDataStores`. **ktorMain** (iOS + desktop only, never Android): `KtorDeckSocketFactory`, `deckHttpClient` and the Ktor dependencies. **desktopMain**: `desktopDeckSocketFactory()` (Ktor OkHttp engine). Shared fakes: `src/testFixtures/kotlin` (added to `commonTest` of core **and** app). |
| `:shared:designsystem` | kotlin-multiplatform, android KMP library, compose compiler, `org.jetbrains.compose` | Everything in commonMain except the haptics actuals: Android `Vibrator`, iOS UIKit feedback generators, desktop no-op. |
| `:shared:app` | kotlin-multiplatform, android KMP library, compose compiler, `org.jetbrains.compose` | **commonMain**: every screen (`ui/remote/*`, `ui/catalog/*`), the three ViewModels (JetBrains multiplatform lifecycle), `di/AppContainer` (common wiring of connections + relay), platform ports (`platform/PlatformServices`, `PlatformCapabilities`, `PlatformPermissions`, `DisplayControl`, `camera/QrScanner`, `camera/WebcamCamera`, `deeplink/DeepLinkInbox`), strings in `composeResources`. **androidMain**: `di/AndroidAppContainer` (`AppContainer(context, onRelayReady)`), `AppContainerOwner`, `platform/Android*`, CameraX/ZXing (`AndroidQrScanner`, `AndroidWebcamCamera`, `QrDecoder`, `JpegFrameEncoder`, `WebcamAnalyzer`), the few Android `R` strings `:androidApp` reads (`app_name`, `relay_*`). **iosMain**: `MainViewController()`, `handleDeepLink(url)`, `di/IosAppContainer`, `platform/Ios*` (AVFoundation QR scanner, permissions, idle timer), `platform/camera/IosWebcamCamera` + `WebcamCaptureSession` (AVFoundation webcam), `platform/relay/UIKitBackgroundTime`. commonMain also holds the relay background policy `platform/relay/RelayBackgroundKeeper` behind the `BackgroundTime` port. |
| `:androidApp` | `com.android.application`, compose compiler | `MainActivity`, `MobiDeckApplication` (owns the container), `PairingDeepLink`, relay foreground service (`platform/relay/*`), manifest, launcher resources, network security config. |

### Dependency injection

`di/AppContainer` (commonMain) takes the platform implementations of the ports and builds the
multi-computer `ComputerConnections`, one `WebSocketDeckRemote` per computer and the `RelayHub`:

- **Android**: `MobiDeckApplication.container = AppContainer(this, ::startRelayServiceOnTransfers)`
  (androidMain factory): OkHttp sockets, SharedPreferences stores, `cacheDir/key-images`, NSD,
  `Build.MODEL`, `Dispatchers.IO`, `PlatformCapabilities.Full`. `MainActivity` gets its
  `RemoteDeckViewModel` from `RemoteDeckViewModel.Factory`, which finds the container through the
  `Application` (`AppContainerOwner`).
- **iOS**: `IosAppContainer.instance` (process-wide, lazy): Ktor Darwin sockets, Keychain pairing
  store (wiped on the first launch after an install, because Keychain items outlive an uninstall),
  UserDefaults preferences, `Library/Caches/key-images`, Bonjour, `UIDevice.name`, `Dispatchers.IO`,
  `iosPlatformServices()` (incl. `IosWebcamCamera`), and `onRelayReady = keepRelayAliveInBackground(…, UIKitBackgroundTime)`.
  `MainViewController()` builds the ViewModels with
  `RemoteDeckViewModel.factory(container)` / `RelayViewModel.factory(container)`, forwards
  `mobideck://` links with `PendingDeepLinkEffect(iosDeepLinks, viewModel::onPairingLink)` and shows
  `RemoteDeckRoute`.
- `PlatformCapabilities.clientFeatures()` decides which client features the phone announces in
  `hello`/`pair`: a platform without the webcam pipeline or the relay background work does **not**
  announce `camera` / `relay`, so desktops never start those flows with it.

## Building and running

All Gradle commands run from `MobiDeck/` with `./gradlew`. Use the JDK bundled with Android Studio:
`export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`.

Toolchain: AGP 9.5.3, Kotlin 2.4.21, Compose Multiplatform 1.12.2 (1.13 needs compileSdk 37.1),
JetBrains lifecycle 2.11.0, navigationevent 1.1.0, Ktor 3.6.2, kotlinx-serialization 1.13.0,
coroutines 1.11.0, okio 3.18.2, atomicfu 0.33.0. All in `gradle/libs.versions.toml`.

### Android

```sh
./gradlew :androidApp:assembleDebug            # APK: androidApp/build/outputs/apk/debug/
./gradlew :androidApp:installDebug             # on a connected device / emulator
./gradlew :androidApp:lintDebug
```

### iOS

Open `iosApp/iosApp.xcodeproj` in Xcode, pick the **iosApp** scheme and a simulator, Run. The
"Compile Kotlin Framework" build phase runs `iosApp/scripts/build-kotlin-framework.sh`, which finds
a JDK (Android Studio's first) and calls `./gradlew :shared:app:embedAndSignAppleFrameworkForXcode`.

From the command line:

```sh
iosApp/scripts/simulator.sh run        # build + install + launch on one simulator, by UDID
iosApp/scripts/simulator.sh openurl 'mobideck://pair?v=1&host=127.0.0.1&port=7710&id=srv&name=Mac&code=123456'
SIMULATOR_UDID=<udid> iosApp/scripts/simulator.sh run   # another simulator (`xcrun simctl list devices`)
DRY_RUN=1 iosApp/scripts/simulator.sh run               # print the xcodebuild / simctl commands
```

Always target a simulator by UDID (`-destination 'id=<udid>'`, `xcrun simctl … <udid>`), never by
name or `booted`: three simulators on the dev Mac are named "iPhone 17e". The script defaults to the
team's dev simulator `28A22BF7-2E7F-4FBF-913C-E3CF9F263407`; `SIMULATOR_UDID` overrides it, and also
pins the Kotlin/Native simulator tests (`SIMULATOR_UDID=<udid> ./gradlew :shared:app:iosSimulatorArm64Test`;
unset, Kotlin picks its default device). For a device build, set your team in
`iosApp/Configuration/Config.xcconfig`.

Info.plist declares the `mobideck` URL scheme, `NSBonjourServices` (`_mobideck._tcp`),
`NSLocalNetworkUsageDescription`, `NSCameraUsageDescription`, `NSAllowsLocalNetworking` (plain
`ws://` on the LAN) and `CADisableMinimumFrameDurationOnPhone` (required by Compose).

### Tests

| Module | Tasks |
|---|---|
| `:shared:core` | `:shared:core:testAndroidHostTest` (common + JVM MockWebServer suites, also run over the Ktor client) · `:shared:core:desktopTest` · `:shared:core:iosSimulatorArm64Test` (the last two also run `ktorTest`, e.g. `KtorDeckSocketBackpressureTest`) |
| `:shared:designsystem` | `:shared:designsystem:testAndroidHostTest` (incl. `NoMaterialTest`, `DeckSymbolsTest`, `DeckSymbolsFormatJavaParityTest`) · `:shared:designsystem:desktopTest` · `:shared:designsystem:iosSimulatorArm64Test` (incl. Compose UI semantics tests) |
| `:shared:app` | `:shared:app:testAndroidHostTest` (incl. Android-only `QrDecoderTest`) · `:shared:app:iosSimulatorArm64Test` (incl. `DeckAccessibilityLabelsTest`, a Compose UI test) |
| `:androidApp` | `:androidApp:testDebugUnitTest` (`PairingDeepLinkTest`) |

Compile checks for the other targets: `:shared:core:compileKotlinDesktop`,
`:shared:designsystem:compileKotlinDesktop`, `:shared:*:compileKotlinIosArm64`,
`:shared:app:linkDebugFrameworkIosSimulatorArm64`.

Test conventions: pure tests live in `commonTest` and use `kotlin.test`. Backticked test names must
not contain `,` `(` `)` (Kotlin/Native rejects them). Tests that need OkHttp `MockWebServer`, JUnit
rules or real `SharedPreferences` stay in `androidHostTest`. Compose UI tests (`runComposeUiTest`,
`compose-ui-test`) live in `iosTest`: the Android host has no Robolectric. A Kotlin/Native test binary
has no Keychain (`errSecNotAvailable`), so Keychain logic is tested through the `SecureItems` fake.

## Platform capability matrix

| Feature | Android | iOS (first cut) |
|---|---|---|
| Key deck, folders, profiles (decks), key states, gestures | yes | yes |
| Touch strip, sliders | yes | yes |
| Trackpad + keyboard (remote input) | yes | yes |
| Up to three computers at once (tabs) | yes | yes |
| Pairing: manual address + code | yes | yes |
| Pairing: `mobideck://` deep link | intent filter (`PairingDeepLink`) | `CFBundleURLTypes` + SwiftUI `onOpenURL` → `handleDeepLink` |
| Pairing: QR scan | CameraX + ZXing | AVFoundation `AVCaptureMetadataOutput` (no camera on the simulator: black preview) |
| Discovery `_mobideck._tcp` | NSD | Network.framework `nw_browser` + IPv4-only `nw_connection` resolution; a refused Local Network shows the local-network explainer (`DiscoveryState.LocalNetworkDenied`) |
| Haptics | `Vibrator` | UIKit impact / selection feedback generators |
| Keep screen on while the deck shows | yes | yes (`idleTimerDisabled`) |
| Immersive deck (hide system bars) | yes | yes (`IosDisplayControl` → `SystemBarsRequests` → SwiftUI `.statusBarHidden` + `.persistentSystemOverlays(.hidden)`) |
| Pairing secrets | SharedPreferences, excluded from backup | Keychain `AfterFirstUnlockThisDeviceOnly`, one item for the whole store (atomic edits; per-key items of older builds migrate on first read), wiped on the first launch after an install |
| WebSocket transport | OkHttp (real send-queue size) | Ktor Darwin with rendezvous outgoing channels (`DECK_OUTGOING_FRAMES = 0`): `queueSize()` misses at most `DECK_HIDDEN_FRAMES = 2` frames (one in Ktor's outgoing processor, one being written by `NSURLSessionWebSocketTask`), within PROTOCOL.md's "about two frames"; `KtorDeckSocketBackpressureTest` checks it |
| **Webcam mode (v1.5)** | yes | yes: `IosWebcamCamera` (AVCaptureSession → `AVCaptureVideoDataOutput` → `VTPixelTransferSession` scale → ImageIO JPEG q70, all CF objects released per frame → the common `WebcamFrameGate`/pacer); interruptions other than backgrounding report "camera failed"; `camera` announced. Simulator has no camera, so only verified to launch/build — real-device check pending (F17) |
| **Clipboard / file relay between computers (v1.6)** | yes, dataSync foreground service | yes: while the app is open; a UIKit background task (`RelayBackgroundKeeper` + `UIKitBackgroundTime`) finishes an in-flight transfer, cancels it ~10 s before the background time runs out and holds the task until `ComputerRelay.queuedBytes()` is 0; `relay` announced. No `UIBackgroundModes` needed. The phone is a router only (protocol v1.6), so no phone clipboard / Files integration |

## Known gaps and follow-ups

- iOS Back is the Compose iOS edge-swipe through `NavigationBackHandler`; verified to compile, not yet
  exercised by hand on a device.
- `KeychainKeyValueStore` keeps the whole pairing store in one Keychain item (`mobideck.snapshot.v1`,
  a JSON object of the logical keys), so an edit is one `SecItemUpdate`/`SecItemAdd` and atomic. While
  the Keychain can't be read (before first unlock), reads return null and edits are dropped rather
  than written over the stored state.
- `BonjourDesktopDiscovery` resolves a service by opening an IPv4 TCP `nw_connection` to it and
  cancelling it once ready, so the companion sees a short connection without a WebSocket upgrade.
- iOS cannot read back a refused Local Network prompt. `IosPlatformPermissions` reports it granted;
  the Bonjour browse detects the refusal (`nw_browser` waiting/failed with `-65570 PolicyDenied` /
  `-65555 NoAuth`) and reports `DiscoveryState.LocalNetworkDenied`, which shows the same
  `LocalNetworkPermissionScreen` as Android. `PlatformCapabilities.silentLocalNetworkDenial` still
  adds a Settings hint under "Couldn't reach". The error codes still need a device to confirm.
- Android ships no Ktor at all. `KtorDeckSocket` and the Ktor dependencies live in `:shared:core`'s
  `ktorMain` source set, shared only by the iOS targets and `desktop` (an extension of the default
  hierarchy template); its tests are in `ktorTest`. The Android host tests compile `ktorMain` in
  (`kotlin.srcDir`) so the MockWebServer suites still run over Ktor's OkHttp engine there.
  `:androidApp:dependencies --configuration releaseRuntimeClasspath` lists no `io.ktor`.
- The QR preview follows the interface orientation by mapping it to `videoRotationAngle`. This has
  not been checked on a device in landscape yet.
- Compose's bundled ICU is built for iOS simulator 18.5 while the app targets 17.0: a linker warning
  only.
- Keychain store, UserDefaults store and Bonjour browse are compile-checked and launch-checked on the
  simulator, not yet run against a real desktop from an iPhone.

## Next: Compose Desktop companion

Goal: replace the Electron/TypeScript companion in `desktop-companion/` (≈29 k lines in `src/`,
≈6 k in `app/`; Node 24, `ws`, `bonjour-service`, Electron 45, electron-builder) with a Compose
Desktop app that reuses `:shared:core` and `:shared:designsystem` through their `jvm("desktop")`
target. One language for protocol, models and UI on all three platforms; the protocol is then
implemented once for both ends instead of twice.

### What exists today in the companion

- **Core server** (`src/`): `server.ts` (WebSocket server on 7710, sessions, rate limits),
  `protocol.ts` (message codec), `pairing.ts` / `device-store.ts` / `server-identity.ts` (pairing
  code, token hashes, server id), `discovery.ts` (mDNS advertise with conflict renaming),
  `deck-service.ts`, `companion.ts`, `config.ts` / `settings.ts` / `storage.ts` (`~/.mobideck`).
- **Features**: `actions/` (validate → build commands → `execFile`), `multi-step.ts`, `strip/`
  (touch strip, sliders, frontmost-app defaults), `live/` (clock, battery, CPU, memory, now playing,
  unread mail, meeting toggles), `follow/` (follow frontmost app), `keystate/`, `profiles/`
  (decks, bundles, import/export, pairing URI + QR), `images/` + `icons.ts` + `apps/` (key images,
  installed apps and their icons), `clipboard/` + `snippets/`, `remote-input/` (persistent JXA
  helper on macOS, PowerShell `SendInput` helper on Windows), `relay/` (v1.6 transfers, `MDX1`
  framing), `camera/` (loopback client to the Camera Extension on 127.0.0.1:7719, MJPEG server on
  127.0.0.1:7720 for the OBS route).
- **Electron shell** (`app/`): `main.ts` (tray/menu bar, windows, IPC, start at login, Accessibility
  status), renderer (`renderer/*.ts` + `index.html` + `styles.css`: pairing code, phones, deck editor,
  action picker, folders, multi-step, profiles + QR, clipboard, relay, remote input, webcam card),
  and pure view models with tests (`*-model.ts`).

### Mapping TypeScript → Kotlin

| TypeScript | Kotlin destination | Reuse / new |
|---|---|---|
| `protocol.ts`, `relay/wire.ts`, `relay/codec.ts`, `camera/relay-framing.ts` | new **`:shared:protocol`** (KMP, commonMain) split out of `:shared:core/data/remote` | Reuse `RemoteProtocol`, `KeyStateProtocol`, `StripProtocol`, `RelayWire`. Today `ClientMessage` / `ServerMessage` are `internal` and only encode client→server / decode server→client; the server needs both directions, so make the message types public and symmetric. Camera loopback framing is new. |
| `profiles/pairing-uri.ts`, `pairing.ts` | `:shared:protocol` (URI) + `:desktop:server` (codes, token hashing) | `PairingLink` parsing already exists; add the builder. Token hashing via okio `sha256` (already used). |
| key models in `config.ts`, `strip/*`, `keystate/hub.ts`, `follow/config.ts`, `snippets/config.ts` | `:shared:core/domain` | Reuse `KeyFace`, `TouchStrip`, `KeyState`, `DeckProfiles`, `FollowApp`; add the desktop-only config models in a new `domain/desktop` package (pure). |
| `server.ts`, `companion.ts`, `deck-service.ts`, `rate-limit.ts`, `multi-step.ts` | new **`:desktop:server`** (JVM) | Ktor server (CIO engine + WebSockets) on 7710. Same session rules, same feature gating. |
| `discovery.ts` | `:desktop:server` | JmDNS (pure Java) advertising `_mobideck._tcp` with TXT `v`, `id`, `name`, plus the same "try `Name (2)`" conflict renaming. |
| `device-store.ts`, `storage.ts`, `settings.ts`, `config.ts` | `:desktop:server` | Same files in `~/.mobideck` (or `$MOBIDECK_HOME`), same JSON schema. Must **preserve unknown keys** on rewrite so Electron and Compose builds can alternate during the beta. |
| `actions/*`, `action-catalog.ts`, `icons.ts`, `images/*`, `apps/*` | `:desktop:server` (`actions`, `images`, `apps` packages) | Command building stays pure and testable; execution through `ProcessBuilder` (no shell, argv only, as today). Icon extraction keeps the current `sips` / PowerShell commands at first. |
| `remote-input/*` | `:desktop:server` `input` package | Phase 1 reuses the same JXA / PowerShell helper scripts as resources (they are constants) driven over stdin; later optional JNA / Panama (`CGEventPost`, `SendInput`) for lower latency. |
| `live/*`, `strip/frontmost.ts`, `follow/*` | `:desktop:server` `live` / `follow` packages | OSHI for battery, CPU, memory; frontmost app via `NSWorkspace` (JNA) on macOS and `GetForegroundWindow` on Windows, or the current scripts first. |
| `clipboard/*`, `relay/os-clipboard.ts`, `relay/*` | `:desktop:server` `relay` / `clipboard` packages | Reuse `RelayRouter` / `RelayWire`; the receiver/sender state machines are new on the server side. AWT `Toolkit` clipboard for text, images and file lists. |
| `camera/relay-client.ts`, `camera/service.ts`, `camera/mjpeg-server.ts` | `:desktop:server` `camera` package | Ktor raw sockets for the 7719 loopback client; Ktor server for the 127.0.0.1:7720 MJPEG route (keep the `Host` check, 4 viewers max, drop-not-queue). Reuse the `CameraDemand` domain model. |
| `app/main.ts` (tray, windows, IPC, login item) | new **`:desktopApp`** (Compose Desktop, `org.jetbrains.compose` `application {}`) | Compose `Tray`, `Window`; no IPC: the UI calls `:desktop:server` directly through ViewModels. |
| `app/renderer/*`, `app/*-model.ts` | `:desktopApp` `ui/` + ViewModels | Built from `:shared:designsystem` (`DeckKey`, `DeckTile`, `DeckTabs`, `DeckListRow`, `DeckTextField`, …). The deck editor can render keys with the very components the phone uses. Pure view models port 1:1 to `commonTest`-style tests. |
| `main.ts` (CLI) | `:desktop:server` `main` | Headless `mobideck start` for development and CI. |

`:shared:designsystem` needs pointer-first variants for desktop (hover states, right-click menus,
keyboard focus rings already exist as `DeckIndication`). Haptics are already a no-op on desktop.

### What the desktop needs natively

- **Input injection**: macOS `CGEventPost` with Accessibility (TCC) permission; Windows `SendInput`.
  Accessibility is granted to the *app bundle*, so the jpackage `.app` needs a stable bundle id
  (keep `dev.youdroid.mobideck.companion`) and a stable signature, or users must grant it again.
- **mDNS advertising** on every LAN interface (JmDNS per interface on multi-homed hosts).
- **Tray / menu bar**: Compose `Tray` (AWT `SystemTray`); macOS template icon and no Dock icon
  (`LSUIElement` in the jpackage Info.plist).
- **Camera / OBS route**: loopback TCP client to the Camera Extension, loopback MJPEG HTTP server,
  the "MobiDeck Webcam" window (decode JPEG with Skia `Image.makeFromEncoded`), and embedding the
  signed system extension in `Contents/Library/SystemExtensions` (today electron-builder does it).
- **Clipboard and files**: AWT clipboard (text, image, `javaFileListFlavor`), file pickers
  (`FileDialog`), the download folder, reveal in Finder / Explorer.
- **Start at login**: macOS `SMAppService` / LaunchAgent; Windows `HKCU\…\Run`.
- **Firewall**: Windows prompts for the bundled `java.exe` launcher; the installer should add the rule.

### Risks

- **Protocol drift while two companions exist.** Mitigation: golden JSON fixtures under
  `protocol/fixtures/` consumed by both the Node tests and Kotlin `commonTest`, and the phone's
  existing MockWebServer suites pointed at the Kotlin server.
- **Config compatibility.** Rewriting `profile.json` / `settings.json` with a schema that drops
  unknown fields would lose user data; use `JsonObject` passthrough for unknown keys.
- **macOS permissions and signing.** A new binary identity resets Accessibility and Automation
  grants; notarization of a JVM runtime needs the hardened runtime and JIT entitlements.
- **Camera Extension packaging** moves from electron-builder to jpackage plus custom signing steps.
- **Footprint.** A jlinked runtime is about 60–90 MB, similar to Electron; JVM start time matters for
  start at login (use AppCDS).
- **Native edges.** JNA / Panama code is untestable on CI without the OS; keep it behind ports with
  dry-run fakes, like today's `MD_INPUT_DRY_RUN`.
- **Linux stays unsupported**, as today ("Unsupported platform" for key actions).

### Suggested phases

Status and the agreed division of work: [desktop-compose-plan.md](desktop-compose-plan.md)
(`:shared:protocol`, `:desktop:server`, `:desktopApp` exist; phase 1 in progress).

1. **Protocol module.** Extract `:shared:protocol` from `:shared:core/data/remote` (public, symmetric
   messages, pairing URI builder, relay and camera framing) and add the shared golden fixtures. Phone
   behaviour must not change: all existing core tests stay green.
2. **Headless server.** `:desktop:server` with Ktor WebSocket server, pairing, device store, JmDNS,
   deck service, actions and key images, reading the same `~/.mobideck`. Run the phone apps (Android
   and iOS) against it; port the Node `server*.test.ts` suites as JVM tests.
3. **Interactive features.** Remote input (reusing the helper scripts), touch strip, live keys,
   follow app, clipboard history and snippets, profiles.
4. **Compose Desktop UI.** `:desktopApp`: tray, main window (pairing code, phones, failures,
   Accessibility status), deck editor, action picker, profiles and QR, built on `:shared:designsystem`.
5. **Relay and camera.** v1.6 transfers and the v1.5 camera relay + OBS route + Webcam window.
6. **Packaging and switch-over.** jpackage DMG / MSI, signing, notarization, Camera Extension
   embedding, start at login, same app id and data folder; beta next to Electron (only one can own
   port 7710), then retire `desktop-companion/`.
