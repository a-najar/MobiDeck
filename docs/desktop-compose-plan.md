# Compose Desktop companion — plan

Replaces the Electron/TypeScript companion in `desktop-companion/` with a Kotlin/Compose Desktop app
that reuses `:shared:protocol`, `:shared:core` and `:shared:designsystem`. Background, the full
TypeScript → Kotlin mapping and the risks are in [kmp-architecture.md](kmp-architecture.md), section
"Next: Compose Desktop companion". The wire protocol is [protocol/PROTOCOL.md](../protocol/PROTOCOL.md).

## Ground rules (every phase)

- **The Electron companion keeps shipping** until phase 6. Never break or delete it:
  `cd desktop-companion && npm test` stays green. It is the **behavioural reference**: port its rules
  (sessions, pairing, rate limits, token hashing, file formats in `~/.mobideck`) faithfully and port
  its test cases to Kotlin tests. When Kotlin and TypeScript disagree, TypeScript wins.
- **Phones must not regress**: `./gradlew :shared:core:allTests :shared:designsystem:allTests
  :shared:app:testAndroidHostTest :androidApp:assembleDebug` stays green.
- **Ports + fakes, no mocks.** Pure logic is unit-tested; native / OS edges (mDNS, processes, input
  injection, clipboard, camera) sit behind ports with dry-run fakes in
  `desktop/server/src/testFixtures` (consumed with `testFixtures(project(":desktop:server"))`).
- **Config files preserve unknown JSON keys** on rewrite (`preservingUnknownKeys`): the Electron and
  Kotlin builds alternate during the beta.
- **Ports in dev**: the Kotlin companion listens on **7711** (`ServerConfig.DEV_PORT`). The user's
  Electron app owns 7710 — never bind or kill it. **`MOBIDECK_HOME` always points to a temp/build
  folder** in tests and `gradle run` (the build scripts set it); never the real `~/.mobideck`.
- Toolchain: Kotlin 2.4.21, Compose Multiplatform 1.12.2 (pinned), AGP 9.5.3, Ktor 3.6.2 (catalog).
  If the default JDK fails, use Android Studio's JBR:
  `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`.
- Conventional Commits, scope `mobideck`. Never push.

## Modules

| Module | Kind | Role |
|---|---|---|
| `:shared:protocol` | KMP (android, iosArm64, iosSimulatorArm64, jvm `desktop`) | Wire messages **both directions** (`ClientMessage`, `ServerMessage`), `RemoteProtocol` codec (`encode`/`decode` for the phone, `encode`/`decodeClient` for the server), `ErrorCodes`, `CloseCodes`, `ServerMessages` builders, `PairingUri` build + parse; v1.6 relay in `relay/` (phase 4): `RelayWire` (names, limits, reasons, raw helpers the phone forwards with), typed `RelayMessage` + `RelayCodec` (`decode(text, RelayRole.Computer / Phone)`, `encode`; port of wire.ts `parseRelayMessage`), `Mdx1` (MDX1 frames, port of codec.ts). Golden fixtures tests. |
| `:shared:core` | KMP | Phone domain + data. Depends on `:shared:protocol` (`api`). Keeps the phone-side defensive mapping (`RemoteProtocolMapping.kt`, `KeyStateProtocol.kt`, `StripProtocol.kt`) and the relay router (`RelayRouter`, `RelayHub`; `RelayFrames.kt` adapts its zero-copy frames to `Mdx1`). |
| `:desktop:server` | Kotlin/JVM + `application` + `java-test-fixtures` | Headless companion: Ktor CIO + WebSockets, sessions, pairing, storage, discovery, actions, input. `./gradlew :desktop:server:run --args="start --port 7711"`. |
| `:desktopApp` | Compose Desktop (`org.jetbrains.compose` `application {}`) | Tray + windows on `:shared:designsystem`, talks to `:desktop:server` in-process through `CompanionApi`. `./gradlew :desktopApp:run`. |

Golden fixtures: `protocol/fixtures/` (see its README) — checked by `:shared:protocol`
`GoldenFixturesTest` + `relay/RelayFixturesTest` (embedded at build time, every target) and by
`desktop-companion/src/protocol-fixtures.test.ts`. Relay: `relay-to-computer/`, `relay-to-phone/`,
`mdx1/` (phase 4). Camera Extension link: `camera-relay/` (phase 5; checked by `:desktop:server`
`camera/CameraRelayFramingTest` and `desktop-companion/src/camera/relay-framing-fixtures.test.ts`).

## Ports (`:desktop:server`)

| Port | Package | Fake (testFixtures `…desktop.server.fakes`) |
|---|---|---|
| `Clock` (`fun nowMillis(): Long`), `SystemClock` | root | `FakeClock` |
| `ServerIdentityStore` (`load(): ServerIdentity`) | `storage` | `InMemoryServerIdentityStore` |
| `DeviceStore` (`list/get/upsert/remove` of `DeviceRecord`) | `storage` | `InMemoryDeviceStore` |
| `JsonDocumentStore` (`read(): JsonDocument`, `write(JsonObject)`), `SettingsStore`, `ProfileStore` | `storage` | `InMemorySettingsStore`, `InMemoryProfileStore` |
| `Discovery` (`status`, `advertise(identity, port)`, `stop()`) | `discovery` | `FakeDiscovery` |
| `CommandBuilder` (`build(action, platform): BuildResult`) | `actions` | `FakeCommandBuilder` |
| `ActionRunner` (`run(commands): ExecutionResult`) | `actions` | `RecordingActionRunner` (dry run) |
| `InputInjector` (pointer/scroll/click/typeText/typeKey/releaseAll) | `input` | `RecordingInputInjector` |
| `SessionHandler` (`handle(socket)`) | `session` | — (placeholder `NotReadySessionHandler`) |
| `CompanionApi` (UI facade: status, pairing code, devices, discovery, start/stop/rotate/revoke) | `api` | `FakeCompanionApi` |
| Phase 4: `Clipboard` (`poll(since, maxTextChars)`, `readText`, `read`, `write`), `ClipboardHistoryStore` (+ pure `ClipboardHistoryRules`) | `clipboard` | `FakeClipboard`, `InMemoryClipboardHistoryStore` (`ClipboardFakes.kt`) |
| Phase 4: `FilePicker`, `DownloadsFolder`, `Reveal` | `files` | `ScriptedFilePicker`, `TempDownloadsFolder`, `RecordingReveal` (`RelayFakes.kt`) |
| Phase 4: `RelaySessions` + `PhoneRelayLink` (session seam), `RelayApi` (window) | `relay` | `RecordingRelaySessions`, `RecordingPhoneRelayLink`, `FakeRelayApi` (`RelayFakes.kt`) |
| Phase 5: `CameraService` / `CameraFeed`, `CameraExtensionLink`, `MjpegServer` + `MjpegServerStarter`, `CameraEdges`, `WebcamApi` (window) | `camera` | `FakeCameraFeed`, `FakeCameraExtensionLink`, `FakeCameraExtension` (loopback TCP), `FakeWebcamApi` (`CameraFakes.kt`) |
| Phase 6: `ReleaseChannel` (root), `LoginItem.status()` / `LoginItemStatus` (`settings`), `SystemExtensionActivator` (`camera`) | root, `settings`, `camera` | `FakeLoginItem` (`SettingsFakes.kt`), `NoSystemExtensionActivator` (main), `FakeSystemExtensionActivator` (`PackagingFakes.kt`); `MacSystemExtensionActivator` (helper) over `ScriptedHelperCommand` |
| Phase 7: `PowerShell` / `PowerShellScript`, `WindowsProcess` + `PowerShellRunner` (`windows`), `Firewall` (`firewall`), `FileInstanceLock.forPlatform` (`settings`), `windowsEdges` (`companion`) | `windows`, `firewall`, `settings`, `companion` | `ScriptedWindowsProcess`, `FakeFirewall` (`WindowsFakes.kt`), `NoFirewall` (main), `FakeInstanceLock` |

Changing a port signature after phase 1 starts needs the other two agents' agreement (they code
against it in parallel); adding a member with a default is fine.

## Phases

1. **Protocol + server slice + app shell** (this phase). `:shared:protocol` extracted with golden
   fixtures (done by FOUNDATION); then three parallel agents: pairing and key presses end to end on
   the Kotlin server, discovery and actions, and the app shell UI. Exit: a phone pairs with the Kotlin
   companion on 7711 (found over mDNS or by QR/IP), presses a key, the action runs; the desktop window
   shows the code, paired phones (revoke works) and server status.
2. **Deck editor UI.** Profile editing (pages, keys, folders, multi-step, action picker, icons and
   key images, installed apps), profiles + bundles import/export, pairing QR — rendered with the
   phone's own `DeckKey` / `DeckTile`.
3. **Live data, strip, follow.** Live keys (clock, battery, CPU, memory, now playing, unread mail,
   meetings) via OSHI / scripts, touch strip + sliders, follow frontmost app (`showPage`), keyState,
   remote input (trackpad / keyboard) through `InputInjector`.
4. **Clipboard + relay.** Clipboard history and snippets, v1.6 relay (`RelayWire` moves to
   `:shared:protocol`, MDX1 framing, receiver/sender), AWT clipboard and file pickers.
5. **Camera / OBS.** v1.5 camera relay: loopback client to the Camera Extension (7719), MJPEG server
   (7720) for OBS, the "MobiDeck Webcam" window.
6. **Packaging and signing.** jpackage DMG (macOS, `LSUIElement`, hardened runtime + notarization,
   Camera Extension embedding), start at login, AppCDS; beta next to Electron as "MobiDeck Beta" /
   `dev.youdroid.mobideck.companion.beta` (already set in `desktopApp/build.gradle.kts`); at the
   switch-over take `MobiDeck` / `dev.youdroid.mobideck.companion` and the default port 7710.
7. **Windows.** MSI, PowerShell helpers, firewall rule, `HKCU\…\Run`; then retire `desktop-companion/`.

## Phase 1 — division of work

FOUNDATION (done): `:shared:protocol`, fixtures + both tests, module skeletons, ports + fakes, this
plan. The three agents below start from that commit and work in parallel.

### SERVER-CORE agent

Goal: a phone pairs and presses keys against the Kotlin server.

- Session handling (`session/`): replaces `NotReadySessionHandler`. Port `server.ts` rules: 10 s
  handshake timeout, `hello` / `pair` validation exactly as `parseClientMessage` (UUID device id,
  name ≤ 64, base64url token, version first → `UNSUPPORTED_VERSION` + close 4002), errors + close codes
  (4001–4005), `NOT_AUTHENTICATED` for authenticated types before auth, `FEATURE_DISABLED` gating,
  rate limits (sliding window: 20 presses/s, 64 getImage/s, 30 slides/s…), `pressResult` message
  clamp, re-check `isStillPaired` (revoke closes the session), one session per device.
  Use `RemoteProtocol.decodeClient` for structure, then a ported `ClientMessageValidator` for content.
- Pairing (`pairing/`): code generation, single use, 5 failures → rotate + `TOO_MANY_ATTEMPTS`,
  token = 32 random bytes base64url, store SHA-256 hex only (okio), constant-time compare.
- Storage (`storage/`): file implementations of `ServerIdentityStore`, `DeviceStore`,
  `SettingsStore`, `ProfileStore` in `ServerConfig.home` (0700 dir, 0600 files, atomic temp+rename,
  unknown keys preserved, same JSON as `device-store.ts`, `server-identity.ts`, `settings.ts`).
- Deck service: load + validate `profile.json` (port the parts of `config.ts` needed for the layout
  and key → action lookup), send `layout`, key press → `CommandBuilder` → `ActionRunner` →
  `pressResult`. Image serving (`getImage`) may wait for phase 2.
- `DesktopCompanion` implementing `api/CompanionApi`; `Main.kt` wiring (stores, real discovery and
  runner from the other agent when available, else fakes behind a `--dry-run` flag).
- Tests: port `server.test.ts`, `pairing.test.ts`, `rate-limit.test.ts`, `config.test.ts` cases
  (relevant parts); an **end-to-end test** using the phone's own `:shared:core` client
  (`WebSocketDeckRemote` over `KtorDeckSocketFactory`) against `DeckServer` on a free port: pair,
  reconnect with the token, press → `RecordingActionRunner` saw the commands, revoke → disconnect.

Owns (creates / edits):
- `desktop/server/src/main/kotlin/dev/youdroid/mobideck/desktop/server/session/**`
- `…/desktop/server/pairing/**`, `…/desktop/server/storage/**` (keep the port file
  `StoragePorts.kt` signatures), `…/desktop/server/deck/**` (new: profile config, deck service),
  `…/desktop/server/companion/**` (new: `DesktopCompanion`)
- `…/desktop/server/Main.kt`, `DeckServer.kt`, `ServerConfig.kt`, `Clock.kt`
- `desktop/server/src/test/kotlin/**` except `discovery/`, `actions/`, `input/` test folders
- `desktop/server/src/testFixtures/kotlin/**/fakes/StorageFakes.kt`, `FakeCompanionApi.kt`
- `desktop/server/build.gradle.kts` (dependency lines for its packages only)

### DISCOVERY-ACTIONS agent

Goal: the server is found on the LAN and key actions run on macOS (Windows commands built and
unit-tested, run in phase 7).

- `discovery/`: `JmDnsDiscovery` implementing `Discovery`: `_mobideck._tcp`, TXT `v`/`id`/`name`,
  host `mobideck-<id>.local`, conflict renaming `Name (2)`, `Name (3)`… (`instanceName`), only LAN
  IPv4 (port `advertisedIPv4Addresses` filters: no loopback, 169.254.x, `vEthernet`, VirtualBox,
  VMware, Docker, `bridge*`, tunnels, AWDL; IPv6 off — F5) and one JmDNS instance per LAN interface
  publishing only its own address (F30). Failures (blocked multicast, macOS Local Network) go to
  `status` once per reason (`describeAdvertiseError`). Pure parts unit-tested; the JmDNS edge
  verified manually with `dns-sd -B _mobideck._tcp` on port 7711.
- `actions/`: port `actions/validate.ts`, `keys.ts`, `build-commands.ts`, `prepare.ts`,
  `multi-step.ts` into a pure `CommandBuilder` implementation (`ReferenceCommandBuilder`), with the
  JXA / AppleScript / PowerShell script constants as resources; `ProcessActionRunner` (ProcessBuilder,
  argv only, env values, 15 s timeout, `describeFailure`, Accessibility detection) and a
  `DryRunActionRunner`. Port `build-commands.test.ts`, `executor.test.ts`, `v14-actions.test.ts`,
  `multi-step.test.ts` cases.
- `input/`: `HelperInputInjector` implementing `InputInjector` over the reference helper scripts
  (`remote-input/mac-helper.ts` JXA, `windows-helper.ts` PowerShell) as resources, driven over stdin
  (`encodeInputCommand`, `parseHelperReply`), stuck-button release, dry-run mode. Port
  `remote-input/*.test.ts` cases with a fake helper process.

Owns:
- `desktop/server/src/main/kotlin/dev/youdroid/mobideck/desktop/server/discovery/**`
  (keep `Discovery.kt` signatures), `…/actions/**` (keep `ActionPorts.kt` signatures), `…/input/**`
  (keep `InputInjector.kt` signatures)
- `desktop/server/src/main/resources/**` (helper scripts)
- `desktop/server/src/test/kotlin/**/{discovery,actions,input}/**`
- `desktop/server/src/testFixtures/kotlin/**/fakes/EdgeFakes.kt`
- `desktop/server/build.gradle.kts` (dependency lines for JmDNS etc. only; catalog entries `jmdns`
  already exist)

### DESKTOP-UI agent

Goal: the tray app a user runs.

- `:desktopApp`: tray menu (status line, "Show pairing code (123 456)…", Start/Stop, Quit), main
  window: pairing-code panel (big grouped code, rotate), paired phones list (`DeckListRow`, connected
  dot, revoke with confirm), server status (`Running on 7711`, port in use, config error, discovery
  warning), all with `:shared:designsystem` components and `DeckTheme` (no Material — the build
  excludes it). Port the relevant pure view-model logic of `desktop-companion/app/model.ts`
  (`statusLine`, `formatPairingCode`, phone list ordering) with tests.
- View models (state as `StateFlow<UiState>`, intents as functions) over `CompanionApi` only; tests
  with `FakeCompanionApi` + `kotlinx-coroutines-test`. Wiring: `main()` creates the real
  `DesktopCompanion` once SERVER-CORE lands; until then the fake.
- Pointer-first variants missing in the design system (hover, context menu) are added in
  `:shared:designsystem` only if needed, without changing phone visuals (`allTests` stays green).

Owns:
- `desktopApp/**` (build script, sources, tests, resources)
- New desktop-only components in `shared/designsystem/src/commonMain/.../component/` (additive only)

### Shared files (coordinate, append-only)

- `settings.gradle.kts`, `gradle/libs.versions.toml`, root `build.gradle.kts`: FOUNDATION already
  added every module and library phase 1 needs; agents only append lines.
- `docs/desktop-compose-plan.md`: each agent ticks its own checklist below.
- `:shared:protocol` and `protocol/fixtures/`: changes go through PROTOCOL.md and both test suites.

### Phase 1 checklist

- [x] FOUNDATION: `:shared:protocol`, golden fixtures (Kotlin + Node), module skeletons, ports + fakes, plan
- [x] SERVER-CORE: sessions, pairing, stores, deck service, `DesktopCompanion`, end-to-end test
  (108 tests in `:desktop:server`). Notes for the next agents:
  - Several sessions per device are allowed, as in `server.ts` (TypeScript wins over "one session per
    device" above).
  - Content validation is a raw-JSON port of `parseClientMessage` (`session/ClientMessageValidator.kt`),
    because `decodeClient` cannot pick the right error code (version first).
  - `ActionValidator` is a port with a structural stand-in (`StructuralActionValidator`); the full
    `validate.ts` port belongs to DISCOVERY-ACTIONS.
  - `Main.kt` wires `UnavailableCommandBuilder` / `DescribingCommandBuilder` (`--dry-run`),
    `LoggingActionRunner` and `NoDiscovery` (`companion/StandInEdges.kt`) until the real edges land.
  - Not yet: toggles, touch strip/sliders, profiles, camera, relay (answered `FEATURE_DISABLED`
    without content checks), key images from `profile.json` (`ProfileImages` is plumbed; resolution
    is phase 2).
- [x] DISCOVERY-ACTIONS: JmDNS advertiser, command builder + runners, input injector
  - Wiring for `Main.kt` / `DesktopCompanion`: `JmDnsDiscovery()`, `ReferenceCommandBuilder()`,
    `ProcessActionRunner(ResponsibleApp.detect())` (or `DryRunActionRunner` for `--dry-run`),
    `HelperInputInjector.create(Platform.current(), scope, dryRun)`. Before building, run
    `ActionPreparer.prepare` on the typed action (`ActionValidator`) so `snippet` / `pasteClip` work;
    the JSON `CommandBuilder.build` validates and builds in one step.
  - Discovery: one JmDNS responder per IPv4 subnet (two interfaces in the same subnet would see each
    other's A records as a conflict); a start-up PTR query (`InstanceNameProbe`) picks
    `Name (2)`… when another companion on this computer already holds the name, because JmDNS
    ignores packets from its own address. Verified with `dns-sd -B/-L/-G` on 7711 next to a
    `dns-sd -R` registration of the same name: `Name (2)`, TXT unsuffixed, A record LAN only.
  - Helper scripts in `desktop/server/src/main/resources/mobideck/scripts/` are the reference's
    constants exported byte for byte; re-export them when the TypeScript constants change
    (`desktop-companion/src/helper-scripts-sync.test.ts` fails until you do).
  - Deferred: editor parts of `multi-step.ts` (`assembleSteps`, `describeAction`, IPC parsing —
    need the action catalogue, phase 2); meeting state / toggle backends (live keys, phase 3).
- [x] DESKTOP-UI: tray, main window, view models + tests (integration: `createCompanionApi()` now
  returns the in-process `DesktopCompanion`; `PreviewCompanionApi` removed)
- [x] Manual: Android + iOS phone pair with the Kotlin companion on 7711 and run a key
  - Integration: `systemEdges(dryRun)` (companion/SystemEdges.kt) wires the real edges for both the
    headless CLI and the desktop app; profile actions use the full validate.ts port
    (`ReferenceActionValidator`).
  - Checked headless (`start --port 7711 --dry-run`, temp `MOBIDECK_HOME`): Android emulator paired by
    `mobideck://pair` deep link (10.0.2.2), iOS simulator paired (127.0.0.1); both got the deck, key
    presses logged `dry run: /usr/bin/open …` / `/usr/bin/osascript …`; `dns-sd -B/-L` found the
    instance on 7711. `:desktopApp:run` (`MOBIDECK_PORT=7711 MOBIDECK_DRY_RUN=1`) started the server
    in-process and the Android phone reconnected with its saved token.
  - Still open: `snippet` / `pasteClip` press-time preparation (`ActionPreparer`) is not wired into
    `ActionExecution` (needs snippets + clipboard history, phase 2/4); they answer "not implemented".
- [x] Review fixes (two reviewers, after integration). Fixed, each with a test:
  - Pairing: `authenticate`, `pair` and `revoke` share one lock. A revoke or re-pair that landed
    between `hello`'s read and write could be undone (Node is single-threaded, the Kotlin server is not).
  - Sessions: remote-input queue bounded at 512 ("Remote input is busy", like the helper's
    `MAX_PENDING`); input still queued when a phone disconnects is dropped, not injected; cleanup in
    `handle()` runs under `NonCancellable`; the "connected" list is built and published under one lock.
  - Validator: JSON `null` in `gesture`, `click.state` and `typeKey.modifiers` means the default
    (the reference reads them with `??`).
  - `openUrl`: bracketed IPv6 hosts and percent-encoded hosts normalise like WHATWG `URL.href`
    (vectors generated with Node). Before, such a profile stopped the server from starting.
  - `saveSettings` keeps unknown keys inside `remoteInput`, `relay` and `clipboardHistory`.
  - `DesktopCompanion`: `stop()` closes the input helper process; start/stop/revoke run on
    `Dispatchers.IO` (`revoke` is now `suspend`); the file watcher survives a corrupt devices.json
    and starts from the profile document `start` loaded.
  - `CompanionApi` gained `configWarning`, `recentFailures` (newest 8) and `accessibilityBlocked`
    (defaulted members); the window shows them as banners and a "Recent key failures" list.
  - Bundle: "MobiDeck Beta" / `dev.youdroid.mobideck.companion.beta`, so the two apps install side by
    side with separate Accessibility grants.
  - Helper scripts: Node test compares each resource with its TypeScript constant.
  - Rejected: "a client that ignores our close frame holds the socket" — measured: Ktor CIO drops the
    TCP connection right after our close frame (test `a peer that ignores our close frame is still
    disconnected`). "`rotatePairingCode` does file I/O on the UI thread" — it is in-memory only.
  - Deferred: see D1–D8.

## Phase 1 status (2026-12-02): done

Exit criteria met. Android emulator and iOS simulator pair with the Kotlin companion on 7711 (deep
link), get the deck, run keys (dry run) and reconnect with their saved token; `dns-sd` finds the
instance; the desktop app runs the server in-process. Re-checked after the review fixes on Android
(screenshot `build/desktop-p1-final-android.png`). Gates: `:desktop:server:test` 264,
`:desktopApp:test` 24, shared and phone suites unchanged and green, `npm test` 872.

## Next: phase 2 — desktop app refactor + deck editor

Branch `feat/mobideck-desktop-app` off this one once the phase-1 PR is open.

1. **App structure first** (the refactor): split the single window into screens (Status / Pairing,
   Phones, Deck editor, Settings) with a navigation rail; one view model per screen over
   `CompanionApi`; move the tray into its own file; keep `CompanionFormat`-style pure presenters and
   their tests.
2. **Settings screen**: remote input on/off and pointer speed through `saveSettings` (nested unknown
   keys now kept), the Accessibility panel (D3), start-at-login stub.
3. **Deck editor**: pages, keys, folders, action picker over the `validate.ts` port, multi-step editor
   (`assembleSteps`, `describeAction`), installed-apps list, rendered with the phone's `DeckKey` /
   `DeckTile`; writes `profile.json` with `preservingUnknownKeys`; hot reload pushes to phones.
4. **Key images from disk** (`ProfileImages` resolution, `getImage`), **pairing QR**, **profiles**
   (`selectProfile`, profiles store) and bundles import/export.
5. `snippet` press-time preparation through `ActionPreparer` (D4; `pasteClip` waits for phase 4).

## Phase 2 — division of work

FOUNDATION (done): app structure, editor seam, the other seams with fakes and stand-ins, screenshot
harness, D6. The four agents below start from that commit and work in parallel.

### What FOUNDATION built

- **Window**: `shell/AppShell.kt` (rail `DeckNavRail` + screen host), `shell/AppDestination.kt`
  (Status, Phones, Deck, Settings; `landingDestination` = app-tabs-model.ts `landingTab`),
  `shell/AppNavigator.kt`, `shell/AppViewModels.kt` (one VM per screen), `tray/DeckTray.kt`,
  `AppServices.kt` + `CompanionFactory.kt` (`createAppServices`), `common/ScreenFrame.kt`.
  Status (`status/`) and Phones (`phones/`) are complete; Deck (`editor/`), Settings (`settings/`)
  and Decks (`decks/`) are skeletons with their final VM / screen names.
- **Editor seam** (`:desktop:server` `editor/`): `ProfileEdit` (sealed: AddApp, SetApp, AddKey,
  ReplaceAction, SetIcon, MoveKey, RemoveKey, RenameKey, SetKeyStyle, AddPage, RenamePage,
  RemovePage, SetGestureAction, ClearGestureAction, AddFolder, RemoveFolder), pure
  `ProfileEdits.apply(profile: JsonObject, edit, platform, validator): EditOutcome` (raw JSON, unknown
  keys kept, re-validated; port of profile-editor.ts + follow/editor.ts folders, test cases ported),
  `DeckEditorApi` (`deck: StateFlow<DeckDocument>`, `reload()`, `apply(edit): EditResult` Applied /
  Rejected / Conflict) implemented by `ProfileEditorService` (conflict check, `profile.json.bak` for
  hand-formatted files via `FileProfileStore`, then `DesktopCompanion.requestProfileReload()` pushes
  the deck to phones at once). `DesktopCompanion.editor` is the instance. Not ported: setStrip,
  follow-app edits, snippets, clipboard page (phases 3/4).
- **Other seams** (interfaces + stand-ins in main, fakes in testFixtures `fakes/`):
  `catalog/ActionCatalog` (+ `StarterActionCatalog`: Play/Pause, Mute, Open website),
  `apps/InstalledAppsApi` (`NoInstalledApps`; `FakeInstalledApps`), `images/ImagesApi` +
  pure `imageSourceFor` (`NoImages`; `FakeImagesApi`), `settings/SettingsApi` +
  `AccessibilityPermission` + `LoginItem` (`StoreSettingsApi` saves remote input with unknown keys;
  `UnknownAccessibility`, `UnsupportedLoginItem`; `FakeSettingsApi`, `FakeAccessibilityPermission`,
  `FakeLoginItem`), `profiles/ProfilesApi` (`SingleDeckProfiles`; `FakeProfilesApi`),
  `pairing/PairingQr.kt` `QrEncoder` / `QrMatrix` (`NoQrEncoder`; `FakeQrEncoder`),
  `FakeDeckEditorApi` (real edit rules, `SAMPLE_PROFILE`). Status already computes the pairing
  link (`status/PairingLink.kt`) and draws `QrMatrix` (`PairingQrView`).
- **Screenshots**: `desktopApp/src/test/.../screens/ScreenshotHarness.kt` (`Screenshots.render(name)
  { … }` → `desktopApp/build/screens/<name>.png`, ImageComposeScene, headless) and
  `ScreensRenderTest` (status, phones, deck-editor, settings). Run
  `./gradlew :desktopApp:test --tests '*ScreensRenderTest'`; each agent adds its own `@Test` there.
- **D6** fixed: `FileServerIdentityStore` caches the computer name (scutil once);
  `ResponsibleApp.detect` is lazy (`CompanionEdges.responsibleApp`, first called in `start` on IO;
  `ProcessActionRunner` / `HelperInputInjector` take `() -> String?`).

### EDITOR-UI agent

Deck editor screen: page tabs (visible pages; folders reached through their key, folder bar /
breadcrumb), key grid with the phone's `DeckKey` / `DeckTile` (images from `ImagesApi.load`), key
inspector (label, icon picker over `DECK_SYMBOL_NAMES`, colour via `SetKeyStyle`, glyph), add / move
/ delete keys, add / rename / delete pages, add / remove folders, drag-and-drop for `MoveKey` if
reasonable; errors and conflicts as banners. All writes through `DeckEditorApi.apply`.
Owns: `desktopApp/.../editor/**`, `desktopApp/src/test/.../editor/**`; new edit kinds in
`desktop/server/.../editor/**` (append to `ProfileEdit`, keep existing cases and signatures).

### ACTIONS agent

Full action catalogue port (action-catalog.ts) replacing `StarterActionCatalog`, multi-step
(`assembleSteps`, `describeAction`, `keySteps`), action picker + multi-step editor UI as
composables the editor embeds (`desktopApp/.../actions/ActionPicker.kt`, `MultiStepEditor.kt`,
with their own VMs), installed-apps discovery on macOS (port apps/installed-apps.ts) implementing
`InstalledAppsApi`, `snippet` press-time preparation through `ActionPreparer` (D4 snippet part).
`StructuralActionValidator` is already replaced in the app by `ReferenceActionValidator`.
Owns: `desktop/server/.../catalog/**`, `…/apps/**`, `…/actions/**`, `…/deck/ActionValidator.kt`,
`…/session/**` only for the D4 wiring in `ActionExecution` (`deck/KeyPresses.kt`),
`desktopApp/.../actions/**`, matching tests; in the editor it only adds the picker call sites the
EDITOR-UI agent leaves (coordinate: EDITOR-UI exposes `onPickAction(keyId, gesture)` hooks).

### SETTINGS agent

Settings screen: remote input toggle + pointer-speed slider via `SettingsApi` (and make the running
server re-advertise `pointer` / `keyboard` and apply the speed: `onRemoteInputChanged` hook in
`StoreSettingsApi`, a `DesktopCompanion.applySettings()` member), Accessibility panel with a native
`AXIsProcessTrusted` check (JNA or a helper) implementing `AccessibilityPermission`, "Grant access…"
opening `x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility`, correct
responsible-app name in the Status banner too (D3: pass it to `accessibilityWarning`), start-at-login
stub `LoginItem`, the pairing QR: port qr.ts (+ qr.test.ts) as a pure `QrEncoder` and wire it.
Owns: `desktop/server/.../settings/**`, `…/pairing/PairingQr.kt` + new `…/pairing/qr/**`,
`desktopApp/.../settings/**` (keep the `decks` slot), `desktopApp/.../status/**` (QR / D3 only),
matching tests; `companion/DesktopCompanion.kt` only the new settings member.

### PROFILES-IMAGES agent

Key images: `ImagesApi` implementation (files from disk, png checks/limits, app icons via `sips`
like apps/app-icons.ts, cache), `getImage` served to phones (images/publisher.ts, resolver.ts);
profiles: `ProfilesApi` implementation (store.ts / manager.ts / switcher.ts: `profiles/<id>.json`,
`activeProfile` in settings.json, `selectProfile` from phones, publishing to phones, editor
`reload()` and `DesktopCompanion`'s watched store follow the active deck), bundle import/export
(bundle.ts format), Decks section UI.
Owns: `desktop/server/.../images/**`, `…/profiles/**`, `…/storage/FileJsonDocumentStore.kt`
(profile stores), `…/session/**` for `getImage` / `selectProfile`, `desktopApp/.../decks/**`,
matching tests; `companion/DesktopCompanion.kt` only the active-store / image plumbing.

### Shared files (append-only, coordinate)

- `desktopApp/.../CompanionFactory.kt` (`createAppServices`): each agent replaces only its own
  stand-in line. `shell/AppViewModels.kt`: each agent edits only its own VM line.
  `shell/AppShell.kt`: only the agent's own `when` branch.
- `desktop/server/.../companion/DesktopCompanion.kt`: add members, don't reshape `start` / `stop`.
- `screens/ScreensRenderTest.kt`: add tests, don't edit others'. `testFixtures/.../fakes/*`: each
  agent owns its file (EditorFakes → EDITOR-UI, SettingsFakes → SETTINGS, ProfilesFakes /
  ImagesFakes → PROFILES-IMAGES, `FakeInstalledApps` moves to ACTIONS if it grows).
- This plan: each agent ticks its own line below.

### Phase 2 checklist

- [x] FOUNDATION: app structure, editor seam + port, other seams, screenshot harness, D6
- [x] EDITOR-UI: `editor/` screen (tabs, folder bar, grid with drag-and-drop, inspector, prompt /
  icon chooser / stand-in picker dialogs), pure `DeckEditorPresenter` (folders.test.ts ported).
  **Picker seam for ACTIONS:** `DeckEditorScreen(actionPicker = { target -> … })` renders your picker
  while `state.picking` is set; save with `DeckEditorViewModel.applyPicked(target, PickResult.Key |
  App | Action)` (pure `pickEdit` maps it to AddKey / AddApp / ReplaceAction / SetApp /
  SetGestureAction) and close with `closePicker()`. Hooks: `onAddAction(pageId, slot)`,
  `onPickAction(keyId, gesture)`. Until then `QuickPicker` lists no-form entries + installed apps.
  Design system (additive): `DeckSizes.inspectorPanel`, `dialogWidth`, `DeckColors.scrim`.
- [x] ACTIONS: full catalogue (`ReferenceActionCatalog`), multi-step editing, picker + steps editor + hold/double-tap panel (`desktopApp/.../actions`, entry point `KeyActions` on `AppViewModels.keyActions`), macOS/Windows installed-apps discovery, D4 snippet part
- [x] SETTINGS (also closes D3): Settings screen (Accessibility card with "Grant access…" + re-check
  loop, Remote input switch + pointer-speed slider, Start at login), `DesktopCompanion.applySettings()`
  (re-advertises `pointer` / `keyboard`, applies the speed, closes the helper when switched off),
  `MacAccessibilityPermission` (`AXIsProcessTrusted` via a JXA `osascript` one-liner, same responsible
  app as the input helper), `LaunchAgentLoginItem` (only from an installed bundle; dev runs say why),
  qr.ts ported as `pairing/qr/QrCodes.kt` (`QrCodeEncoder`; qr.test.ts ported, symbols identical to
  the TS encoder's), Status banner names the responsible app and hides once granted. Pairing-link
  hosts: the TS uses every non-internal IPv4 (`lanIPv4Addresses`); Kotlin uses
  `DiscoveryRules.advertisedIPv4Addresses` (drops VPN / virtual / link-local, keeps all if that
  leaves none) — from mDNS while advertising, else read directly, so the QR still works when mDNS is
  blocked (the reference's QR never depended on mDNS).
- [x] PROFILES-IMAGES: key images (`images/`: png.ts, platform-commands.ts, resolver.ts, publisher.ts
  ported; `ProcessImageLoader` = osascript + sips; `DiskImagesApi`; layout waits ≤ 3 s for images,
  `getImage` serves them), decks (`profiles/`: `DeckLibrary` = store.ts, `DeckSwitcher` = switcher.ts,
  `DeckManager` = manager.ts, `DeckBundle` / `DeckTransfer` = bundle.ts, export.ts, import.ts;
  `activeProfile` written by changing only that key of settings.json), `profiles` advertised +
  `selectProfile` in `DeckSessions` (`SessionProfiles`), the watcher and the editor follow the active
  deck, Settings › Decks UI (`decks/`, file dialogs behind `DeckFiles`). Not ported: Touch-strip
  images (phase 3), the app picker's batch icons (apps/app-icons.ts, ACTIONS). Existing
  `DesktopCompanionTest` cases now read the `profiles` message after `layout`.
- [x] INTEGRATION: the four branches merged; the deck editor opens the ACTIONS picker / steps editor
  through `ActionPickerHost` (`shell/KeyActionsPickerHost`), docked beside it in `shell/DeckWorkspace`,
  with "Steps…" per gesture in the inspector; saves and conflicts from the picker show in the
  editor's banner. Settings drops its "Deck content" header (Decks draws its own).
  - Checked end to end (temp `MOBIDECK_HOME`, 7711, dry run, Android emulator paired by deep link):
    rename, add an app key (its icon served by `getImage`), add a page and switch decks all reached
    the phone live; pressing the new keys logged `dry run: /usr/bin/open …`; the Kotlin-written
    profile.json and profiles/<id>.json load in the Electron `loadConfigFile`.
  - Phone fix found there: `WebSocketDeckRemote.ImageSync` kept the hashes a deck switch dropped in
    `requested`, so a later deck using the same picture (e.g. an app icon) never showed it.

- [x] REVIEW FIXES (two reviewers after integration; each behaviour fix has a test):
  - **Stale edits after a deck switch** (both reviewers, major): `DeckEditorApi.apply(edit, guard)`
    takes an `EditGuard` (deck id, plus the key's gesture action for the steps editor);
    `DeckDocument.Ready` carries its `deckId`. The service refuses with `Conflict` when the active
    deck or the guarded action changed (the reference's `revision` check). The picker and the steps
    editor send their guard; a deck switch closes the picker, steps editor and gestures panel, and a
    replaced key action closes that key's steps editor, each with a banner ("nothing was saved").
  - **Editor never saw outside changes** (both): the watcher calls `editor.reload()` after every
    changed document (hand edit, Settings › Decks rename, invalid edit), as `notifyDeckChanged` does.
  - **Active deck file deleted / renamed outside the app**: the watcher now publishes the deck that is
    active after the fallback, sends `profiles` (`switcher.changed()`) and reloads the editor
    (`activatedId` tells a real switch from a fallback).
  - **Failed switch save**: `SettingsActiveDeck.set` writes first, then changes the id in memory.
  - **Two settings.json writers**: the window's `StoreSettingsApi` now uses the companion's own store
    (`DesktopCompanion.settingsStore`); both read-modify-write under `JsonDocumentStore.exclusively`.
    `writePrivateFile` / `writePrivateBytes` (one shared helper now) use a unique temp file per write
    and delete it on failure.
  - **Lost label / glyph drafts**: `CommitField` keeps a `CommitDraft` per key and commits it when the
    key changes or the inspector leaves; a reload no longer wipes text being typed.
  - **Edits dropped while saving**: the editor queues saves (one `Mutex`, FIFO) instead of ignoring them.
  - **Cramped grid with a panel open**: the docked panel takes the inspector's place
    (`DeckEditorScreen(showInspector)`), width token `DeckSizes.sidePanel` (360 dp, additive), window
    minimum 820×600; the workspace screenshots render at the real 900×680.
  - **Double-click adds an app twice**: `chooseApp` / `chooseEntry` ignore clicks while busy; the app
    rows are disabled meanwhile.
  - **Tray "Show window"** un-minimises and brings the window to the front.
  - **Key-picture cache**: failed pictures are retried after the next deck change; a deck switch or
    Reload reads them all again.
  - **Design system / a11y**: `DeckTabs` glyphs are nullable (desktop hides "L1/R1"; phones unchanged),
    `ShortcutBox` has one Tab stop, snippet rows have radio-button semantics, the steps editor's pause
    field got the room the word "Pause" took (the timer icon carries the label).
  - Phone test made robust: `WebSocketDeckRemoteTest` "a picture dropped by a deck switch…" waited for
    an intermediate `StateFlow` value that can be conflated away (failed once in the gate); it now
    waits for the second layout. A mutant without the e8b9cd5 fix still fails it.
  - Deferred, not rejected: "Open profile.json" button, real app icons in the picker, picture from a
    file (D9–D11); the lock for profile.json writers (D12).

## Phase 2 status (2026-12-03): done

Exit criteria met: the deck editor (pages, keys, folders, drag-and-drop, icons, colours, glyphs),
the action picker over the full catalogue, the multi-step and hold / double-tap editors, installed
apps, key images from disk and app icons (`getImage`), decks (switch, create, duplicate, rename,
delete, bundle import / export), the pairing QR, Settings (remote input, pointer speed,
Accessibility, start at login). Re-checked after the review fixes on the Android emulator against
7711 with a temp `MOBIDECK_HOME`: paired, a hand edit of profile.json reached the phone live, the
edited key ran (`dry run: /usr/bin/open …`); screenshot `build/desktop-p2-final-android.png`.
Gates: `:desktop:server:test` 459, `:desktopApp:test` 168, shared and phone suites green,
`npm test` 872.

## Next: phase 3 — live data, touch strip, follow the frontmost app

Branch off `feat/mobideck-desktop-app` once its PR is open. Reference (≈5.5k lines incl. tests):
`desktop-companion/src/live/**`, `strip/**`, `follow/**`, `keystate/hub.ts`, the `setStrip` /
follow edits of `profile-editor.ts` + `follow/editor.ts`, and the window's strip / follow / live
panels in `app/renderer`. Seams and the division of work: "Phase 3 — division of work" below.

1. **Key state hub** (`keystate/hub.ts`): `keyState` messages, toggles (`toggle` keys), the
   `FEATURE_DISABLED` answers replaced; port hub.test.ts and the toggle cases of server-v14.test.ts.
2. **Live keys** (`live/config.ts`, `service.ts`, `sources/*`, `meeting.ts`): a `LiveSource` port per
   reading (clock pure; battery, CPU, memory via OSHI; now playing, unread mail, meeting state via
   the reference's scripts as resources, argv only); a scheduler that only polls what a visible
   deck uses; port the service / config / meeting tests with fake sources.
3. **Touch strip + sliders** (`strip/config.ts`, `compose.ts`, `builtins.ts`, `levels.ts`,
   `sliders.ts`, `app-defaults.ts`): `strip` messages, `slide` → level setters (volume, brightness)
   behind a `LevelControl` port, the 30/s rate limit already in sessions; strip images through the
   phase-2 image resolver; port the strip tests and server-strip.test.ts.
4. **Follow the frontmost app** (`follow/*`, `strip/frontmost.ts`, `line-process.ts`): a
   `FrontmostApp` port (the reference's long-running helper over stdin/stdout first, JNA later),
   `showPage` hints, per-app strip defaults; port server-follow.test.ts and follow/*.test.ts.
5. **Editor UI**: setStrip and follow-app edits in `ProfileEdit` (+ tests ported from
   profile-editor.test.ts / follow/editor.test.ts), the window's Touch strip and Follow panels, live
   key choices in the picker (action-catalog-live.test.ts).
6. Exit: the Android and iOS phones show live keys updating, a working strip (slider moves the
   volume, dry run logs it), and switch page when the frontmost app changes; screenshots of the new
   panels; Electron-written decks with strips / follow rules round-trip unchanged.

## Phase 3 — division of work

Branch `feat/mobideck-desktop-p3`. FOUNDATION (done) added the seams below; four agents start from
that commit in parallel worktrees and merge back with `chore(mobideck): merge <branch>`.
Abbreviations: `S` = `desktop/server/src/main/kotlin/dev/youdroid/mobideck/desktop/server`,
`ST` = the same under `src/test`, `SF` = `desktop/server/src/testFixtures/.../server/fakes`,
`A` = `desktopApp/src/main/kotlin/dev/youdroid/mobideck/desktop/app`, `AT` = the same under
`src/test`, `TS` = `desktop-companion/src`.

### What FOUNDATION built

| Seam | File | Fake / stand-in |
|---|---|---|
| `KeyStateHub` (`set(List<KeyStateUpdate>)`, `clearAll()`, `snapshot(keyIds?)`, `snapshotMessages(keyIds?)` — first says `replace`, `imageBytes(hash)`, `subscribe(listener): AutoCloseable`, `close()`; `MAX_KEY_STATES_PER_MESSAGE` 128, `MAX_KEY_STATE_MESSAGES_PER_SECOND` 10, `MAX_KEY_STATE_TEXT` 24), `KeyStateUpdate(state: WireKeyState, imageBytes: ByteArray?)`, `KeyStateUpdate.clear(id)` | `S/keystate/KeyStateHub.kt` | `SF/LiveFakes.kt` `RecordingKeyStateHub` (uncoalesced, records `writes`) |
| Live readers: `LiveSourceId` (wire names), `CpuTimesReader` (sync), `MemoryReader`, `BatteryReader`, `NowPlayingReader` (`read`, `artwork`), `UnreadMailReader(app)`, `MeetingStateReader`; data `CpuTimes`, `MemoryReading`, `BatteryReading`, `NowPlaying`, `MeetingState`; bundle `LiveSources` (null reader = "Not available", `LiveSources.NONE`) | `S/live/LiveSources.kt` | `SF/LiveFakes.kt` `FakeLiveReaders` (settable answers, `readsOf(name)`) |
| `LiveKeyService` (`setProfile`, `hold(reason, active)`, `suspend pressToggle(key): PressOutcome`, `close`; `DEFAULT_INTERVAL_MS`, `TOGGLE_POLL_MS`, `TOGGLE_RECHECK_MS`, `HOLD_PHONES` / `HOLD_WINDOW`), scheduler edge `LiveTimer.schedule(delayMs, task): Cancellable` | `S/live/LiveKeyService.kt` | `NoLiveKeys` (main); `SF/LiveFakes.kt` `ManualLiveTimer` (`advanceBy(ms)`, never sleeps) |
| `LevelControl` (`sliders: List<SliderSpec>`, `start(onReading)`, `stop()`, `suspend apply(id, target, current): Double`), `SliderId`, `SliderSpec(id, step, relative, needsReading)`, `LevelsReading` | `S/strip/LevelControl.kt` | `NoLevelControl` (main); `SF/StripFakes.kt` `RecordingLevelControl` (dry run: `applied`, `emit`) |
| `FrontmostApp` (`start(onChange)`, `stop()`), `FrontmostAppInfo(name, bundleId, path, exe, pid)` | `S/follow/FrontmostApp.kt` | `SF/StripFakes.kt` `FakeFrontmostApp` (`bringToFront`, drops repeats) |
| `ProfileEdit.SetStrip(enabled?, escape?, functionKeys?, controls?)`, `SetFollowApp(pageId, match)`, `RemoveFollowApp(match)`, `SetFollowApps(enabled?, defaultPage?)` (`FollowApps.NO_DEFAULT` removes the default) | `S/editor/ProfileEdit.kt` | ported by STRIP-FOLLOW (profile-editor.ts `setStrip`, follow/editor.ts) |
| `CompanionEdges.liveSources` (default `NONE`), `.levelControl` (default `NoLevelControl`), `.frontmostApp` (default null) | `S/companion/DesktopCompanion.kt` | tests pass the fakes |
| Per-agent merge markers: `DeckSessions` constructor (`// -- AGENT --`), the `DeckSessions(...)` call in `DesktopCompanion.start`, and `// region AGENT` member regions at the end of `DesktopCompanion` | `S/session/DeckSessions.kt`, `S/companion/DesktopCompanion.kt` | — |

`ST/Phase3SeamsTest.kt` checks the fakes; an agent may move its part next to its own tests.

### KEYSTATE-LIVE agent (plan items 1, 2 and the live part of 5)

Key state hub (coalescing at 10/s, latest wins per key, 128 per message, `normaliseKeyState`
truncation / clamping, images held while referenced; port `TS/keystate/hub.test.ts`), `keyState`
snapshot after every layout to phones whose `hello.features` has `keyState` and live broadcasts
filtered to the layout's keys (server.ts `sendKeyStateSnapshot`, `wantsKeyState`), override images
served by `getImage`, toggle presses through `LiveKeyService.pressToggle` replacing the
`FEATURE_DISABLED` answer (port the toggle cases of `TS/server-v14.test.ts`); live keys: typed
`live` / `toggle` config and validation (live/config.ts), clock (pure, flips on the minute /
second), CPU / memory / battery via OSHI, now playing / unread mail / meeting state / builtin
toggles via the reference's scripts as constants or resources, argv only; the service polls only
what the active deck uses and only while held (`HOLD_PHONES` while a phone is connected); port
`TS/live/{config,service,sources,meeting,toggles}.test.ts` with `FakeLiveReaders` +
`ManualLiveTimer`; live key choices in the action picker (port `TS/action-catalog-live.test.ts`).

Owns: `S/keystate/**`, `S/live/**` (+ `src/main/resources/.../live/**`), `ST/keystate/**`,
`ST/live/**`, `SF/LiveFakes.kt`; `S/deck/KeyPresses.kt` (toggle route); in `S/deck/ProfileConfig.kt`
only the `toggle` / `live` validation calls (the typed config lives in `S/live/`);
`S/catalog/**` + `ST/catalog/**` for the live entries; `A/actions/**` + `AT/actions/**` for live
choices only. OSHI: add to `gradle/libs.versions.toml` (append) and `desktop/server/build.gradle.kts`.

### STRIP-FOLLOW agent (plan items 3, 4 and the strip / follow part of 5)

Touch strip: typed `touchStrip` config (strip/config.ts), compose / builtins / app defaults,
`strip` messages in the initial state (after the layout, before `profiles`) and on change,
`slide` → `LevelControl.apply` → `sliderValue` (dry run through `RecordingLevelControl` in tests;
the 30/s limiter already exists), strip key presses (`strip:` / `fn:` ids in `handlePress`), strip
images through the phase-2 image resolver; the real `LevelControl` (reference monitor JXA over a
long-running line process, setters as constant scripts with `MD_VALUE` / `MD_STEPS` env). Follow:
the real `FrontmostApp` (the reference's JXA loop as a long-running helper over stdout, port
`line-process.ts`), a frontmost hub (follow/shared-frontmost.ts), `showPage` hints (follow/service.ts),
per-app strip defaults. Edits: implement `SetStrip`, `SetFollowApp`, `RemoveFollowApp`,
`SetFollowApps` in `ProfileEdits` (port the cases of `TS/profile-editor.test.ts` and
`TS/follow/editor.test.ts`). Window: a **Touch strip** destination (preview + switches + controls)
and the **Follow** panel inside the deck editor (page-level, like `#follow-panel`). Port
`TS/strip/*.test.ts`, `TS/server-strip.test.ts`, `TS/server-follow.test.ts`, `TS/follow/*.test.ts`.

Owns: `S/strip/**`, `S/follow/**` (+ their resources), `ST/strip/**`, `ST/follow/**`,
`SF/StripFakes.kt`; `S/editor/ProfileEdits.kt` + `S/editor/ProfileEdit.kt` (phase-3 cases only),
`ST/editor/**` new test files; in `S/deck/ProfileConfig.kt` only the `touchStrip` / `followApps`
validation calls; `A/strip/**` (new), `AT/strip/**`, `A/editor/FollowPanel.kt` (+ its VM) and one
call site in `A/editor/DeckEditorScreen.kt`; `A/shell/AppDestination.kt` (append `Strip`), its own
`when` branch in `A/shell/AppShell.kt`, its own line in `A/shell/AppViewModels.kt`.

### REMOTE-INPUT agent

Trackpad and keyboard end to end on the Kotlin companion: `pointer` / `scroll` / `click` /
`typeText` / `typeKey` from the phone through `DeckSessions` to `InputInjector`, pointer speed,
pacing (30/s motion coalescing as the TS helper does) and the stuck-button release (10 s, and
`releaseAll` on close) with parity to `TS/remote-input/**`; enabling / disabling in Settings
re-advertises `pointer` / `keyboard` at once and an Accessibility-blocked helper flows to phones
and the window as the reference does. Port `TS/remote-input/*.test.ts` and the remote-input cases
of `TS/server-v14.test.ts`; an end-to-end test with the phone's client (`EndToEndTest` style).

Owns: `S/input/**`, `ST/input/**`, the remote-input parts of `S/session/DeckSessions.kt`
(`handleRemoteInput`, `inject`, its marker), `S/session/ClientMessageValidator.kt` (input
messages), `S/settings/StoreSettingsApi.kt` only for the input hook, `featuresFor` +
`applySettings` + its region in `S/companion/DesktopCompanion.kt`, `A/settings/**` (input section
only), `SF/EdgeFakes.kt` (`RecordingInputInjector`).

### SECURITY agent (release-blocking follow-ups, both companions)

- **D1**: global pairing backoff across connections (after repeated wrong codes / rotations, every
  `pair` is refused for a growing window) and browser `Origin` headers rejected on the WebSocket
  upgrade; in Kotlin (`S/pairing/PairingService.kt`, `S/DeckServer.kt`) **and** in Electron
  (`TS/pairing.ts`, `TS/server.ts`), tests in both, a PROTOCOL.md note.
- **D5**: WebSocket `pingPeriod` / `timeout` in `S/DeckServer.kt` after confirming OkHttp (Android)
  and Ktor Darwin (iOS) answer pings; a test with a client that stops answering.
- **D12**: one lock per profile.json shared by the editor (`ProfileEditorService`) and
  `DeckLibrary` (rename / duplicate).
- **D9**: "Open profile.json" in the deck editor and on its error banner (`DeckDocument.Unavailable`
  carries the path; a `Desktop.open` port on IO with a fake).
- **Android deep link**: why `mobideck://pair` opened the app without the pairing prompt in phase 2
  (`shared/app` deep-link handling, `PendingDeepLinkEffect`, `DeepLinkInbox`); reproduce in a unit
  test and fix without changing behaviour that works.

Owns: `S/pairing/PairingService.kt`, `S/DeckServer.kt`, `S/session/DeckSessions.kt` (`handlePair`
and its marker only), `S/editor/ProfileEditorService.kt`, `S/editor/DeckEditorApi.kt`,
`S/profiles/DeckLibrary.kt`, new `S/desktop/**` (open port), `ST/pairing/**`, `ST/editor/ProfileEditorServiceTest.kt`,
`SF/EditorFakes.kt`; `A/editor/DeckEditorScreen.kt` (error banner + toolbar button only),
`A/editor/DeckEditorViewModel.kt` (open intent only); `TS/pairing.ts`, `TS/server.ts` (upgrade /
pair only), their tests; `protocol/PROTOCOL.md` (pairing note); `shared/app/**` deep-link files,
`androidApp/**` only if the deep link needs it.

### Shared files (append-only, coordinate)

- `S/session/DeckSessions.kt`: constructor params only under your marker; each agent edits only its
  own handlers (`handleSlide` / strip ids → STRIP-FOLLOW; toggle press + keyState snapshot in
  `sendLayout` → KEYSTATE-LIVE; input → REMOTE-INPUT; `handlePair` → SECURITY). `sendInitialState`:
  STRIP-FOLLOW adds the strip line after `sendLayout`. `ClientMessageValidator.kt`: append only.
- `S/companion/DesktopCompanion.kt`: arguments under your marker in the `DeckSessions(...)` call,
  members in your region; don't reshape `start` / `stop` (one added line each is fine).
  `S/companion/SystemEdges.kt`: each agent adds only its own edge argument line.
- `desktopApp/.../CompanionFactory.kt`, `A/shell/AppViewModels.kt`, `A/shell/AppShell.kt`: your own
  line / branch only. `AT/screens/ScreensRenderTest.kt`: add tests, don't edit others'.
- `A/editor/DeckEditorScreen.kt`: STRIP-FOLLOW one call site for the Follow panel; SECURITY the
  error banner / open button; nobody else.
- `gradle/libs.versions.toml`, `desktop/server/build.gradle.kts`: append only.
- `ProfileEdit` signatures above are fixed; adding a member with a default is fine.
- This plan: each agent ticks its own line below.

### Phase 3 checklist

- [x] FOUNDATION: KeyStateHub, LiveSources / LiveKeyService / LiveTimer, LevelControl, FrontmostApp,
      phase-3 `ProfileEdit` signatures, fakes, `CompanionEdges` slots, merge markers
- [x] KEYSTATE-LIVE — hub, toggles, live keys (OSHI + reference JXA scripts), picker live entries; branch desktop-p3/keystate-live
- [x] STRIP-FOLLOW (desktop-p3/strip-follow): strip + sliders + per-app defaults, frontmost helper + hub + showPage, the four edits, Touch strip screen and Follow panel
- [x] REMOTE-INPUT: `InputInjector.setEnabled` (service.ts `setSettings`: queued input refused with
      "Remote input is turned off on the computer" once switched off, held buttons released, helper
      closed with a fresh restart budget), backend exceptions → "Remote input failed", start / apply
      hand settings.json to the injector, `DesktopCompanion.accessibilityBlocks` → the window re-checks
      the grant on each block (D14 for this trigger); tests: service.test.ts + server-v14 remote-input
      cases, `RemoteInputEndToEndTest` (phone client → sessions → real injector → fake helper child)
- [x] SECURITY: D1 global pairing pause (`PairingBackoff` / `pairPauseMs`: first burnt code free,
      then 30 s doubling to 15 min for every `pair`, cleared by a pairing or an hour without a wrong
      code; answered `TOO_MANY_ATTEMPTS` + 4005, so phones need no change) and browser `Origin` → 403
      on the upgrade, in Kotlin and Electron, PROTOCOL.md note; D5 ping 20 s / pong timeout 20 s
      (`DeckServerGuardsTest`: a raw peer that never pongs is closed, OkHttp and the Ktor client stay);
      D12 `DeckFileLocks` (one lock per deck file: editor save, `DeckLibrary` rename / delete); D9
      "Open profile.json" (toolbar + error banner, `DeckEditorApi.openDeckFile`, `FileOpener` port,
      `SystemFileOpener` = `open` / `explorer.exe` / `xdg-open`, fake `RecordingFileOpener`,
      `DeckDocument.Unavailable.path`). Android deep link: on Android 17 the local-network explainer
      replaced the pending "Pair with this computer?" prompt (cold start by `mobideck://pair` before
      the permission was granted); the prompt now comes first and Pair asks for the permission, then
      pairs (`PairAfterPermission`). `FileJsonDocumentStore.path` is public now (lock key + open).
      Not checked on a device: iOS answering server pings (NSURLSessionWebSocketTask does it itself;
      Ktor Darwin exposes no incoming control frames) — part of D16.
- [x] INTEGRATION (feat/mobideck-desktop-p3): the four branches merged; fixes: the strip message in
      `RemoteInputCompanionTest`, `SliderController` takes the first slide of a burst synchronously (a
      flaky `StripServerTest`), iOS-safe test names. Dev harness `:desktop:server:e2eHarness`
      (`src/test/.../dev/E2eHarness.kt`: dry run, frontmost app and deck edits from stdin). Checked on
      the Android 17 emulator and the iOS simulator against it: pairing link (cold and warm), live
      clock / CPU, built-in and custom toggles, strip volume slider (dry-run setter), follow the app,
      trackpad (dry-run pointer / click), 403 for a browser Origin, the pairing pause, iOS idle > 40 s.

- [x] REVIEW FIXES (two reviewers after integration; each behaviour fix has a test):
  - a start that fails (port taken, a throw) releases the live-key service and the strip / follow
    wiring it set up (`undoPartialStart`; `startStripFollow` never stacks wiring);
  - mute / mic toggles share one in-flight `get volume settings` (`SharedRead`, the reference's
    cached Promise) and a press drops a read already in flight, so the key never shows the pre-press
    state; `lastMicLevel` atomic;
  - remote input off vs. an event in flight: the switch is checked again under the helper's lock
    (`SendGate`), so no event is posted after "off" and no fresh helper starts (only a release still
    reaches a running helper);
  - broadcasts (`strip`, `sliderValue`, `showPage`, `layout`, `features`, `profiles`) wait for the
    phone's `welcome` + initial state (`Session.ready`, held and replayed in order), as Node's single
    thread gives the reference;
  - pairing pause UX: `pausedUntil` starts at 0 (no overflow), `PairingService.pausedUntilMillis` →
    `CompanionApi.pairingPausedUntil` → a countdown banner on Status with "New code"; "New code" at
    the computer (`startOver`) lifts the pause and the strikes (the reference has no such button; its
    `rotate` still keeps the pause); the phones' TOO_MANY_ATTEMPTS copy fits both cases ("Wait a
    moment, then enter the code your computer shows now"); PROTOCOL.md corrected;
  - Follow panel: 48 dp targets for the remove cross and the pills, suggestions are buttons, the
    page choices a `selectableGroup`; Follow and Strip view models never stay busy after an
    unexpected editor failure (error notice instead);
  - tests: the ping test is named for the JVM client only, `onLocalNetworkReady` twice = once.
  - Re-checked on the Android 17 emulator against the harness (7712, dry run): 15 wrong codes from a
    raw socket paused pairing (60 s); the phone, with the right code, showed the new copy; harness
    `newcode` lifted the pause and the phone paired at once; live clock / CPU, built-in and custom
    toggles, the strip volume slider (10 dry-run setter runs), follow (Calculator → page 3), the
    trackpad, then remote input off from settings.json: trackpad gone, helper exited, nothing
    respawned or posted; `Origin` → 403. iOS simulator reached "Pair with this computer?" from the
    link (tap not automatable here). Screenshots `build/desktop-p3-final-*.png`.
  - Deferred: D17–D21 below.

## Phase 3 status (2026-12-03): done

Exit criteria met: Android and iOS show live keys updating; built-in and custom toggles; a working
strip (the slider runs the dry-run volume setter); the phone switches page when the frontmost app
changes; remote input on / off follows settings.json live; Touch strip screen and Follow panel
rendered; Electron-written decks round-trip (ported tests). Security follow-ups D1, D5, D9, D12 done
in both companions where they apply. Gates: `:desktop:server:test` 665, `:desktopApp:test` 201,
shared and phone suites green, `npm test` 885.

## Next: phase 4 — clipboard history, snippets, v1.6 relay

Branch `feat/mobideck-desktop-p4` off `feat/mobideck-desktop-p3`. Reference:
`desktop-companion/src/clipboard/**`, `relay/**`, `snippets*`, the window's clipboard panel.

1. `RelayWire` moves from `:shared:core` to `:shared:protocol` (golden fixtures for MDX1 framing,
   checked by both the Kotlin test and `protocol-fixtures.test.ts`); phones keep compiling against it.
2. Clipboard history: a `Clipboard` port (AWT `Toolkit` on IO, polled like the reference; a fake),
   the history store in MOBIDECK_HOME (TS schema, unknown keys kept), the `clipboardHistory`
   settings switch; `pasteClip` through `ActionExecution` (closes D4).
3. v1.6 relay receiver / sender on the server (sessions: `relay*` messages, size limits, rate limits
   as the reference), file pickers through a `FilePicker` port.
4. Window: clipboard history and snippets screens (Deck design system), view models + tests,
   screenshots.
5. Exit: copy on the Mac → paste key on the phone works (dry run logs the paste); a file relays
   phone → computer and computer → computer through a phone (two harness instances on 7712 / 7713).

## Phase 4 — division of work

Branch `feat/mobideck-desktop-p4`. FOUNDATION (done) moved the relay wire format to
`:shared:protocol` and added the seams below; two agents start from that commit in parallel
worktrees and merge back with `chore(mobideck): merge <branch>`. Abbreviations as in phase 3:
`S` = `desktop/server/src/main/kotlin/dev/youdroid/mobideck/desktop/server`, `ST` = the same under
`src/test`, `SF` = `desktop/server/src/testFixtures/.../server/fakes`, `A` =
`desktopApp/src/main/kotlin/dev/youdroid/mobideck/desktop/app`, `AT` = the same under `src/test`,
`TS` = `desktop-companion/src`, `P` = `shared/protocol/src/commonMain/kotlin/dev/youdroid/mobideck/protocol`.

### What FOUNDATION built

| Seam | File | Fake / stand-in |
|---|---|---|
| Relay wire format (plan item 1): `RelayWire` (type names, `MESSAGE_TYPES`, `INBOUND_TYPES`, every wire.ts limit, reason codes + `knownReason`, `isTransferId` / `isServerId`, raw `parse` / `isRelayMessage` / `peers` / `clipRequest` / `cancel` / `forwardedOffer`); `RelayMessage` (`Peers`, `ClipRequest`, `XferOfferOut` (`to`) / `XferOfferIn` (`from`), `XferAccept`, `XferProgress`, `XferEnd`, `XferDone.Saved` / `.Failed`, `XferCancel`), `RelayCodec.decode(text \| type+JsonObject, RelayRole) : RelayParse (Ok / Invalid(reason, transferId?))`, `RelayCodec.encode` / `toJson`; `Mdx1.encode(id, index, offset, payload, from, length)`, `Mdx1.decode(frame) / decodeHeader(size, byteAt) : Mdx1Decode (Ok(Mdx1Header) / Invalid(reason, transferId?))`, `isRelayFrame` | `P/relay/*.kt` | fixtures `protocol/fixtures/{relay-to-computer,relay-to-phone,mdx1}` checked by `relay/RelayFixturesTest` (every target) and `TS/protocol-fixtures.test.ts`; wire.test.ts + codec.test.ts ported (`relay/RelayCodecTest`). The phone's router uses it (`RelayFrames.kt`); Android + iOS relay tests green |
| `Clipboard` (`pollIntervalMs`, `suspend poll(since, maxTextChars): ClipboardSnapshot`, `readText()`, `read(): ClipContent` (Text / Image(png) / Files / Empty / Unsupported), `write(content): ClipboardWrite` (Written / Unsupported / Failed)) — all suspend, implementations on IO | `S/clipboard/Clipboard.kt` | `NoClipboard` (main); `SF/ClipboardFakes.kt` `FakeClipboard` (`copy`, `copyImage`, `copyFiles`, `copyConcealed`, `withChangeCount`, `polls` / `reads` / `writes`, `failure`, `writeAnswer`) |
| `ClipboardHistoryStore : ClipboardHistoryView` (`state: StateFlow<ClipboardHistoryState(settings, items, problem)>`, `load()`, `saveSettings(ClipboardHistorySettings): SettingsResult`, `record(text)`, `clear()`; `item(i)` / `enabled` from the state), pure `ClipboardHistoryRules` (`MAX_CLIP_TEXT` 2000, `MAX_PREVIEW` 24, `isKeepable`, `add`, `preview`; history.test.ts helper cases ported) | `S/clipboard/ClipboardHistoryStore.kt` | `SF/ClipboardFakes.kt` `InMemoryClipboardHistoryStore` (same rules, `savedSettings`, `saveAnswer`, `current`) |
| `FilePicker` (`suspend pick(PickRequest): List<Path>?`), `DownloadsFolder` (`folder(RelaySettings)`, `freeBytes(path)`) + `defaultDownloadDir` + `SystemDownloadsFolder`, `Reveal` (`reveal(path): RevealResult`) + `revealCommand` + `SystemReveal` (`open -R` / `explorer.exe /select,` / `xdg-open`) | `S/files/FileEdges.kt` | `SF/RelayFakes.kt` `ScriptedFilePicker`, `TempDownloadsFolder`, `RecordingReveal` |
| `RelaySessions` (`available`, `attach` / `detach(PhoneRelayLink)`, `onMessage(link, RelayMessage)`, `onFrame(link, ByteArray)`, `suspend runAction(RelayAction, link?): RelayOutcome`, `close`), `PhoneRelayLink` (`deviceId`, `deviceName`, `send(RelayMessage)`, `sendFrame(ByteArray)`: false once closing), `RelayTarget.of(to)` (Other / Computer), `RelayAction.SendClipboard` / `SendFiles`, `RelayOutcome.Ok(message?, transferId?)` / `Failed(message, reason?)` | `S/relay/RelaySessions.kt` | `NoRelaySessions` (main); `SF/RelayFakes.kt` `RecordingRelaySessions` (`events`, `answer`), `RecordingPhoneRelayLink` (`sent`, `frames`, `open`) |
| `RelayApi` for the window (`peers`, `transfers: StateFlow<List<TransferView>>`, `receiveSettings`, `sendPaths(paths, to)`, `sendClipboard(to)`, `cancel(id)`, `reveal(id)`, `setReceiveSettings`), `PeerView`, `TransferView` (service.ts), `TransferState`, `TransferDirection` | `S/relay/RelayApi.kt` | `NoRelayApi` (main); `SF/RelayFakes.kt` `FakeRelayApi` |
| `CompanionEdges.clipboard` (default `NoClipboard`), `.filePicker`, `.downloads`, `.reveal` (default null); `AppServices.clipboardHistory` (null), `.relay` (`NoRelayApi`), `.filePicker` (null); rail destinations `Clipboard`, `Transfers` with placeholder screens `A/clipboard/ClipboardScreen.kt`, `A/relay/TransfersScreen.kt`; merge markers `// -- RELAY-ENDPOINT --` / `// -- CLIPBOARD --` in the `DeckSessions` constructor and the `DeckSessions(...)` call, `// region RELAY-ENDPOINT` / `// region CLIPBOARD` in `DesktopCompanion`, `// -- … (phase 4) --` in `A/shell/AppShell.kt` | — | `ST/Phase4SeamsTest.kt` checks the fakes and stand-ins |

Reference facts the agents must keep (TypeScript wins):
- Clipboard history **items are memory only** (history.ts): never written to disk, logs or the
  window; only the switch (`clipboardHistory.enabled` / `maxItems`, OFF by default) is in
  settings.json. The Electron window shows the switch and the snippet library, never items.
- Concealed / transient pasteboard items (1Password, nspasteboard.org markers) are never kept and
  their text is never read (os-reader.ts). AWT cannot see those types: history polling on macOS
  keeps the reference's JXA reader (`MAC_CLIPBOARD_JXA`, change count + concealed list, as a resource
  or constant, argv only); AWT `Toolkit` serves the relay's read / write (text, PNG, file lists).
  AWT in a headless JVM (`:desktop:server:run`) throws `HeadlessException`: answer `Unsupported`.
- Relay: computers never talk to each other; the receiver enforces the limits (2 GiB, 1000 files,
  paths, free space + 64 MiB, 16 MiB text / 64 MiB PNG clipboard); `.partial/<id>/<index>` then an
  atomic move, ` (2)` collisions, folders as `<from name> <YYYY-MM-DD HH.MM>/`, 10-minute resume
  window, 24 h partial cleanup at start — protocol/v1.6-plan.md "Desktop build notes".

### RELAY-ENDPOINT agent (plan item 3, the relay part of 4 and 5)

The v1.6 relay endpoint on the Kotlin server: a `RelaySessions` + `RelayApi` implementation ported
from `TS/relay/service.ts`, `receiver.ts` (offers, accept / decline `DISABLED`, `TOO_LARGE`,
`BAD_PATH`, `NO_SPACE`, chunks at offsets, below-held chunks skipped, gaps `ERROR`, resume offsets,
hashes, `xferDone`, temp files + atomic move into `DownloadsFolder`, name collisions, clipboard
transfers in memory and written through `Clipboard` after the hash), `sender.ts` (4 MiB window,
256 KiB chunks via `Mdx1.encode`, progress, pause / resume, `CANCELLED`), `paths.ts`, `collect.ts`
(folders, symlinks skipped, limits), `deps.ts` (a `RelayFs` port over java.nio, temp dirs in tests),
notifications as log lines (or a port). Sessions (server.ts): after `welcome` a session with
`relay` on both sides becomes a `PhoneRelayLink` (`attach`; `detach` on close / revoke / feature
change), relay text decoded with `RelayCodec.decode(type, data, RelayRole.Computer)` (BAD_MESSAGE
with its reason, FEATURE_DISABLED without a link, `clipRequest` on the press limiter), binary
frames: `MDX1` → `onFrame`, `FF D8` → camera (still dropped until phase 5), anything else dropped
silently; binary outgoing frames (`Outgoing.Binary`), Ktor `maxFrameSize` raised to
`RelayWire.MAX_RELAY_FRAME_BYTES` while text frames keep 64 KiB; `relay` advertised when an
endpoint exists; `sendClipboard` / `sendFiles` presses (`ok:true` "Choose what to send…" then the
picker). Window: the Transfers screen (peers, "Send files…" through `FilePicker`, "Send clipboard",
drag-and-drop if reasonable, transfers list with progress / cancel / "Show in Finder" through
`Reveal`, Receive switches + download folder) with view models over `RelayApi` (port
`app/relay-model.ts` + test), screenshots. `AwtFilePicker` in `A/files/` (FileDialog on the EDT,
`apple.awt.fileDialogForDirectories` for folders). Port `TS/relay/{collect,paths,receiver,sender,
service,e2e,settings-actions}.test.ts`, `TS/server-relay.test.ts`, `app/relay-model.test.ts`.
Exit check: a file relays phone → computer, and computer → computer through a phone (two harness
instances on 7712 / 7713, temp `MOBIDECK_HOME` and temp download folders).

Owns: `S/relay/**` (keep `RelaySessions.kt` / `RelayApi.kt` signatures; add members with defaults),
`S/files/**` (keep `FileEdges.kt` signatures), `ST/relay/**`, `ST/files/**`, `SF/RelayFakes.kt`;
in `S/session/DeckSessions.kt` the relay parts (`onBinary`, the `ParseResult.Relay` branch of
`onText`, link attach / detach, the relay press route in `handlePress`, `writeLoop` for binary,
its marker) and `S/session/SessionModels.kt` (`Outgoing.Binary`); `S/session/ClientMessageValidator.kt`
(relay decoding, append-only); `S/DeckServer.kt` (frame size only); in `S/companion/DesktopCompanion.kt`
its marker arguments, its region (`relay: RelayApi`), one line each in `start` / `stop`, the `relay`
line of `featuresFor`; its own lines in `S/companion/SystemEdges.kt` (`downloads`, `reveal`);
`ST/dev/E2eHarness.kt` (relay switches only); `A/relay/**`, `A/files/**`, `AT/relay/**`, its
`when` branch in `A/shell/AppShell.kt`, its line in `A/shell/AppViewModels.kt`, the `relay` /
`filePicker` lines in `A/CompanionFactory.kt`.

### CLIPBOARD agent (plan items 2 and the clipboard / snippets part of 4)

Clipboard: the AWT `Toolkit` adapter implementing `Clipboard` on `Dispatchers.IO` (text, PNG via
`ImageIO`, `javaFileListFlavor`, `Unsupported` when headless) plus the macOS JXA history poller
(os-reader.ts: `clipboardCommand`, `parseClipboardOutput`, concealed types, `MAC_POLL_MS`; Windows
`WINDOWS_CLIPBOARD_SCRIPT` built and tested, run in phase 7). The history: `ClipboardHistoryStore`
implementation (settings.json `clipboardHistory` through `loadSettings` / `saveSettings` under
`JsonDocumentStore.exclusively` with the companion's settings store — TS schema, unknown keys kept;
items in memory) and the polling service of history.ts (polls only while on and a phone is
connected, change-count / text dedupe, generation guard, `pasteClip` key previews through the
`KeyStateHub`, cleared when off; `pasteClipKeys`). `pasteClip` and `{clipboard}` through
`ActionExecution` (pass the store as `ClipboardHistoryView`, `readCurrent` = `Clipboard.readText`):
closes **D4**. Snippets: `ProfileEdit.SetSnippet(id?, name, text)` / `RemoveSnippet(id)` ported from
`TS/snippets/edit.ts` (validation from snippets/config.ts, `snippetUsage` refusing to delete a snippet
keys use, or as the reference does) + tests. Window: the Clipboard screen — the history switch +
max items (app/clipboard-model.ts) and the snippet library (list / add / edit / delete, placeholder
help, name ≤ 32, text ≤ 2000, max 100) as in `app/renderer/clipboard.ts`; view models + tests,
screenshots. Port `TS/clipboard/{history,os-reader}.test.ts`, `TS/snippets/{config,edit}.test.ts`
(the parts not ported yet), `app/clipboard-model.test.ts`, the pasteClip / `{clipboard}` cases of
`TS/server-v14.test.ts` / prepare tests. Exit check: copy on the Mac → the phone's paste key shows the
preview and pressing it logs the dry-run paste (harness on 7712, temp `MOBIDECK_HOME`).

Owns: `S/clipboard/**` (keep `Clipboard.kt` / `ClipboardHistoryStore.kt` signatures; add members with
defaults) + its resources, `ST/clipboard/**`, `SF/ClipboardFakes.kt`; `S/deck/KeyPresses.kt`
(`ActionExecution` preparation); `S/editor/ProfileEdit.kt` + `S/editor/ProfileEdits.kt` (append the
snippet cases only), new `ST/editor/` test files; in `S/companion/DesktopCompanion.kt` its marker
arguments, its region (`clipboardHistory: ClipboardHistoryStore`), the `execution = ActionExecution(…)`
line in `start` and the one in `newLiveKeys`, one line each in `start` / `stop`; its own line in
`S/companion/SystemEdges.kt` (`clipboard`); `A/clipboard/**`, `AT/clipboard/**`, its `when` branch
in `A/shell/AppShell.kt`, its line in `A/shell/AppViewModels.kt`, the `clipboardHistory` line in
`A/CompanionFactory.kt`. The relay reads / writes through the same `Clipboard`: keep `read` /
`write` working for RELAY-ENDPOINT (it tests with `FakeClipboard`).

### Shared files (append-only, coordinate)

- `S/session/DeckSessions.kt`: constructor parameters only under your marker (always with a
  default); each agent edits only its own handlers. `ClientMessageValidator.kt`: append only.
- `S/companion/DesktopCompanion.kt`: arguments under your marker, members in your region; don't
  reshape `start` / `stop` (one added line each). `CompanionEdges` slots are fixed (FOUNDATION).
  `S/companion/SystemEdges.kt`: your own edge lines only.
- `A/CompanionFactory.kt`, `A/shell/AppViewModels.kt`, `A/shell/AppShell.kt`: your own line / branch
  only. `A/shell/AppDestination.kt` and `A/AppServices.kt` are fixed (FOUNDATION).
  `AT/screens/ScreensRenderTest.kt`: add tests, don't edit others'.
- `:shared:protocol` `relay/` and `protocol/fixtures/relay-*`, `mdx1/`: changes go through
  PROTOCOL.md and both fixture suites (FOUNDATION's; ask before changing a signature).
- `gradle/libs.versions.toml`, `desktop/server/build.gradle.kts`, `desktopApp/build.gradle.kts`:
  append only.
- This plan: each agent ticks its own line below.

### Phase 4 checklist

- [x] FOUNDATION: `RelayWire` / `RelayMessage` / `RelayCodec` / `Mdx1` in `:shared:protocol` with
      golden fixtures (Kotlin + Node), phone router on it; ports `Clipboard`,
      `ClipboardHistoryStore`, `FilePicker`, `DownloadsFolder`, `Reveal`, `RelaySessions`,
      `RelayApi` + fakes; edge / app slots, destinations, merge markers
- [x] RELAY-ENDPOINT: relay endpoint (receiver, sender, sessions, limits, MDX1), Transfers screen, file picker. Notes: one long-lived `RelayEndpoint` per companion (open at start, close at stop; state on one serial dispatcher); `relay` always advertised (as server.ts); headless/dry-run files land in `<data folder>/downloads`; malformed relay messages are BAD_MESSAGE before the feature check (as protocol.ts); window sends via "Send files… / Send folder…" (no drag-and-drop yet); exit check covered by `RelayEndToEndTest` (two companions + FakeRouter over real sockets) rather than two live harness instances.
- [x] CLIPBOARD: AWT clipboard + JXA poller, history store + service, `pasteClip` (D4), snippet edits, Clipboard screen (`S/clipboard/**`, `S/snippets/**`, `A/clipboard/**`; also `ProfileEdit.AddClipboardPage`; exit check covered by `ST/clipboard/CompanionClipboardTest` with a fake clipboard over a real WebSocket)

- [x] INTEGRATION (feat/mobideck-desktop-p4): both branches merged; the relay and the clipboard
      history share the companion's one `Clipboard` edge; the e2e harness fakes every OS edge by
      default (no input helper, mDNS, live / level readers or image loader) and gained `history`,
      `clippage`, `snippet`, `mkfile`, `sha`, `downloads`; `java.awt.headless=true` for server tests
      and `e2eHarness`. Checked with two harnesses (7712 / 7713) and the Android emulator paired to
      both: clipboard A → B, a 2 MB file A → B (sha256 equal), cancel at 3 % of 500 MB (both sides
      Cancelled, `.partial` empty), history previews on the phone's Clipboard page, a pasteClip press
      as a dry run; iOS simulator: clipboard B → A. `docs/final-test-plan.md` lists what needs the
      user's Mac permissions.
- [x] REVIEW FIXES (two reviewers after integration; each behaviour fix has a test):
  - relay receivers pruned past the kept 50 are disposed (their work-queue coroutine ended); the
    clipboard buffer is zeroed and released when a transfer ends, not only zeroed
    (`RelayEndpointTest` checks the scope's live children after 70 transfers);
  - an `xferCancel` that arrives while an offer is still being checked is remembered: the offer is
    never accepted and nothing is created; a cancel during `begin()` no longer flips the receiver
    back to Receiving (it cleans up again and never accepts);
  - received files and folders claim their name atomically (`RelayFs.moveIfAbsent` /
    `createDirectory`, next number on conflict): two transfers finishing together get `photo.jpg`
    and `photo (2).jpg` / separate folders, and a verified file is never deleted by a lost race;
  - a re-offer while storage is still being prepared waits for `begin()`'s accept (with the offsets
    really held, to the new link) instead of an early "from 0";
  - `ProcessCaptureRunner` enforces its 5 s deadline on the whole run (stdout drained on a daemon
    thread, the helper killed at the deadline or past 64 KiB), so a stalled `osascript` cannot hang
    history polling or a `{clipboard}` press (tests with `sleep` / `yes`, no clipboard touched);
  - the relay's "Send clipboard" reads text first, then a picture (app/relay-electron.ts): copied
    Numbers / Pages / Word text no longer goes out as a rendered image; copied Finder files travel
    as their names, as in the reference;
  - no native clipboard reader (Linux): the history never polls (AWT can't see password-manager
    markers) and `{clipboard}` reads nothing, as the reference (`Clipboard.canPollHistory`);
  - snippet dialog: Tab / Shift+Tab leave the multi-line text field (`DeckTextField`, additive: phone
    fields are single-line and unchanged; iOS UI test), Cmd+Return / Ctrl+Enter saves, placeholder
    chips insert at the cursor (`DeckTextField` over `TextFieldValue`), the unavailable history
    switch is disabled rather than only faded.
  - Deferred: D22–D27 below.

## Phase 4 status (2026-12-03): done

Exit criteria met: a copy on the computer becomes a Clipboard-page key on the phone and a press
types it (dry run); the history switch and "keep the last n" live in settings.json (unknown keys
kept); snippets are edited in the window; the v1.6 relay sends the clipboard and files phone-routed
between two computers, with resume, cancel and never-overwrite, on Android and iOS; Clipboard and
Transfers screens rendered. Gates: `:desktop:server:test` 826, `:desktopApp:test` 235,
shared and phone suites green, `npm test` 915. Real-OS checks (JXA, AWT clipboard, FileDialog,
Downloads, Finder) wait for the user: `docs/final-test-plan.md`.

## Next: phase 5 — camera / OBS (v1.5 webcam)

Branch `feat/mobideck-desktop-p5` off `feat/mobideck-desktop-p4`. Reference:
`desktop-companion/src/camera/**` (`service.ts`, `relay-client.ts`, `relay-framing.ts`,
`mjpeg-server.ts`), the camera parts of `src/server.ts` (`camera` feature, `cameraStatus` /
`cameraDemand`, binary JPEG frames, `cameraFrameLimiter` / `cameraStatusLimiter`),
`app/webcam-model.ts` and the window's Webcam card; PROTOCOL.md "v1.5 camera". The seam file is
`S/camera/Camera.kt`.

1. Camera service (pure, on the serial pattern of the relay endpoint): sources (which phone streams,
   facing), the demand as the union of consumers (extension, Webcam window, MJPEG viewers;
   `LOCAL_CAMERA_DEMAND` 1280×720@30, the extension's format wins), `cameraDemand` to `camera`
   clients only when it changes, the status the window shows (no frame data). Port `service.test.ts`.
2. Loopback client to the Camera Extension on 127.0.0.1:7719 (the extension is the server; never
   listen there): relay framing (`relay-framing.ts`, golden test vectors shared with Node), back-off
   1 s → 10 s forever, frames forwarded byte for byte and dropped when the socket is backed up. A
   `CameraExtensionLink` port; tests run against an in-process fake extension
   (`src/testing/fake-camera-extension.ts` ported), never the real one.
3. MJPEG server on 127.0.0.1:7720 (dev: another port): `GET /webcam.mjpg` multipart, `GET /webcam`
   page, 403 for a non-loopback Host, at most 4 viewers (503), drop-not-queue, a placeholder JPEG
   about once a second while stale. Port `mjpeg-server.test.ts`.
4. Sessions: the `camera` server feature on macOS, `cameraStatus` and binary frames accepted only
   when advertised, the reference's rate limits; binary frames must not collide with the relay's
   MDX1 frames (dispatch as server.ts does). Port `server-camera.test.ts`.
5. Window: the Webcam card on Status (pill, rows from `webcam-model.ts`, view model + tests) and a
   "MobiDeck Webcam" window for OBS Window Capture (Compose `Window`, shows the latest JPEG,
   letterboxed; counts as demand while open). Screenshots via the harness (the card and the window
   content rendered headless; never open a real window in agent runs).
6. Exit: a phone in Webcam mode streams to a harness (fake extension on a dev port, MJPEG on a dev
   port): `curl` of `/webcam.mjpg` gets JPEG parts; the fake extension receives frames and its demand
   reaches the phone. Never touch the Mac's camera; the real Camera Extension (system extension
   approval) goes to `docs/final-test-plan.md`.

## Phase 5 — division of work

Branch `feat/mobideck-desktop-p5`. FOUNDATION (done) added the seams below; three agents start from
that commit in parallel worktrees and merge back with `chore(mobideck): merge <branch>`.
Abbreviations as in phase 4 (`S`, `ST`, `SF`, `A`, `AT`, `TS` = `desktop-companion/src`,
`APP` = `desktop-companion/app`).

### What FOUNDATION built

| Seam | File | Fake / stand-in |
|---|---|---|
| Data: `CameraDemand(want, width, height, fps)` (`NONE` = 1280×720@30 off, `LOCAL` = the same on = `LOCAL_CAMERA_DEMAND`, `toMessage()` → `ServerMessage.CameraDemandDto`), `CameraFacing` (`Front` / `Back`, `fromWire`), `CameraSource(deviceName, facing)`, `LocalCameraConsumer` (`Window`, `Viewer`), `CameraStatus` (service.ts, defaults = idle), `LatestFrame(jpeg, at)`, `CameraLimits` (`MAX_CAMERA_FRAME_BYTES` 1 MiB, `MAX_CAMERA_FPS` 30, `MAX_BINARY_FRAME_BYTES` 2 MiB, `MAX_CAMERA_STATUS_PER_SECOND` 10, `FRAME_ERROR_INTERVAL_MS` 1000, `isJpeg(frame)` = FF D8), `CameraPorts(extension = 7719, mjpeg = 7720)` + `fromEnv` (`MOBIDECK_CAMERA_PORT`, `MOBIDECK_WEBCAM_HTTP_PORT`, parsed as the reference), `CameraRelease` (`release()`, idempotent) | `S/camera/Camera.kt` | — |
| `CameraFeed` (`subscribeFrames(listener: (ByteArray) -> Unit): CameraRelease`, `latestFrame(): LatestFrame?`, `addLocalConsumer(kind): CameraRelease`); `CameraService : CameraFeed` (`demand: StateFlow<CameraDemand>` — changes only when the union changes, `status: StateFlow<CameraStatus>`, `streamStarted(source)`, `streamStopped()`, `frame(jpeg): Boolean`, `setStreamUrl(url?)`, `close()`; thread-safe, non-blocking) | `S/camera/Camera.kt` | `SF/CameraFakes.kt` `FakeCameraFeed` (`emit`, `stop`, `consumers(kind)`, `latest`) |
| `CameraExtensionLink` (`state: StateFlow<ExtensionLinkState(connected, demand)>`, `setSource(name?)`, `sendFrame(jpeg): Boolean` never blocks, `start()`, `close()`) | `S/camera/Camera.kt` | `NoCameraExtensionLink` (main); `FakeCameraExtensionLink` (`connect`, `disconnect`, `demand(d)`, `accepting`, `sources`, `sentFrames`, `started`, `closed`) |
| `MjpegServer` (`port`, `pageUrl`, `streamUrl`, `viewers()`, `droppedFrames()`, `suspend close()`), `fun interface MjpegServerStarter { suspend fun start(feed: CameraFeed, port: Int): MjpegServer }` (throws when the port is taken) | `S/camera/Camera.kt` | — |
| `CameraEdges(ports, extensionLink: (port) -> CameraExtensionLink, mjpeg: MjpegServerStarter?)` in `CompanionEdges.camera` (default null = no `camera` feature) | `S/camera/Camera.kt`, `S/companion/DesktopCompanion.kt` | `CameraEdges()` = dev stand-ins (no link, no stream) |
| `WebcamApi` for the window (`status: StateFlow<CameraStatus?>` — null = no card, `setWindowOpen(open)`, `subscribeFrames`, `latestFrame`); `DesktopCompanion.webcam` (region `CAMERA-CORE`, `NoWebcamApi` for now); `AppServices.webcam` + `AppServices.copyText` (wired in `A/CompanionFactory.kt` to `companion.webcam` and the edge clipboard) | `S/camera/Camera.kt`, `A/AppServices.kt` | `NoWebcamApi` (main); `FakeWebcamApi(status)` (a `FakeCameraFeed` too; `windowCalls`, `windowOpen`) |
| Extension-link framing (relay-framing.ts): `CameraRelayFrameType` (`JPEG` 0x01, `CONTROL` 0x02, `DEMAND` 0x10), `CameraRelayFraming` (`HEADER_BYTES`, `MAX_PAYLOAD_BYTES` 2 MiB, `PROTOCOL_VERSION`, `header(type, n)`, `encode`, `encodeControl(JsonObject)`, `hello()`, `source(name?)`, `parseDemand(payload, defaults): CameraDemand?`), `CameraRelayDecoder(max).push(chunk, offset, length): List<CameraRelayFrame>` (throws `CameraRelayFramingException` on an oversized header) | `S/camera/CameraRelayFraming.kt` | golden vectors `protocol/fixtures/camera-relay/` checked by `ST/camera/CameraRelayFramingTest.kt` (relay-framing.test.ts ported) and `TS/camera/relay-framing-fixtures.test.ts` |
| `FakeCameraExtension` (fake-camera-extension.ts over real loopback TCP: `listen(port = 0)`, `port`, `frames`, `controls()`, `jpegs()`, `sendDemand(json)`, `sendRaw`, `dropConnections()`, `connections`, `connected`, `suspend until(timeoutMs) { … }`, `close()`) | `SF/CameraFakes.kt` | `ST/Phase5SeamsTest.kt` checks every fake and stand-in |
| Harness: `--camera-port <n>` (default 7721), `--webcam-port <n>` (default 7722), `--fake-extension` (in-process `FakeCameraExtension` on the camera port); stdin `ext`, `extdemand <json>`, `extdrop`, `webcam`; 7710 / 7719 / 7720 refused (`HarnessCameraFlags`) | `ST/dev/E2eHarness.kt` | the harness passes `CameraEdges(ports = flags)` until CAMERA-IO swaps in the real edges |
| Merge markers: `// -- CAMERA-CORE --` in the `DeckSessions` constructor and in the `DeckSessions(...)` call, `// region CAMERA-CORE` in `DesktopCompanion` | — | — |

Reference facts the agents must keep (TypeScript wins):
- **Only one phone streams.** The latest `cameraStatus streaming:true` wins; every other `camera`
  phone is told `want: false` (server.ts `sendCameraDemand`); a per-session last-sent demand means
  unchanged demands are never re-sent. A stopping / closing / revoked streamer → `streamStopped` and
  a broadcast.
- Frames are accepted only from the streamer, while `camera` is advertised and the demand wants
  video; > 1 MiB → `BAD_MESSAGE` at most once a second (connection stays open); over 30 fps dropped
  silently (`cameraFrameLimiter`); `cameraStatus` over 10/s dropped quietly (`cameraStatusLimiter`).
- The extension gets frames only while **its own** demand says `want`; local consumers alone never
  forward to it. Disconnected = `want: false`. The link never listens on 7719; tests never connect to
  7719 / 7720 (ephemeral or dev ports only) and never touch the Mac's camera.
- MJPEG: binds 127.0.0.1 only, 403 for a non-loopback `Host`, ≤ 4 viewers (503), a viewer that
  can't keep up loses frames (nothing queued past ~1 MiB), each viewer is local demand, placeholder
  JPEG about once a second while no fresh frame (stale after 1.5 s). The placeholder is
  `desktop-companion/assets/webcam-placeholder.jpg`, bundled by `processResources` (never copied by hand).
- `camera` is advertised on macOS only (companion.ts passes `camera` only on darwin); a taken 7720
  only logs a warning and turns the OBS route off.

### CAMERA-CORE agent (plan items 1 and 4)

The pure camera service and the session side. `DefaultCameraService` implementing `CameraService`
over a `CameraExtensionLink` and a `Clock` (service.ts: `unionDemand`, local consumer counts, the
extension's format wins, demand emitted only on change, status for the window with fps refreshed
about once a second, `latestFrame` only while streaming, `setSource` to the link on start / stop,
`close` closes the link); `CompanionWebcam` implementing `WebcamApi` over the companion's service
(null status while stopped / no camera, `setWindowOpen` = one `Window` consumer held while open,
as companion.ts `setWebcamWindowOpen`). Sessions (server.ts): the `camera` feature (macOS, i.e.
`edges.camera != null`) in `featuresFor`, `cameraStatus` handling (`ClientMessage.CameraStatus`
branch: limiter, `FEATURE_DISABLED` without the feature as the validator already maps), the
streamer rules above, `cameraDemand` after the layout / strip / deck list on welcome and on every
change, binary dispatch in `onBinary` (`Mdx1.isRelayFrame` → relay as today, `CameraLimits.isJpeg`
→ camera, anything else dropped; the relay path must not change), per-session limiter / error-time /
last-demand fields. Companion: one service per server run built from `edges.camera` (link
`extensionLink(ports.extension)`, started once the server is up; MJPEG via `mjpeg?.start(service,
ports.mjpeg)`, failure → warn, `setStreamUrl(pageUrl)`), closed in `stop`. Port `TS/camera/service.test.ts`
→ `ST/camera/CameraServiceTest.kt`, `TS/server-camera.test.ts` → `ST/camera/ServerCameraTest.kt`
(real WebSocket + `FakeCameraExtensionLink`), plus a `CompanionWebcam` test.

Owns: `S/camera/DefaultCameraService.kt`, `S/camera/CompanionWebcam.kt` (new; any other new
`S/camera/Camera*Service*.kt`), `ST/camera/CameraServiceTest.kt`, `ST/camera/ServerCameraTest.kt`,
`ST/camera/CompanionWebcamTest.kt`; in `S/session/DeckSessions.kt` the camera parts (`onBinary`'s
JPEG branch, the `ClientMessage.CameraStatus` branch, the camera demand after welcome, session
close / revoke cleanup of the streamer, its marker) and `S/session/SessionModels.kt` (camera fields
on `Session`, append-only); `S/session/ClientMessageValidator.kt` (append-only, if needed);
`S/DeckServer.kt` (frame size only, if needed: relay already lifts it above 2 MiB); in
`S/companion/DesktopCompanion.kt` its marker arguments, its region (`webcam`, the service), one
line each in `start` / `stop`, the `camera` line of `featuresFor` (before `relay`, as
`defaultFeatures`).

### CAMERA-IO agent (plan items 2 and 3)

The two loopback sockets. `SocketCameraExtensionLink` implementing `CameraExtensionLink`
(relay-client.ts): client only to `127.0.0.1:<port>`, hello + source on every connect,
`reconnectDelayMs` 1 s → 10 s forever with an injectable delay / clock (virtual time in tests),
`CameraRelayDecoder` on the read side (oversized → close + reconnect; unknown types ignored;
malformed demand → warn), demand through `parseDemand(…, CameraDemand.NONE)`, `sendFrame` writes
header + JPEG byte for byte and returns false when > `MAX_QUEUED_RELAY_BYTES` (2 MiB) is pending
(never blocks the caller: a writer coroutine / bounded queue), I/O on `Dispatchers.IO`, `close`
idempotent. The MJPEG server implementing `MjpegServer` + `MjpegServerStarter` (mjpeg-server.ts):
Ktor CIO (or a plain socket server) on 127.0.0.1, `GET /webcam.mjpg` multipart
(`multipart/x-mixed-replace; boundary=mobideckframe`), `GET /webcam` page + CSP (`webcamPageHtml`),
`isLoopbackHost`, 403 / 404 / 405 / 503 as the reference, ≤ 4 viewers, drop-not-queue per viewer
(~1 MiB), each viewer a `Viewer` local consumer, placeholder about once a second while stale
(injectable ticker), the placeholder resource bundled from `desktop-companion/assets`. Edges:
`systemCameraEdges(platform, logger, ports = CameraPorts.fromEnv()): CameraEdges?` (null off macOS)
used by `systemEdges`; the harness keeps its dev ports and gets the real link + stream. Port
`TS/camera/relay-client.test.ts` → `ST/camera/CameraExtensionLinkTest.kt` (only against
`FakeCameraExtension` on ephemeral ports) and `TS/camera/mjpeg-server.test.ts` →
`ST/camera/MjpegServerTest.kt` (over `FakeCameraFeed`, ephemeral ports).

Owns: `S/camera/SocketCameraExtensionLink.kt`, `S/camera/MjpegServer*.kt` (implementation files;
the port stays in `Camera.kt`), `S/camera/SystemCamera.kt` (new), `ST/camera/CameraExtensionLinkTest.kt`,
`ST/camera/MjpegServerTest.kt`; its own line in `S/companion/SystemEdges.kt` (`camera = …`); the
`camera = …` line of `ST/dev/E2eHarness.kt`; `desktop/server/build.gradle.kts` (append the
placeholder resource; dependencies append-only).

### WEBCAM-UI agent (plan item 5)

The window. `A/webcam/WebcamModel.kt` = `APP/webcam-model.ts` ported (`webcamView(status)`: pill,
tone, rows, `streamUrl`, `windowOpen`; null = no card) + `AT/webcam/WebcamModelTest.kt` (port
`APP/webcam-model.test.ts`); `WebcamViewModel` (`StateFlow<WebcamUiState>` over
`WebcamApi.status`, intents `OpenWindow` / `WindowClosed` / `CopyUrl` → `AppServices.copyText`,
copy feedback) + test with `FakeWebcamApi`; the Webcam card on the Status screen (Deck design
system, Material-free, the reference card's layout: pill, rows, "Open Webcam window", the stream URL
with "Copy"); the "MobiDeck Webcam" window: `WebcamWindowContent` (latest JPEG decoded off the UI
thread — `Dispatchers.Default`, skip frames while a decode runs — letterboxed on black, a calm
"Waiting for the phone…" state) and `WebcamWindow` (the Compose `Window`, title "MobiDeck Webcam",
calls `setWindowOpen(true/false)` through the view model; never opened in tests). Screenshots via
`Screenshots.render`: the card in each state (no card, extension off, idle, waiting, streaming) and
the window content (waiting, a frame letterboxed) → `desktopApp/build/screens/*.png`.

Owns: `A/webcam/**`, `AT/webcam/**`; in `A/status/StatusScreen.kt` the card's call site only (and
`StatusViewModel` untouched unless a one-line hook is needed); its line in `A/shell/AppViewModels.kt`;
the Webcam window host lines in `A/Main.kt`; new tests appended to `AT/screens/ScreensRenderTest.kt`.
Desktop-only design-system additions stay additive (phone visuals unchanged).

### Shared files (append-only, coordinate)

- `S/camera/Camera.kt` and `S/camera/CameraRelayFraming.kt` are FOUNDATION's: add members with
  defaults only; a signature change needs the other two agents' agreement.
- `SF/CameraFakes.kt`: append your own fakes at the end under a `// ---- <AGENT> ----` header.
- `S/session/DeckSessions.kt`, `S/companion/DesktopCompanion.kt`: CAMERA-CORE only (markers above).
  `S/companion/SystemEdges.kt`: CAMERA-IO's one line. `A/AppServices.kt`, `A/CompanionFactory.kt`:
  fixed (FOUNDATION).
- `protocol/fixtures/camera-relay/`: changes go through PROTOCOL.md and both suites.
- `gradle/libs.versions.toml`, `desktop/server/build.gradle.kts`, `desktopApp/build.gradle.kts`:
  append only.
- This plan: each agent ticks its own line below.

### Phase 5 checklist

- [x] FOUNDATION: camera data + ports (`CameraService`, `CameraFeed`, `CameraExtensionLink`,
      `MjpegServer` / `MjpegServerStarter`, `CameraEdges`, `WebcamApi`), extension-link framing with
      golden vectors (Kotlin + Node), `FakeCameraExtension` / `FakeCameraExtensionLink` /
      `FakeCameraFeed` / `FakeWebcamApi`, harness camera flags, edge / app slots, merge markers
- [x] CAMERA-CORE: camera service, `WebcamApi`, sessions (`camera` feature, `cameraStatus`,
      `cameraDemand`, JPEG frames, limiters, binary dispatch next to MDX1). `DefaultCameraService`
      (service.ts; `status.fps` is the rate as of its last ~1/s refresh), `CompanionWebcam` (survives
      restarts: an open window is re-registered as demand on the next run), `DeckSessions(camera =, cameraScope =)`
      (Ktor frame cap 2 MiB with the camera), one camera run per server run in `DesktopCompanion`
      (`startCamera` after the server is up, `stopCamera` in stop; a failed MJPEG start only warns).
      Tests: `CameraServiceTest` (10), `ServerCameraTest` (14, real WebSocket + `FakeCameraExtensionLink`),
      `CompanionWebcamTest` (7, incl. the companion wiring)
- [x] CAMERA-IO: extension link (back-off, framing, drop when backed up), MJPEG server, system edges
      (`SocketCameraExtensionLink` + `ReconnectTimer`, `LoopbackMjpegServer` / `LoopbackMjpegServerStarter`
      + `MjpegTicker`, `MjpegServerHttp.kt`, `systemCameraEdges`, placeholder via `processResources`;
      `CameraExtensionLinkTest` 11, `MjpegServerTest` 16, `SystemCameraTest` 4; harness gets the real edges)
- [x] WEBCAM-UI: Webcam card + view model, "MobiDeck Webcam" window content, screenshots
      (`A/webcam/`: `webcamView` = webcam-model.ts + its tests, `WebcamViewModel` (intents `OpenWindow` /
      `WindowClosed` / `CopyUrl` / `ToggleHowTo`; re-sends `setWindowOpen(true)` when the camera comes
      back while the window is open, as main.ts), `WebcamFrames` (Skia decode on `Dispatchers.Default`,
      newest-frame-only), `WebcamCard` via a `webcam` slot on `StatusScreen`, `WebcamWindow` hosted in
      `Main.kt`; additive `DeckColors.video` (true black). Deliberate difference: "Open webcam window" is
      enabled without the MJPEG stream, because the Compose window draws the frames itself)
- [x] INTEGRATION: merge, then the exit check (item 6) with the harness on dev ports
      (`--fake-extension --camera-port 7721 --webcam-port 7722`): `curl` of `/webcam.mjpg` gets
      JPEG parts, the fake extension receives frames, its demand reaches the phone; the real Camera
      Extension and OBS go to `docs/final-test-plan.md`. Done 2026-12-03 with the harness on
      7743 / 7741 / 7742: Android emulator paired by the `mobideck://pair` link, streamed ~28 fps,
      141 JPEG parts in 5 s of `/webcam.mjpg`, 1261 frames at the fake extension, an `extdemand`
      of 640×360@15 re-configured the phone's camera (frames ~202×359, 14 fps); after Stop the stream
      sends the bundled placeholder byte for byte; `Host: evil.example` → 403, a 5th viewer → 503.
      iOS simulator paired and opened Webcam mode (no camera) without a crash. Integration fixes:
      `LoopbackMjpegServer.close` iterated a copy-on-write set through `toList()` (throws when a
      viewer leaves mid-copy), `FakeCameraExtension` copied its synchronized socket set without its lock.
      Follow-up D28: a phone opening a `mobideck://pair` link whose code was already used (the code
      rotates after each pairing) says "Couldn't reach …" instead of "wrong / expired code".

- [x] REVIEW FIXES (two reviews, 2026-12-03): the MJPEG server has a total 10 s request-head
      deadline, at most 8 connections waiting for their head and its own bounded slice of the IO
      pool; a connection accepted while `close()` runs is closed too (register-then-check), and no
      viewer is admitted after close; the stream answers 403 to browser requests from another site
      (`Sec-Fetch-Site` cross-site / same-site, a foreign `Origin`), so a web page can't hold viewer
      slots or switch the phone's camera on. `DeckSessions` calls `streamStarted` / `streamStopped`
      under `cameraLock` (the card and the extension always name the phone whose frames are
      accepted; a revoked phone never becomes the streamer). A start that fails on a taken port
      closes its sessions' camera-demand watcher and its camera service / link. The extension
      link's decoder drops back to 64 KiB after a large payload. Window: JPEGs decode into two
      reused native bitmaps (`ReusingJpegDecoder`, the Skia `Image` closed at once) instead of
      ~3.7 MB of GC-only native memory per frame; a frame older than 1.5 s is dropped (the window
      waits again instead of freezing, as the reference's page shows its placeholder) and a stale
      `latestFrame` is not shown on open; `clear()` can no longer lose to a decode in flight; the
      "Use in Zoom/Meet with OBS" disclosure announces Expanded / Collapsed and its chevron points
      down while open (additive `DeckIcons.ChevronDown`). New tests for each (drip deadline,
      pending-head cap, cross-site 403, close racing accepts, a tight drop-not-queue bound, two
      phones racing `cameraStatus`, failed-start cleanup, decoder shrink, staleness, clear vs.
      decode, bitmap reuse). Deferred: D30–D32. Also fixed while verifying: `CollectFilesTest`
      cleaned up with `File.deleteRecursively`, which follows its `link-to-etc` fixture into /etc
      (it hung there for 20 min; nothing under /etc is user-writable, so nothing was deleted) — now a
      no-follow `Files.walk` delete (D33); `DesktopCompanion.start` sets the pairing code before it
      returns (a flaky `DesktopCompanionTest` read it before the collector ran). Re-check on the
      Android emulator against the harness (7743 / 7741 / 7742, all OS edges faked): pairing link,
      streaming, 50 JPEG parts in 5 s of `/webcam.mjpg`, 640×360@15 demand (frames 202×359), Stop →
      placeholder byte for byte, `Host: evil.example` / `Sec-Fetch-Site: cross-site` / a foreign
      `Origin` → 403, the 5th viewer → 503, a 9th waiting connection closed, a dripping client
      dropped at 10.0 s (`build/desktop-p5-final-*`).

## Phase 5 status (2026-12-03): done

Exit criteria met: a phone in Webcam mode streams to the harness (fake extension and MJPEG server
on dev ports): `/webcam.mjpg` serves its JPEGs, the fake extension receives them and its demand
reaches the phone (Android emulator; the iOS simulator has no camera and only opens Webcam mode).
Gates: `:desktop:server:test` 910, `:desktopApp:test` 284, shared and phone suites green, `npm test` 933. The real Camera Extension, OBS, the window on screen and a real phone camera
wait for the user: `docs/final-test-plan.md` (D29).

## Next: phase 6 — packaging (beta side by side, then the switch)

Branch `feat/mobideck-desktop-p6` off `feat/mobideck-desktop-p5`. Reference:
`desktop-companion/electron-builder*`, `desktop-companion/build/**` (entitlements, the Camera
Extension embedding and its install flow), `desktop-companion/src/login-item*`.

1. jpackage DMG of `:desktopApp` (bundle id `dev.youdroid.mobideck.companion.beta` first — see the
   FOUNDATION decision below — so it runs next to
   the shipping Electron app on dev ports), JVM args `--enable-native-access=ALL-UNNAMED` (D20) and
   an `-Xmx` sized for a 64 MiB relay transfer (D26) plus the webcam window.
2. Hardened runtime + entitlements (network client/server, camera usage strings for the extension
   host, Apple Events for the JXA readers), codesign of the bundled JRE and native libs, notarization
   and stapling in a script (the user's Developer ID: needs the user).
3. Camera Extension embedding: the system extension inside the bundle, activation request from the
   app, the "approve in System Settings" flow and its status on the Webcam card.
4. Start at login from the bundle (LaunchAgent / `SMAppService`), tray-only start.
5. Beta checks from `final-test-plan.md` on the user's Mac, then the switch: port 7710 and the real
   bundle id, the Electron app retired from the release channel (code stays until phase 7).

## Phase 6 — division of work

Branch `feat/mobideck-desktop-p6`. FOUNDATION (done) added the seams below; three agents start from
that commit in parallel worktrees and merge back with `chore(mobideck): merge <branch>`.
Abbreviations as before (`S`, `ST`, `SF` = `desktop/server/src/{main,test,testFixtures}/kotlin/dev/youdroid/mobideck/desktop/server`,
`A`, `AT` = `desktopApp/src/{main,test}/kotlin/dev/youdroid/mobideck/desktop/app`, `TS` = `desktop-companion/src`,
`APP` = `desktop-companion/app`, `PK` = `desktopApp/packaging/macos`).

### What FOUNDATION built

| Seam | File | Fake / stand-in |
|---|---|---|
| `ReleaseChannel` (`Beta` = "MobiDeck Beta" / `dev.youdroid.mobideck.companion.beta` / 7711, `Stable` = "MobiDeck" / `dev.youdroid.mobideck.companion` / 7710; `id`, `appName`, `bundleId`, `defaultPort`, `loginItemLabel` = `<bundleId>.login`, `fromId`, `DEFAULT` = Beta); `ServerConfig.PROTOCOL_PORT` = 7710 | `S/ReleaseChannel.kt`, `S/ServerConfig.kt` | — |
| Build-time channel: Gradle `-Pmobideck.channel=beta\|stable` (default beta; anything else fails the build), `-Pmobideck.version` (default 1.0.0) → `packageName`, `bundleID`, `packageVersion` and the generated `build-info.properties` (`generateBuildInfo`, on the main resources) → `BuildInfo(channel, version)` (`load()`, `parse`, `DEV`) | `desktopApp/build.gradle.kts`, `A/BuildInfo.kt` | `BuildInfo.DEV`; `AT/BuildInfoTest` checks the Gradle copy of the channel values against `ReleaseChannel` |
| Bundle ID decision: the plan said `dev.youdroid.mobideck.beta`; the build file already had `dev.youdroid.mobideck.companion.beta` and the beta LaunchAgent label (`dev.youdroid.mobideck.companion.beta.login`) derives from it, so **`dev.youdroid.mobideck.companion.beta` stays** (= stable ID + `.beta`) | — | — |
| Launch modes: `AppLaunch.parse(args, channel, env)` → `Windowed(options, trayOnly)` / `Headless(CliCommand)`; `--headless start [--port N] [--dry-run]` runs the companion with no window, tray or AWT (`java.awt.headless` set first); `--at-login` = tray only (`Main.kt` starts with the window hidden); `AppLaunchOptions.from(defaultPort = channel.defaultPort, env)` (`MOBIDECK_PORT` still wins) | `A/AppLaunch.kt`, `A/Main.kt`, `A/CompanionFactory.kt` | `AT/AppLaunchTest` |
| Server CLI reuse: `runHeadless(command, program)`, `printUsage(command, program, usage)`, `usage(program, defaultPort)`, `parseCli(args, defaultPort = DEV_PORT)` | `S/Main.kt` | `ST/Phase6SeamsTest` |
| `LoginItem.status(): LoginItemStatus` (default from `isEnabled()`), `LoginItemStatus` (`Enabled`, `Disabled`, `RequiresApproval` = SMAppService `.requiresApproval`, `Unavailable(reason)`); the stand-ins answer `Unavailable` | `S/settings/SettingsApi.kt`, `S/settings/LaunchAgentLoginItem.kt` | `SF/SettingsFakes.kt` `FakeLoginItem(on, approvalNeeded, unavailable, failure)` + `changes` |
| `SystemExtensionActivator` (`status: StateFlow<SystemExtensionStatus>`, `suspend refresh()`, `suspend activate()`, `suspend openApprovalSettings()`), `SystemExtensionStatus` (`Unsupported(reason)`, `Unknown`, `NotInstalled`, `Activating`, `NeedsApproval`, `Active`, `RestartRequired`, `Failed(message)`) | `S/camera/SystemExtension.kt` | `NoSystemExtensionActivator()` (main: Unsupported); `SF/PackagingFakes.kt` `FakeSystemExtensionActivator(initial, afterActivate)` (`approve()`, `activations`, `refreshes`, `approvalSettingsOpened`) |
| App slots: `AppServices.build` (wired), `AppServices.systemExtension` (default `NoSystemExtensionActivator()`) | `A/AppServices.kt` | — |
| Packaging skeleton: `outputBaseDir` = `desktopApp/build/packaging` (app image at `build/packaging/main/app/<Name>.app`); `markBuildNoIndex` writes `.metadata_never_index` into `desktopApp/build/` and `build/packaging/` before every `create*Distributable` / `create*RuntimeImage` / `package*` / `run*Distributable` task; `-Pmobideck.jdk=<JDK home>` picks the JDK jpackage / jlink come from (Android Studio's JBR has no jpackage) | `desktopApp/build.gradle.kts` | — |

Measured on the FOUNDATION skeleton (nothing tuned: full JDK 17 runtime, no jlink module list, no
CDS): `createDistributable` with `-Pmobideck.jdk=$HOME/Library/Java/JavaVirtualMachines/corretto-17.0.18/Contents/Home`
→ `MobiDeck Beta.app` **134 MB**; `--headless start --port 7712 --dry-run` prints "listening" **2.1 s**
after exec; SIGTERM stops it cleanly; `--headless bogus` → usage, exit 2.

Rules for every phase-6 agent (on top of the ground rules):
- **Never install or register a build.** Nothing into /Applications; never `open` a built `.app`
  or double-click it (LaunchServices would register a second "MobiDeck Beta" / "MobiDeck"); run the
  bundle's executable directly and only headless. After any run:
  `/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -u <app>`.
- **The headless check** (the only way an agent runs the bundle):
  `MOBIDECK_HOME=<temp> MOBIDECK_CAMERA_PORT=7721 MOBIDECK_WEBCAM_HTTP_PORT=7722 "<app>/Contents/MacOS/MobiDeck Beta" --headless start --port 7712 --dry-run`.
  The camera env keeps it off the real Camera Extension (7719) and the user's OBS stream (7720); it
  still advertises over mDNS like `mobideck-server` (the name may get a "(2)").
- **Never** submit an `OSSystemExtensionRequest`, run `systemextensionsctl` with anything but
  `list`, call `SMAppService.register`/`unregister`, write `~/Library/LaunchAgents`, or open System
  Settings on this Mac. Real behaviour goes to `docs/final-test-plan.md` for the user.
- **Stable channel**: `-Pmobideck.channel=stable` may be used for `generateBuildInfo` / unit checks
  only — never packaged, never run (its bundle ID is the installed Electron app's, its port 7710).
- Notarization and Developer ID signing are scripts only: never run them (they need the user's
  identity). Ad-hoc signing (`codesign -s -`) of build outputs is fine.
- JDK for packaging: Corretto 17 above (the only local JDK with jpackage). Do not install another
  JDK without the user; `--enable-native-access=ALL-UNNAMED` is accepted by 17, AppCDS on 17 means
  `-XX:ArchiveClassesAtExit` at build time + `-XX:SharedArchiveFile` at run time.

**The packaging pipeline** (the contract between the three agents; `scripts/package-mac.sh` runs it):
1. `./gradlew :desktopApp:createDistributable -Pmobideck.channel=beta -Pmobideck.version=$V -Pmobideck.jdk=$MOBIDECK_JDK`
   → `desktopApp/build/packaging/main/app/MobiDeck Beta.app` (Compose signing off).
2. `scripts/mac/embed-login-helper.sh "$APP"` (LOGIN-SWITCH) — skipped while missing.
3. `scripts/mac/embed-camera-extension.sh "$APP"` (SIGNING-EXTENSION) — skipped while missing or
   when the extension can't be built.
4. `scripts/mac/sign-app.sh "$APP"` (SIGNING-EXTENSION): inside-out codesign with hardened runtime
   and `PK/entitlements*.plist`; identity `CSC_NAME`, else ad-hoc `-`. While missing, PACKAGING's
   script ad-hoc signs with `codesign --force --deep -s -`.
5. DMG (PACKAGING) into `desktopApp/build/packaging/dmg/` (jpackage `--app-image` or `hdiutil`, signed
   with the same identity when one is given); `scripts/notarize-mac.sh <dmg>` afterwards (not run).
Each embed / sign script takes the `.app` path as its only argument, is idempotent, exits non-zero on
failure and writes nothing outside the `.app` and `desktopApp/build/`.

Info.plist keys come from fragments so no two agents edit one string: PACKAGING sets
`infoPlist.extraKeysRawXml` to the concatenation of `PK/info-plist/*.xml` (sorted) and owns
`PK/info-plist/10-packaging.xml` (LSUIElement, NSAppleEventsUsageDescription,
NSLocalNetworkUsageDescription, NSBonjourServices `_mobideck._tcp`, NSCameraUsageDescription);
SIGNING-EXTENSION owns `PK/info-plist/20-camera-extension.xml` (e.g. `NSSystemExtensionUsageDescription`),
LOGIN-SWITCH owns `PK/info-plist/30-login.xml` (if it needs any key).

### PACKAGING agent (plan item 1)

Owns: `scripts/package-mac.sh`, `scripts/notarize-mac.sh`, `PK/info-plist/10-packaging.xml`, the
`// ---- PACKAGING ----` block appended to `desktopApp/build.gradle.kts` (`jvmArgs`
`--enable-native-access=ALL-UNNAMED` + an `-Xmx` sized for a 64 MiB relay transfer and the webcam
window (D20, D26), `modules(...)` from `jdeps` / `suggestRuntimeModules`, `macOS { iconFile, dockName,
minimumSystemVersion, infoPlist { extraKeysRawXml } }`, AppCDS, the icon from
`desktop-companion/assets/icon.icns` — referenced, never copied), a bundle check (e.g.
`scripts/check-mac-bundle.sh`: Info.plist keys, LSUIElement, bundle ID per channel, launcher JVM
options, no file outside the bundle) and its tests under `AT/packaging/`. Measures and records DMG
size, app size and cold start of the headless mode (before / after jlink + CDS).

#### PACKAGING: done (branch `desktop-p6/packaging`)

- **Gradle** (`// ---- PACKAGING ----` in `desktopApp/build.gradle.kts`): `jvmArgs` =
  `--enable-native-access=ALL-UNNAMED` (D20; also on the test JVMs) + `-Xmx768m` (D26: a 64 MiB relay
  transfer and its clipboard copy, the webcam window, history previews, Compose; caps the default quarter
  of RAM); jlink `modules(...)` = the plugin defaults (`java.base`, `java.desktop`, `java.logging`,
  `jdk.crypto.ec`) + `java.instrument`, `java.management`, `java.net.http`, `jdk.unsupported` (what
  `suggestRuntimeModules` and `jdeps --print-module-deps` over the bundled jars report);
  `macOS { iconFile = desktop-companion/assets/icon.icns (referenced), dockName, appCategory utilities,
  minimumSystemVersion 13.0 (Camera Extension and SMAppService), infoPlist.extraKeysRawXml = PK/info-plist/*.xml }`,
  `vendor`, `copyright`, `description`; the version is FOUNDATION's `-Pmobideck.version`.
- **Correction to FOUNDATION's note**: the skeleton's runtime was not "the full JDK 17" but the Compose
  plugin's default four modules, without `java.net.http` (artwork downloads would have thrown
  `NoClassDefFoundError`) or `jdk.unsupported` / `java.management`.
- **Info.plist** `PK/info-plist/10-packaging.xml`: `LSUIElement`, `NSAppleEventsUsageDescription`,
  `NSLocalNetworkUsageDescription`, `NSBonjourServices` `_mobideck._tcp` (all as in the Electron
  `package.json`), `NSCameraUsageDescription` (the extension host). `AT/packaging/InfoPlistFragmentsTest`
  parses every fragment, forbids a key in two fragments and compares with the Electron values.
- **AppCDS** (`:desktopApp:appCdsArchive`, after `createDistributable`, before embedding / signing):
  JDK 17's jlink'd runtime has no `bin/java` and no default CDS archive, so the task runs the bundle's
  own launcher with `JAVA_TOOL_OPTIONS`: a headless `--dry-run` training start (temp home seeded with
  `PK/appcds/training-profile.json` = the example deck's first page, no openApp icons, so no osascript;
  ephemeral server / camera / webcam ports) with `-XX:DumpLoadedClassList`, then `-Xshare:dump` into a
  static archive, then a `-Xshare:on` proof, then `-Xshare:auto -XX:SharedArchiveFile=$APPDIR/mobideck.jsa`
  in the `.cfg`. ~4300 classes, 30 MB. It maps from a copy elsewhere (checked from the mounted DMG:
  699 of 813 classes of `--headless help` from the archive). The window's Compose classes are not in it.
- **Scripts**: `scripts/package-mac.sh [--channel] [--version] [--no-appcds] [--notarize] [--plan]` runs
  the pipeline above (`CSC_NAME` or ad-hoc; a real identity is refused while `scripts/mac/sign-app.sh`
  is missing; the DMG is `hdiutil` ULMO with an /Applications link, signed when an identity is given,
  `hdiutil verify`ed; `lsregister -u` afterwards). `scripts/notarize-mac.sh <app|dmg> [--plan]`
  (`NOTARY_KEYCHAIN_PROFILE`, or `APPLE_ID` + `APPLE_TEAM_ID` + `APPLE_APP_SPECIFIC_PASSWORD`; refuses
  ad-hoc / unsigned input before uploading; staples) — never run here. `scripts/check-mac-bundle.sh
  <app> [--channel] [--version] [--skip-signature] [--run]`: Info.plist vs the build-info baked into
  the app, `.cfg` options, no absolute path, archive named ⇔ present, runtime modules, symlinks,
  `codesign --verify --deep --strict`, and with `--run` the headless check (fails on an osascript child,
  refuses 7710). Tests: `AT/packaging/MacBundleCheckTest` (a fake jpackage-shaped bundle, one broken
  thing per case), `PackagingScriptsTest` (`--plan` output and refusals).

#### PACKAGING measurements (Apple silicon, Corretto 17.0.18, ad-hoc, 2026-12-03)

| Build | App | DMG | Headless start → "listening" (median of 9 / first exec after signing) |
|---|---|---|---|
| FOUNDATION skeleton (plugin-default jlink, UDZO not built) | 134 MB | — | 2.1 s (other method: profile with app icons, polling) |
| jlink module list, no AppCDS | 136 MB | 65 MB | 0.39 s / 1.10 s |
| jlink + AppCDS (shipped) | 166 MB | 71 MB | 0.34 s / 0.33 s |

Measured with `--headless start --port 7712 --dry-run`, temp `MOBIDECK_HOME` seeded with the training
deck, `MOBIDECK_CAMERA_PORT=7721`, `MOBIDECK_WEBCAM_HTTP_PORT=7722`, time from exec to the "listening"
line; no osascript child was seen. AppCDS costs 30 MB on disk / 6 MB in the DMG for ~13 % warm start.
The DMG format: ULMO 73.5 MB vs UDZO (zlib-9) 85.4 MB for the same app. `-Xmx768m` is not measured
against a real 64 MiB transfer in the packaged app (D26 hand check in `docs/final-test-plan.md`).
Not packaged: x86_64 (jpackage bundles the host JDK; an Intel DMG needs an x64 JDK 17 via
`MOBIDECK_JDK`, or one build per arch on CI).

### SIGNING-EXTENSION agent (plan items 2 and 3)

Owns: `PK/entitlements.plist` (+ an ad-hoc variant if needed: network client/server, camera,
Apple Events, `cs.allow-jit`, `cs.allow-unsigned-executable-memory`, `cs.disable-library-validation`
only if the JRE needs it), `scripts/mac/sign-app.sh` (codesign of every dylib / jnilib / executable
inside-out — JRE `lib/**`, native libs extracted from jars if any, helpers, the extension — then the
app; reference `desktop-companion/build/entitlements*.plist` and `desktop-companion/scripts/dist.ts`),
`scripts/mac/embed-camera-extension.sh` (builds mac-camera with `xcodebuild … CODE_SIGNING_ALLOWED=NO`
for structure checks, copies the `.systemextension` into `Contents/Library/SystemExtensions/`),
`PK/helpers/SystemExtensionHelper/` (tiny Swift CLI bundled in `Contents/MacOS/`, or JNA — your
choice; port `mac-camera/MobiDeckCamera/ExtensionManager.swift`), `PK/info-plist/20-camera-extension.xml`,
`S/camera/MacSystemExtensionActivator.kt` (+ pure status parsing) and its tests in `ST/camera/`,
fakes appended to `SF/PackagingFakes.kt`, the extension row on the Webcam card (`A/webcam/WebcamCard.kt`,
`WebcamViewModel.kt`, `WebcamModel.kt` and their tests / screenshots: Not installed → "Install",
Needs approval → "Open System Settings", Active, Failed with the message, Unsupported hidden or
explained), one line in `A/CompanionFactory.kt` (`systemExtension = …`), the `// ---- SIGNING-EXTENSION ----`
block in `desktopApp/build.gradle.kts` (only if it needs Gradle). Decide and document: the extension's
bundle ID (today `dev.youdroid.mobideck.camera.extension` inside the separate `MobiDeckCamera.app`,
`dev.youdroid.mobideck.camera`) — whether it must move under the companion's ID / team, and what
happens when both the Electron-era host and MobiDeck Beta carry the same extension (replacement
delegate). An ad-hoc build cannot activate a system extension: the card says so (Failed /
Unsupported), never a silent no-op.

#### SIGNING-EXTENSION: what was built

- **Entitlements** (`PK/`): `entitlements.plist` (Developer ID) and `entitlements.adhoc.plist` (same
  keys): `cs.allow-jit`, `cs.allow-unsigned-executable-memory` (HotSpot), `cs.disable-library-validation`
  (native libs the JVM extracts from jars at run time; Compose's default too), `automation.apple-events`
  (osascript), `network.server` / `network.client` (no-ops outside the sandbox, kept for a sandboxed
  build). No `device.camera`: the companion never captures from a Mac camera. `entitlements.sysext-helper.plist`
  = `com.apple.developer.system-extension.install`, applied to the helper only with an identity **and**
  `MOBIDECK_PROVISION_PROFILE` (restricted: AMFI kills an ad-hoc / profile-less binary carrying it).
- **`scripts/mac/sign-app.sh <app>`**: inside-out, hardened runtime, quiet unless codesign fails:
  native libs inside `Contents/app/*.jar` (extracted, signed, put back — skiko, JNA; `MOBIDECK_SIGN_JARS=0`
  skips this if an AppCDS archive must keep the jars untouched) → every Mach-O in `Contents/runtime` and
  `Contents/app`, deepest first (executables with the entitlements) → the JRE bundle → nested
  `Contents/Library/LoginItems/*.app` → the Camera Extension (mac-camera's entitlements with
  `$(TeamIdentifierPrefix)` filled in; ad hoc: without the team-prefixed app group) → extra
  `Contents/MacOS` executables (`mobideck-sysext`, identifier `<bundleId>.sysext`) → the app →
  `codesign --verify --deep --strict`. Identity `CSC_NAME`, else ad hoc; team from `MOBIDECK_TEAM_ID`
  or the `(TEAMID)` in `CSC_NAME`. Measured on the 134 MB skeleton: 2.6 s, 28 Mach-O + 3 jar libs.
- **`scripts/mac/embed-camera-extension.sh <app>`**: `xcodebuild -target MobiDeckCameraExtension
  CODE_SIGNING_ALLOWED=NO` into `desktopApp/build/mac-camera` (≈7 s cold), structure checks (file name
  = `CFBundleIdentifier`.systemextension, `SYSX`, `CMIOExtension`, `NSSystemExtensionUsageDescription`),
  `swiftc` of the helper for the launcher's architectures + its `--self-test`, then copies both into the
  bundle (unsigned; step 4 signs). `MOBIDECK_TEAM_ID` sets `CMIOExtensionMachServiceName` to
  `<TEAM>.dev.youdroid.mobideck.camera.extension` (Xcode only fills the prefix when it signs). Exit 3 =
  no Xcode / the extension does not build (PACKAGING may skip the step on 3).
- **Helper** `PK/helpers/SystemExtensionHelper/main.swift` → `Contents/MacOS/mobideck-sysext`
  (a one-shot port of `ExtensionManager.swift`, no JNA): `check` (preflight only), `status`
  (`propertiesRequest`), `activate` (`activationRequest`; returns at "needs approval", the request
  carries on in sysextd), `--self-test`. One JSON line out (`{"state","code","detail"}`). It submits
  nothing unless its own signature has a Team ID and the install entitlement; `MOBIDECK_SYSEXT_DRY_RUN=1`
  stops after the preflight. Replacement delegate: replace unless the installed copy is strictly newer
  (CFBundleVersion, then the short version) — never downgrade the camera another MobiDeck app installed.
- **Kotlin**: `S/camera/MacSystemExtensionActivator.kt` — `CameraSystemExtension` (ids, bundle layout,
  `activatorFor(platform, appName)`: the real one only in a Mac bundle with the helper and the
  extension, else `NoSystemExtensionActivator(reason)`), `SystemExtensionReplies` (pure parse + the
  user-facing texts per code), `MacSystemExtensionActivator` (helper over `ShortCommand` on IO, one
  call at a time, a second activate ignored, "kept-newer" → re-check). Fake: `ScriptedHelperCommand`.
  App: `extensionRow(status)` in `WebcamModel.kt`, the install row on the Webcam card (Install camera /
  Open System Settings / Try again; Unsupported is explained, never hidden), `WebcamViewModel` checks
  once at start and every 5 s while "Needs approval".
- **Decision: the extension's bundle ID stays `dev.youdroid.mobideck.camera.extension`** (team
  9647KTC422). macOS identifies a system extension by team + bundle ID and requires only that the
  file name match the bundle ID and that the request name it; it does not require the ID to sit
  under the host app's ID (that prefix rule is Xcode's, for app extensions). Keeping it means the
  beta, the stable app and the Electron-era `MobiDeckCamera.app` carry *the same* camera: FaceTime /
  Zoom keep the same device, and an activation from a newer host is an in-place replacement (the
  delegate above) rather than a second "MobiDeck Camera". Consequences for the user, in
  `final-test-plan.md`: the extension belongs to the last app that activated it, so deleting that app
  from /Applications uninstalls the camera until another MobiDeck app re-activates it; every host must
  be signed by the same team (a different team's copy is refused as a different extension). Only the
  same-team Developer ID build can activate: an ad-hoc build says so on the card.
- **Electron did not embed the extension** (the plan's "as Electron does today" was the
  `kmp-architecture.md` intent): it ships in the separate `MobiDeckCamera.app`. Embedding it in
  MobiDeck Beta is new; the separate app keeps working and either host can own it.

### LOGIN-SWITCH agent (plan items 4 and 5 prep)

Owns: `S/settings/LaunchAgentLoginItem.kt` (label from `ReleaseChannel.loginItemLabel`, `open -a <app>
--args --at-login`), new `S/settings/SmAppServiceLoginItem.kt` + a factory with the LaunchAgent
fallback, `PK/helpers/LoginItemHelper/` + `scripts/mac/embed-login-helper.sh`,
`PK/info-plist/30-login.xml`, the Settings row (`A/settings/*`: `RequiresApproval` → "Allow in System
Settings", `Unavailable` → reason; the stub toggle becomes real), the tray-only start (`A/Main.kt`,
`A/AppLaunch.kt` — e.g. `SMAppService.agent(plistName:)` with a bundled LaunchAgent plist whose
arguments carry `--at-login`, since `SMAppService.mainApp` launches without arguments), the first-run
migration note (new `A/migration/` + `S/migration/`: the Electron app's files in `~/.mobideck` found,
shown once; any "seen" flag keeps the TS schema / unknown keys or lives in its own file), the
stable-channel checks (`-Pmobideck.channel=stable` → 7710 + `dev.youdroid.mobideck.companion`, unit
level only), `docs/switch-over.md` (beta side by side → stable switch → Electron removed from the
release channel), the `loginItem = …` line in `A/CompanionFactory.kt`, tests with fakes and a temp
LaunchAgents dir, fakes appended to `SF/SettingsFakes.kt` / `SF/PackagingFakes.kt`.

### Shared files (append-only, coordinate)

- FOUNDATION's, members with defaults only (a signature change needs the other two agents):
  `S/ReleaseChannel.kt`, `S/camera/SystemExtension.kt`, `S/settings/SettingsApi.kt`
  (`LoginItem`, `LoginItemStatus`; `DesktopSettings` may gain a defaulted member), `S/Main.kt`, `A/BuildInfo.kt`.
- `desktopApp/build.gradle.kts`: FOUNDATION's block is fixed; each agent appends its own
  `// ---- <AGENT> ----` block at the end (`compose.desktop { application { nativeDistributions { … } } }`
  can be re-opened). PACKAGING alone sets `jvmArgs`, `modules`, `infoPlist`, icon, `packageVersion`.
- `A/AppServices.kt`: append slots with defaults. `A/CompanionFactory.kt`: each agent its own line.
- `SF/PackagingFakes.kt`, `SF/SettingsFakes.kt`: append under `// ---- <AGENT> ----`.
- `docs/final-test-plan.md`: each agent appends its hand checks (real signing, notarization, the
  extension approval, login at a real login, the DMG on a clean account) under its own heading.
- `gradle/libs.versions.toml`: append only. `desktop-companion/`: untouched (`npm test` stays green).
- This plan: each agent ticks its own line below.

### Phase 6 checklist

- [x] FOUNDATION: `ReleaseChannel` + build-time channel / version (`generateBuildInfo`, `BuildInfo`),
      packaging skeleton under a never-indexed `build/packaging`, `--headless` / `--at-login` launch
      modes, `LoginItemStatus`, `SystemExtensionActivator` + fakes, app slots, this division
- [x] PACKAGING: DMG, Info.plist, JVM args, jlink, AppCDS, icon, version, package / notarize scripts,
      size and cold-start numbers (`desktop-p6/packaging`; see "PACKAGING: done")
- [x] SIGNING-EXTENSION: entitlements, inside-out signing, Camera Extension embedding, activator +
      Webcam card status (see "SIGNING-EXTENSION: what was built" below; real Developer ID signing,
      notarization and the activation are in `docs/final-test-plan.md`)
- [x] LOGIN-SWITCH: SMAppService / LaunchAgent login item, Settings toggle, tray-only start, migration
      note, stable-channel switch, `docs/switch-over.md`.
      `S/settings/SmAppServiceLoginItem.kt`: `SmAppServiceLoginItem` over a `LoginHelper` port (the
      bundled Swift CLI `PK/helpers/LoginItemHelper/main.swift` → `Contents/MacOS/mobideck-login-helper`,
      `status|register|unregister <plist>|open-settings`, `SMAppService.agent(plistName:)` because
      `.mainApp` can't pass `--at-login`), the per-user LaunchAgent as fallback (a refused
      registration, e.g. ad hoc, enables it; enabling SMAppService removes it; disabling removes it
      always); `macLoginItem(userHome, channel)` picks it (macOS 13+, helper + agent plist in the
      bundle) else the LaunchAgent, a dev run → Unavailable. LaunchAgent label per channel
      (`loginItemLabel`), `open -a <app> --args --at-login`. `scripts/mac/embed-login-helper.sh`
      (pipeline step 2) builds the helper for the launcher's archs and writes
      `Contents/Library/LaunchAgents/<bundleId>.login.plist` from `agent.plist.template`; no Info.plist
      key needed (no `30-login.xml`). Additive port members: `LoginItem.openApprovalSettings()`,
      `SettingsApi.refreshLoginItem()` / `openLoginItemSettings()`, `DesktopSettings.loginItem`.
      Settings row: toggle disabled with the reason when Unavailable; RequiresApproval → "Allow in
      the background" + **Allow in System Settings** (re-checks like the Accessibility grant); re-read
      each time Settings is shown. Tray-only start: `--at-login` (already FOUNDATION's) + one copy
      (`FileInstanceLock`, `$TMPDIR/<bundleId>.lock`; `AppLaunch.Windowed.proceeds`: a login launch
      meeting a running copy quits — SMAppService loads the job when registered). Migration note:
      `S/migration/MigrationNotes.kt` (`FileMigrationNotes`, own file `<home>/desktop-app.json`,
      unknown keys kept; `recordFirstRun()` runs in `Main.kt` before the companion's first start
      writes profile.json / server.json), `A/migration/` (view model + banner above every screen,
      text per channel). Stable checks: `ReleaseChannelSwitchTest` gets the whole Gradle channel
      table (LOGIN-SWITCH block → `mobideck.releaseChannels`). Real login / approval / switch:
      `final-test-plan.md` "Phase 6 — LOGIN-SWITCH".
- [x] INTEGRATION: merge, `scripts/package-mac.sh` ad-hoc end to end, the headless check of the
      packaged beta, all gates; the user's checks in `docs/final-test-plan.md`.
      Wiring fixes: (1) **AppCDS vs jar signing**: `sign-app.sh` rewrites the jars that carry native
      libraries (skiko, JNA), and JDK 17 then drops the archive silently (`-Xshare:auto` checks each
      jar's size and time). `package-mac.sh` now runs createDistributable → `MOBIDECK_SIGN_JARS=only
      sign-app.sh` → `appCdsArchive -x createDistributable` → embed → `MOBIDECK_SIGN_JARS=0 sign-app.sh`;
      `check-mac-bundle.sh --run` proves the archive maps (`-Xlog:class+load`, > 100 shared classes;
      699 after full signing). (2) `--headless start --no-os` (`isolatedEdges`): every OS edge off (no
      mDNS, input helper, clipboard, osascript readers, camera link, Finder) for prompt-free checks;
      the bundle check and the AppCDS training run use it. (3) `sign-app.sh` gives extra executables in
      `Contents/MacOS` a stable identifier (`<bundleId>.mobideck-login-helper`).
      Results (ad-hoc, Corretto 17.0.18, arm64): app 166 MB, DMG 71 MB (74,640,307 bytes); the mounted
      DMG verifies (`codesign --verify --deep --strict`), Info.plist has LSUIElement, the beta bundle
      ID, the usage strings and `_mobideck._tcp`; the extension is in
      `Contents/Library/SystemExtensions`, login helper + agent plist embedded; jlinked runtime (11
      modules, no `bin/`). The packaged launcher from the image, `--headless start --port 7745 --no-os`:
      4.76 s to "listening" on the first run from a fresh mount, then 0.32-0.36 s (5 runs). The
      Android emulator paired by the `mobideck://pair` deep link (10.0.2.2:7745) and its key presses
      were logged as dry runs; no osascript / helper process spawned.
- [x] REVIEW FIXES (two reviews, 2026-12-04). Fixed, with tests:
      (1) **The login job no longer is the app**: `agent.plist.template` runs
      `mobideck-login-helper launch --at-login`; the helper opens the app with
      `NSWorkspace.openApplication` (not activated, `--at-login`) and exits, so unregistering the job
      (toggle off, or off in System Settings) can't terminate the running app, and LaunchServices
      keeps one copy. (2) **Electron's `SMAppService.mainApp` item under the stable bundle ID**: new
      helper commands `legacy-status` / `legacy-unregister`; `SmAppServiceLoginItem(legacyMainApp =
      true)` for stable counts it as on, replaces it on the first settings load (`LoginItem.adoptLegacy`)
      and on every toggle; a failed registration without fallback leaves it alone. (3) **Separate
      fallback label** `<bundleId>.login.fallback` (`ReleaseChannel.fallbackLoginItemLabel`); a file a
      phase-6 beta wrote under the agent's label counts as on and is removed on any change.
      (4) **Team prefix on the extension's Mach service**: `sign-app.sh` step 4b sets
      `CMIOExtensionMachServiceName = <TEAM>.<id>` from the team it signs with (one place;
      `embed-camera-extension.sh` no longer reads `MOBIDECK_TEAM_ID`); `check-mac-bundle.sh` fails a
      team-signed bundle without it (`--team`, else the signature's TeamIdentifier). (5)
      `check-mac-bundle.sh` checks the login helper and the agent plist (Label, BundleProgram,
      `launch --at-login`, bundle ID); `EmbedScriptsTest` runs the real `embed-login-helper.sh` and
      `sign-app.sh` (stand-in `codesign`) on fake bundles. (6) `notarize-mac.sh` never puts a secret on
      argv: keychain profile or App Store Connect API key (`NOTARY_API_KEY*`); an
      `APPLE_APP_SPECIFIC_PASSWORD` is refused. (7) Docs: rollbacks start with Start at login off, the
      stable dry run uses `--no-os`, release notes say the login item carries over. (8) A helper that
      never answers (e.g. killed by AMFI) now points at the OBS route on the Webcam card.
      Deferred: the `mobideck-sysext` restricted-entitlement structure (D34; needs a Developer ID build
      to decide). Gates: server 962, app 358, `npm test` 933, shared / phone suites green; packaged
      e2e again (ad hoc, DMG 71 MB, mounted read-only, bundle check `--run` 0.41 s, launcher
      `--headless start --no-os` on 7745, Android paired by deep link, two presses logged as dry runs,
      no osascript / helper processes).

## Phase 6 status (2026-12-04): done (agent side)

Everything an agent can do without the user's identity or Mac permissions is done and reviewed:
ad-hoc DMG pipeline, signing order, embedded Camera Extension and login helper, start at login, the
migration note and the stable channel. What remains is the user's (`final-test-plan.md`, phase 6
sections): Developer ID signing + notarization, the real extension activation (and D34), the
SMAppService registration and the login / toggle-off / stable-takeover checks, then the switch itself
(`switch-over.md` stages 2-3).

## Next: phase 7 — Windows

Branch `feat/mobideck-desktop-p7` off `feat/mobideck-desktop-p6`. Reference: `desktop-companion/`
(`electron-builder` Windows config, `src/**/win*`, the PowerShell helpers).

1. jpackage MSI (per-user install, `%LOCALAPPDATA%`), the same build-time channel (beta side by side
   with the Electron app on 7711), JVM options as on macOS (D20, D26), AppCDS if it pays off.
2. Windows OS edges behind the existing ports, each with its dry-run fake: PowerShell key presses /
   media keys / text, clipboard history reader, foreground app, volume / brightness readers,
   installed apps; the remote-input helper.
3. Firewall rule for the server port (installer custom action or first-run prompt), mDNS on Windows.
4. Start at login through `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` (`LoginItem`
   already has the port; `--at-login` tray-only), one copy (`FileInstanceLock`).
5. A Windows pass of every phase's checks (a Windows VM or the user's PC), Authenticode signing
   (the user's certificate), then the Windows switch and deleting `desktop-companion/`.

## Phase 7 — division of work

Branch `feat/mobideck-desktop-p7`. FOUNDATION (done) added the seams below; three agents start from
that commit in parallel worktrees and merge back with `chore(mobideck): merge <branch>`.
Abbreviations as before (`S`, `ST`, `SF` = `desktop/server/src/{main,test,testFixtures}/kotlin/dev/youdroid/mobideck/desktop/server`,
`A`, `AT` = `desktopApp/src/{main,test}/kotlin/dev/youdroid/mobideck/desktop/app`, `TS` = `desktop-companion/src`,
`RES` = `desktop/server/src/main/resources/mobideck/scripts`, `GH` = the git toplevel's `.github/workflows`
(at that time one level above `MobiDeck/`; now the repo's own `.github/workflows`)).

### What FOUNDATION built

| Seam | File | Fake / stand-in |
|---|---|---|
| `PowerShellScript` (`resource(name)`: `RES/<name>.ps1`, `constant(name, source)`; no templating on purpose), `PowerShell.command(script, env, sta = false, delayBeforeMs = 0): Command` → `powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass [-STA] -EncodedCommand <Base64 UTF-16LE>`, `PowerShell.encode`, `PowerShell.scriptOf(command): String?` (decodes; for tests / fakes / logs), `isSta`, `MAX_SCRIPT_CHARS` = 10,000 (fits the 32,767-char command line) | `S/windows/PowerShell.kt` | — (pure) |
| `WindowsProcess` (`suspend fun run(ProcessRequest): ProcessResult`), `ProcessRequest(command, timeoutMs = 10 s, stdin, maxOutputBytes = 256 KiB)`, `ProcessResult(exitCode?, stdout, stderr, timedOut, notStarted)` (`ok`, `NOT_STARTED`, `succeeded()`, `failed()`), `SystemWindowsProcess` (ProcessBuilder, argv only, works on any OS), `PowerShellRunner(process).run(script, env, sta, timeoutMs, stdin)` | `S/windows/WindowsProcess.kt` | `SF/WindowsFakes.kt` `ScriptedWindowsProcess(fallback)`: `answer(script, …)`, `answer("netsh.exe", …)`, `requests`, `commands`, `scripts` (decoded) |
| `Firewall` (`suspend status(rule): FirewallStatus`, read-only; `suspend allow(rule): FirewallChange`, elevated, only after consent, idempotent), `FirewallRule(name, tcpPort, udpPorts = [5353], program?)` + `FirewallRule.forChannel(channel, port, program)` (`"MobiDeck Beta (TCP 7711)"`), `FirewallStatus` (`Allowed`, `Missing`, `NotNeeded(reason)`, `Unknown(reason)`), `FirewallChange` (`Added`, `Declined` = UAC "No", `Failed(message)`) | `S/firewall/Firewall.kt` | `NoFirewall` (main: macOS, tests); `SF/WindowsFakes.kt` `FakeFirewall(current, onAllow)` + `checked`, `allowed` |
| One copy: the `InstanceLock` port and `FileInstanceLock` already existed (phase 6); new `FileInstanceLock.forPlatform(bundleId, platform, env, tempDir)`: Windows → `%LOCALAPPDATA%\dev.youdroid.mobideck\<bundleId>.lock` (folder created on `tryAcquire`, `createParent`), else / no `LOCALAPPDATA` → `forApp` (`$TMPDIR`); `path`. `Main.kt` uses it | `S/settings/InstanceLock.kt`, `A/Main.kt` | `FakeInstanceLock` (`SF/SettingsFakes.kt`) |
| Windows edge factory: `systemEdges(platform = Windows)` returns `windowsEdges(dryRun, logger, scope, filePicker, process = SystemWindowsProcess)`: one slot per edge (command builder, runner, discovery, input helper, image loader, live sources, levels, frontmost app, downloads, reveal, clipboard, camera = null, `responsibleApp` = null); today each slot builds the phase 1-6 Windows branch of the shared implementation. `windowsInstalledApps()` | `S/companion/WindowsEdges.kt`, `S/companion/SystemEdges.kt` (one dispatch line) | construct with `ScriptedWindowsProcess`; nothing starts on construction (`ST/windows/Phase7SeamsTest`) |
| mDNS slot: `windowsDiscovery(logger): Discovery` (JmDNS per interface, macOS filters) | `S/discovery/WindowsDiscovery.kt` | the `NetworkInterfaceSource` / `MdnsResponderFactory` fakes |
| App slots: `AppServices.firewall` (default `NoFirewall`); `CompanionFactory.kt` lines: `apps` (Windows → `windowsInstalledApps()`), `loginItem` (`when (platform)`: Windows → `UnsupportedLoginItem` until WIN-PACKAGING), `firewall = NoFirewall` | `A/AppServices.kt`, `A/CompanionFactory.kt` | — |
| MSI skeleton: `nativeDistributions.windows { upgradeUuid (per channel, fixed forever: beta `86BAD44A-4003-48AD-880F-080050A5C3F8`, stable `A912B185-25AB-4DA8-ACB2-7160D3DBC38F`), perUserInstall = true, menuGroup = "MobiDeck", msiPackageVersion }`; `packageMsi` configures on macOS (Compose downloads WiX 3 itself on Windows) | `desktopApp/build.gradle.kts` (`// ---- Phase 7 FOUNDATION ----`) | `AT/packaging/windows/WindowsMsiSkeletonTest` |

Why `-EncodedCommand` (decision, applies to every Windows edge): the reference starts PowerShell with
`-Command <script>`. Node quotes each argv entry for `CreateProcess` and escapes inner quotes; Java's
`ProcessBuilder` on Windows wraps an argument with spaces in quotes but does **not** escape inner `"`,
so every reference script containing `"` would reach `powershell.exe` mangled. Base64 has no quotes or
spaces. The scripts stay the reference's constants byte for byte (resources + `helper-scripts-sync.test.ts`);
only the argv differs, so ported TS cases compare `file`, `PowerShell.scriptOf(command)` (= the TS
constant), `-STA` and `env` instead of the raw args. Java starts Windows children with
`CREATE_NO_WINDOW` (no console flash). Every argv is a list: never `cmd /c`, never a string-built
command line, never a script built from user values (values go in `env` or on stdin).

Rules for every phase-7 agent (on top of the ground rules and the phase-6 rules):
- Everything is developed and unit-tested **on macOS** with `Platform.Windows` and the fakes; real
  Windows behaviour goes into `docs/final-test-plan.md` under `### Phase 7 — <AGENT>` (the user's PC or
  a VM, or the CI runner where a test can run there). Tests that need Windows are guarded
  (`Assume.assumeTrue(Platform.current() == Platform.Windows)`) so they run on the CI's Windows job.
- Never run `netsh`, `reg add`, `signtool`, an MSI or anything elevated on this Mac (they do not exist
  here anyway); never write the real registry / firewall from a test, even on Windows CI.
- The Electron companion stays untouched except for `TS` test files and `export` keywords that let a
  test import a constant; `cd desktop-companion && npm test` stays green.
- `desktop-companion/release` and `dist` are never touched; no `.msi` / `.exe` is committed.

### WIN-EDGES agent (plan item 2)

Ports `TS` Windows code behind the existing ports, moving each `windowsEdges` slot onto
`PowerShellRunner` / `WindowsProcess` (`-EncodedCommand`). Reference: `TS/actions/build-commands.ts`
(+ `keys.ts`, `executor.ts`), `TS/remote-input/windows-helper.ts` + `commands.ts` + `helper-process.ts`,
`TS/clipboard/os-reader.ts`, `TS/relay/os-clipboard.ts`, `TS/strip/frontmost.ts`, `levels.ts`,
`line-process.ts`, `TS/images/platform-commands.ts`, `TS/apps/installed-apps.ts`, `TS/live/process.ts`,
`meeting.ts`, `sources/unread-mail.ts`, `sources/battery.ts`, `toggles.ts`, `TS/icons.ts`; their tests'
Windows cases (`build-commands.test.ts`, `commands.test.ts`, `service.test.ts`, `os-reader.test.ts`,
`os-clipboard.test.ts`, `frontmost.test.ts`, `levels.test.ts`, `platform-commands.test.ts`,
`installed-apps.test.ts`, `meeting.test.ts`, `sources.test.ts`, `toggles.test.ts`, `icons.test.ts`).

Owns:
- `S/companion/WindowsEdges.kt` (whole file; keep `windowsEdges`' signature, add parameters with defaults).
- `S/windows/**` **except** `PowerShell.kt` and `WindowsProcess.kt` (FOUNDATION's; members with
  defaults only): new `S/windows/WindowsInput.kt`, `WindowsClipboardReader.kt`, `WindowsLevels.kt`,
  `WindowsFrontmost.kt`, `WindowsApps.kt`, `WindowsIcons.kt`, `WindowsKeys.kt` (names are a suggestion; all under `S/windows/`).
- The Windows branches inside the shared implementations it moves (`S/actions/ReferenceCommandBuilder.kt`
  Windows leaf builders, `S/actions/MeetingCommands.kt`, `S/strip/SystemLevelControl.kt`,
  `S/follow/ProcessFrontmostApp.kt`, `S/clipboard/OsClipboardReader.kt`, `S/images/ImageCommands.kt`,
  `S/input/HelperInputInjector.kt` Windows `SpawnSpec`, `S/live/SystemLiveSources.kt` Windows reader,
  `S/apps/AppDiscovery.kt` / `SystemAppDiscovery.kt` Windows part). macOS branches stay byte for byte;
  the existing macOS tests stay green unchanged.
- `RES/windows-*.ps1` (new resources for every Windows script constant: levels, frontmost, clipboard
  reader, relay clipboard, image / icon scripts, SendKeys / start-app / media, Outlook unread),
  `S/actions/HelperScripts.kt` (append), `TS/helper-scripts-sync.test.ts` (append entries; export the
  TS constants it needs).
- Tests: `ST/windows/**` (except `Phase7SeamsTest.kt`), and the Windows cases appended to the existing
  test classes of the files above. `SF/WindowsFakes.kt` under `// ---- WIN-EDGES ----`.
- `A/CompanionFactory.kt`: the `apps = …` line only.
- Done when: every Windows edge goes through `WindowsProcess` (no `-Command` left in `S/`), the ported
  TS Windows cases pass on macOS, the remote-input helper's protocol (stdin lines → SendInput) is tested
  against `ScriptedWindowsProcess` / the existing `HelperSpawner` fake, a dry run on Windows posts nothing,
  and `final-test-plan.md` has the hand checks (keys, media keys, text with quotes and Unicode, trackpad,
  clipboard history with a password manager, foreground app follow, volume / brightness sliders, app
  list and icons, Outlook unread).

#### WIN-EDGES: done (branch `desktop-p7/win-edges`)

- **Scripts**: 10 new resources `RES/windows-{sendkeys,start-app,levels,set-volume,set-brightness,frontmost,clipboard,app-icon,image-file,outlook-unread}.ps1`,
  generated from the TS constants (`export` added to `WINDOWS_SENDKEYS_SCRIPT`, `WINDOWS_START_APP_SCRIPT`,
  `WINDOWS_SET_VOLUME`, `WINDOWS_SET_BRIGHTNESS`, `WINDOWS_OUTLOOK_UNREAD`) and checked by
  `helper-scripts-sync.test.ts` (18 entries). `S/windows/WindowsScripts.kt` holds every Windows script as a
  `PowerShellScript` (+ the six media-key constants, `mediaKey(vk)` refuses anything else, and
  `shellAction(command)` for the user's own `shell` keys). The Kotlin copies that used to be inline
  (levels, frontmost, clipboard, icons, Outlook) now read the resources; their old `val`s stay as getters.
- **No `-Command` left in `S/`** (`WindowsScriptsTest` scans the sources): `WindowsCommands` moved to
  `S/windows/WindowsKeys.kt`; meeting, levels (`WindowsLevels`), frontmost (`WindowsFrontmost`), clipboard
  (`WindowsClipboardReader`, `-STA`), images (`WindowsIcons`), the input helper (`WindowsInput.spawnSpec`)
  and the Outlook reader build `PowerShell.command(...)`. macOS branches unchanged.
- **One process edge**: `S/windows/WindowsRunners.kt` adapts the existing seams to `WindowsProcess`:
  `WindowsProcessLauncher` (`ProcessLauncher`: action runner, setters, image loader), `WindowsOutputRunner`
  (live readers) and `WindowsCaptureRunner` (clipboard history; 5 s / 64 KiB / throws, as
  `ProcessCaptureRunner`). The long-running helpers keep their restart-with-backoff seams
  (`HelperSpawner` for SendInput, `LineSpawner` for the level monitor and the foreground watcher), now
  with `-EncodedCommand` argv. `windowsEdges` gained `helpers`, `lines`, `restartTimer`,
  `transferClipboard` (defaults = the real ones), so it is tested end to end with fakes.
- Installed apps: unchanged logic (the reference reads Start menu `.lnk`s, no registry);
  `windowsInstalledApps(env, fs)` now in `S/windows/WindowsApps.kt`. Battery stays on OSHI (as on macOS
  since phase 3), so the TS `WINDOWS_BATTERY_SCRIPT` is not shipped; the relay's CLI clipboard
  (`relay/os-clipboard.ts`) has no Kotlin counterpart (the relay uses AWT), so neither is
  `WINDOWS_PASTE` / `WINDOWS_COPY`.
- Tests: `ST/windows/WindowsEdgesTest` (13), `WindowsRunnersTest` (4, one guarded to run only on the
  Windows CI job: a real `powershell.exe` round-trip), `WindowsScriptsTest` (4); existing Windows cases
  now compare the decoded script. Hand checks: `final-test-plan.md` "Phase 7 — WIN-EDGES".

### WIN-PACKAGING agent (plan items 1, 3 and 4)

Owns:
- `desktopApp/build.gradle.kts`: a `// ---- WIN-PACKAGING ----` block appended at the end (re-open
  `compose.desktop { application { nativeDistributions { windows { … } } } }`): `iconFile`
  (`desktop-companion/assets/icon.ico`, referenced, never copied), `shortcut` / `menu`,
  `dirChooser = false`, `console = false`, AppCDS for Windows only if the measured cold start pays
  for it (the macOS `appCdsArchive` task is macOS-specific; a Windows variant gets its own task). JVM
  options are shared (`packagedJvmArgs`, D20 / D26): do not fork them. The FOUNDATION block (upgrade
  codes, per-user, menu group) is fixed.
- `desktopApp/packaging/windows/**` (WiX fragments if needed, the training profile copy if AppCDS).
- `scripts/package-windows.ps1` (`-Channel beta -Version x.y.z [-Jdk <home>]` →
  `desktopApp/build/packaging/main/msi/<Name>-<version>.msi` + the app image at
  `desktopApp/build/packaging/main/app/<Name>/<Name>.exe`; refuses `stable` unless `-AllowStable`;
  exits non-zero on failure) and `scripts/sign-windows.ps1 <file>` (Authenticode with `signtool sign
  /fd SHA256 /tr <RFC 3161 URL> /td SHA256`, certificate from env only: `WINDOWS_CERT_PFX_BASE64` +
  `WINDOWS_CERT_PASSWORD` or a thumbprint `WINDOWS_CERT_SHA1` in the user's store; never on argv in
  logs, never run here). `scripts/check-windows-msi.ps1` optional (bundle checks on Windows CI).
- Firewall: `S/firewall/WindowsFirewall.kt` (`Firewall` over `WindowsProcess`: status through
  `Get-NetFirewallRule` / `netsh advfirewall firewall show rule name=…`, add through an elevated
  `Start-Process -Verb RunAs` of `netsh advfirewall firewall add rule …` with argv only; UAC "No" →
  `Declined`), its tests in `ST/firewall/**`, the app side `A/firewall/**` (first-run prompt view
  model + card, shown once per channel / port when `Missing`, "Allow phones on this network" → `allow`)
  and the Settings row (append to `A/settings/SettingsScreen.kt` / `SettingsViewModel.kt` /
  `SettingsFormat.kt` under a `// WIN-PACKAGING` marker; macOS shows nothing: `NotNeeded`).
- Start at login: `S/settings/WindowsLoginItem.kt` (`LoginItem` over `WindowsProcess`:
  `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`, value = the channel's `appName`, data =
  `"<exe>" --at-login`, through `reg.exe query|add|delete` argv; `adoptLegacy` removes the Electron
  app's Run value (`electron.app.MobiDeck` / NSIS) on the stable switch only), tests in
  `ST/settings/WindowsLoginItemTest.kt`. A `ReleaseChannel` member with a default if needed (e.g.
  `runValueName`).
- mDNS on Windows: `S/discovery/WindowsDiscovery.kt` (whole file) + Windows-only additions to
  `S/discovery/DiscoveryRules.kt` (append; the macOS filters keep their tests), tests `ST/discovery/Windows*Test.kt`.
- One copy on Windows: `A/Main.kt` and `A/AppLaunch.kt` (no LaunchServices on Windows: a second
  *user* launch while one runs must hand over to the running copy — show its window — and exit, not
  fail on the busy port; e.g. a loopback "show" request on the instance's own port or a named
  `%LOCALAPPDATA%\dev.youdroid.mobideck\<bundleId>.show` file watched by the running copy), tests in `AT/AppLaunchTest.kt` (append).
- `A/CompanionFactory.kt`: the `loginItem` Windows branch and the `firewall = …` line only.
- `SF/WindowsFakes.kt` under `// ---- WIN-PACKAGING ----`, `AT/packaging/windows/**` (except
  `WindowsMsiSkeletonTest.kt`).
- Done when: the MSI config, scripts and all logic are unit-tested on macOS with fakes, `packageMsi`
  configures here, the hand checks are in `final-test-plan.md` (install per-user without UAC, upgrade
  over an earlier beta MSI, uninstall leaves `~/.mobideck`, firewall prompt + UAC + a phone connecting,
  mDNS from a phone, start at login, second launch, Authenticode signature), and the CI's Windows job
  can call `package-windows.ps1`.

**WIN-PACKAGING: done** (branch `desktop-p7/win-packaging`; nothing run on Windows, see
`final-test-plan.md` "Phase 7 — WIN-PACKAGING"):
- MSI: `// ---- WIN-PACKAGING ----` block (icon.ico referenced, `menu`, desktop `shortcut`, `dirChooser = false`,
  `console = false`; shared JVM options / modules). **No AppCDS on Windows yet**: it cannot be measured
  here; the macOS archive buys ~13 % for 30 MB, so a Windows one waits for numbers from the Windows CI.
  No WiX fragments were needed (no `desktopApp/packaging/windows/`).
- `scripts/package-windows.ps1` (`-Channel -Version [-Jdk] [-AllowStable] [-Plan]`, MSI version limits;
  createDistributable → sign launcher → `packageMsi -x createDistributable` → sign MSI) and
  `scripts/sign-windows.ps1` (signtool `/fd SHA256 /tr /td SHA256 /sha1 … /s My`; a PFX from
  `WINDOWS_CERT_PFX_BASE64` + `WINDOWS_CERT_PASSWORD` is imported into the user store for the run and
  removed, so the password never reaches argv; or `WINDOWS_CERT_SHA1`). The CI's Windows job calls
  `pwsh scripts/package-windows.ps1 -Channel beta -Version x.y.z` (signing only when the env is set).
- Firewall: `S/firewall/WindowsFirewall.kt` over `PowerShellRunner` with two constant resources
  (`RES/firewall-status.ps1`: read-only `Get-NetFirewallProfile` / `Get-NetFirewallRule` /
  `Get-NetFirewallApplicationFilter` / `Get-NetConnectionProfile` → `off|allowed|missing|blocked|public`;
  `RES/firewall-allow.ps1`: one `Start-Process netsh.exe -Verb RunAs`, UAC No = ERROR_CANCELLED 1223 →
  `Declined`). Values travel in `MOBIDECK_FIREWALL_*` env; an elevated child does not inherit the
  environment, so the allow script validates them (rule name `[A-Za-z0-9 ()._-]`, digits, a rooted path
  without `"`) before quoting them onto netsh's command line. The rule is limited to the packaged
  launcher (any protocol: the server port and mDNS UDP 5353), profiles private + domain; a Public
  network is explained, not elevated; block rules left by Windows' own cancelled prompt are turned into
  allow rules (`set rule name=all program=… new action=allow`). Dev runs (`java.exe`) get `NoFirewall`.
  App: `A/firewall/**` (`FirewallViewModel`, first-run `FirewallPromptBanner` hosted under the migration
  note, once per rule name in `<home>/desktop-firewall.json`), the Settings row "Phones on this network".
- Start at login: `S/settings/WindowsLoginItem.kt` (`reg.exe query|add|delete` on
  `HKCU\…\CurrentVersion\Run`, value = appName, data `"<exe>" --at-login`; Task Manager's
  `StartupApproved` "disabled" counts as off and is cleared when switched on here; `adoptLegacy` on
  stable only removes `electron.app.MobiDeck` / `dev.youdroid.mobideck.companion`). `windowsArgument()`
  escapes inner `"` for Java's Windows quoting (the `-EncodedCommand` problem again, for reg's `/d`),
  checked against an MSVC-rules decoder (`SF` `WindowsCommandLine`) and an in-memory `FakeRegistry`.
- mDNS: `windowsDiscovery(...)` = `JmDnsDiscovery` over `WindowsNetworkInterfaces` (drops Hyper-V / WSL,
  VirtualBox, VMware, Docker, TAP / Wintun / WireGuard / Tailscale / ZeroTier / AnyConnect / GlobalProtect /
  Forti / Juniper / OpenVPN / NordLynx, Npcap / loopback adapters by *description*, since Java names
  Windows adapters `eth3`; keeps all if nothing is left); `DiscoveryRules.describeAdvertiseError` maps
  WSAEACCES on Windows to "allow phones on this network in Settings".
- One copy: `AppLaunch.Windowed.decide(lock, platform)` → `Run | QuitQuietly | HandOver`; on Windows a
  second user launch writes `%LOCALAPPDATA%\dev.youdroid.mobideck\<bundleId>.show` (`FileShowRequests`, beside the
  lock) and exits; the running copy polls it every 500 ms and shows its window. macOS unchanged.
- Follow-ups: the MSI cannot remove the `HKCU\…\Run` value on uninstall (Compose has no custom WiX
  actions); the Settings "Start at login" subtitle still says "menu bar" on Windows (shared text).

### CI agent

Owns `GH/mobideck-desktop.yml` (new; at the **repo root** `.github/workflows/`, style of
`admin-ci.yml` / `backend-ci.yml`), `scripts/ci/**` (the smoke client and helpers) and
`docs/ci.md` (optional, how to read a failure). Nothing else.
- Triggers: `pull_request` with `paths: ["MobiDeck/**", ".github/workflows/mobideck-desktop.yml"]`
  (and `workflow_dispatch`); `defaults.run.working-directory: MobiDeck`; `concurrency` per ref.
- Jobs (matrix `macos-latest`, `windows-latest`; `actions/setup-java` temurin 17 +
  `gradle/actions/setup-gradle` cache): `:shared:protocol:desktopTest`
  `:shared:core:desktopTest`, `:desktop:server:test`, `:desktopApp:test` (headless:
  `java.awt.headless` is already set by the build). `:shared:protocol` has an Android target, so the
  runners' preinstalled Android SDK must be visible (`ANDROID_HOME`); iOS targets are skipped on Windows.
  Existing tests that need macOS tools (`/bin/sh`, `codesign`, `plutil`, the `scripts/mac/*.sh`
  checks in `AT/packaging/`) will fail on Windows: the CI agent may add `Assume.assumeTrue(...)` OS
  guards to them (the guard lines only, no other change) and lists each one in its report.
- Packaging: macOS `scripts/package-mac.sh` (ad hoc; `MOBIDECK_JDK` = the setup-java JDK) +
  `scripts/check-mac-bundle.sh`; Windows `pwsh scripts/package-windows.ps1 -Channel beta` once
  WIN-PACKAGING lands, until then `./gradlew :desktopApp:packageMsi -Pmobideck.channel=beta`.
- Smoke test of the packaged app on both OSes: the app image's launcher with
  `--headless start --port 7799 --no-os` and a temp `MOBIDECK_HOME` (+ `MOBIDECK_CAMERA_PORT` /
  `MOBIDECK_WEBCAM_HTTP_PORT` on ephemeral values), then a small client (`scripts/ci/smoke-client.mjs`,
  the built-in `WebSocket` of Node 22+, no npm install) that waits for the TCP port (the Windows launcher is a
  GUI exe: stdout is not attached, so poll the port, do not wait for "listening"), connects to
  `ws://127.0.0.1:7799`, checks the welcome / pairing flow per `protocol/PROTOCOL.md` (hello → the
  server's welcome / pairing-required answer with the protocol version), exits 0, and the job stops
  the app (SIGTERM / `Stop-Process`). Upload the DMG / MSI with `actions/upload-artifact`.
- A Node job: `cd desktop-companion && npm ci && npm test` (Node 24: its `package.json` engines).
- Signing only when secrets exist (`if: env.MAC_CSC_NAME != ''` style through a job-level `env` from
  `secrets`), otherwise skipped; no secret on argv or in logs. Validate with `actionlint`
  (`brew install actionlint` is allowed). The workflow cannot be run from here: say so in the report.

CI: done. `.github/workflows/mobideck-desktop.yml` (actionlint clean), `scripts/ci/` (smoke client,
`smoke-unix.sh`, `smoke-windows.ps1`, `fake-companion.mjs` + `node --test` suites), `docs/ci.md`
(jobs, how to read a failure, signing, the Windows guards added to existing server tests). Not run on
GitHub yet: the first real PR is the check (`final-test-plan.md`, "Phase 7 — CI").

### Shared files (append-only, coordinate)

- FOUNDATION's, members with defaults only (a signature change needs the other agents):
  `S/windows/PowerShell.kt`, `S/windows/WindowsProcess.kt`, `S/firewall/Firewall.kt`,
  `S/settings/InstanceLock.kt`, `S/companion/SystemEdges.kt` (nobody edits it in phase 7),
  `S/ReleaseChannel.kt`, `S/settings/SettingsApi.kt`.
- `desktopApp/build.gradle.kts`: FOUNDATION's blocks are fixed; WIN-PACKAGING appends its own block.
- `A/AppServices.kt`: append slots with defaults. `A/CompanionFactory.kt`: each agent its own line(s) as listed.
- `SF/WindowsFakes.kt`: append under `// ---- <AGENT> ----`.
- `docs/final-test-plan.md`: each agent appends `### Phase 7 — <AGENT>`.
- `gradle/libs.versions.toml`: append only. `TS`: test files and `export` keywords only.
- This plan: each agent ticks its own line below and adds a "<AGENT>: done" note under its section.

### Phase 7 checklist

- [x] FOUNDATION: `PowerShell` (`-EncodedCommand`) + `WindowsProcess` / `PowerShellRunner`, `Firewall`
      port, `FileInstanceLock.forPlatform`, `windowsEdges` / `windowsDiscovery` slots behind
      `systemEdges`, app slots, MSI skeleton (per-channel upgrade codes, per-user), fakes, this division
- [x] WIN-EDGES: every Windows edge on `WindowsProcess`, scripts as resources (sync test extended),
      ported TS Windows cases, hand checks
- [x] WIN-PACKAGING: MSI config, `package-windows.ps1` / `sign-windows.ps1`, firewall, mDNS, start at
      login, one copy on Windows, hand checks
- [x] CI: `.github/workflows/mobideck-desktop.yml` (macOS + Windows tests, packaging, packaged smoke
      test, artifacts, Node job), actionlint clean
- [x] INTEGRATION (agent side): merge, all gates, the macOS packaging + smoke path of the CI job run
      locally, Android emulator regression against the packaged launcher, one final test plan
- [x] REVIEW (agent side): two reviews' findings re-verified; fixes below ("Phase 7 review fixes")
- [ ] User: the CI workflow on a real PR, the Windows pass (`final-test-plan.md` section D), then the
      switch (section E) and deleting `desktop-companion/`

### Phase 7 status (2026-12-04): agent side done

- Merged `desktop-p7/win-edges`, `desktop-p7/win-packaging`, `desktop-p7/ci`; only
  `final-test-plan.md` conflicted (both sides kept, then the file was rewritten).
- Integration fixes: the workflow's Windows job calls `scripts/package-windows.ps1` directly (it
  signs the launcher and the MSI itself when the certificate is in the environment), so the separate
  "Sign the MSI" step and the pre-WIN-PACKAGING fallbacks are gone (a second signing of the MSI would
  have been redundant and left the launcher unsigned); `ci.md` follows. The "Start at login"
  subtitle no longer says "menu bar" (Windows has a tray): "Start MobiDeck in the background when
  you log in."
- Gates: `:desktop:server:test` 1028 (1 skipped: the Windows-only `powershell.exe` round trip),
  `:desktopApp:test` 390 (3 skipped: Windows-only `-Plan` runs), shared and phone suites green
  (incl. `:shared:app:iosSimulatorArm64Test`), `npm test` 943, `actionlint` clean.
- Checked: `scripts/package-mac.sh --channel beta` ad hoc, `check-mac-bundle.sh`, and
  `scripts/ci/smoke-unix.sh --require-pairing` on the packaged launcher (6/6, SIGTERM, no
  osascript) — the CI job's macOS path; the Android emulator paired with the packaged launcher
  (`--headless start --no-os`, port 7752) by deep link and a key press was logged as a dry run.
- Everything left is the user's: [final-test-plan.md](final-test-plan.md) sections A-E.

### Phase 7 review fixes (2026-12-04)

Two reviews (Windows edges / packaging, and CI / test plan). Fixed:

- **Firewall never opens Public.** `firewall-status.ps1` counts a block rule only when it covers a
  connected private / domain network (a Public block rule left by Windows' own prompt no longer
  reads as "blocked" on a Private network), and answers `public` when only Public networks are
  connected and nothing allows the app (no pointless UAC). `firewall-allow.ps1`'s blocked branch is
  `set rule name=all dir=in program=… new action=allow profile=private,domain`: every inbound rule
  of the program becomes a private + domain allow rule, so Public is left to Windows' default
  (block). Only blocks on Any / Private / Domain trigger it.
- **UAC "No" in any language.** Both elevating scripts start netsh through
  `[Diagnostics.Process]::Start` with `Verb = 'runas'` and test `Win32Exception.NativeErrorCode -eq
  1223` (Start-Process dropped the inner exception; the English message match is gone). All three
  firewall scripts set `[Console]::OutputEncoding` to UTF-8 (guarded) because Java reads UTF-8.
- **The firewall change can be taken back.** `Firewall.remove(rule)` → `FirewallRemoval`
  (Removed / Declined / Failed), `firewall-remove.ps1` (one elevated `netsh … delete rule name=all
  dir=in program=…`, or the named rule without a program), re-checked afterwards; Settings › Phones
  on this network shows "Remove…" next to Allowed with the note that uninstalling does not remove the
  rule (`firewall-settings-allowed.png`, `firewall-settings-removed.png`). `FakeFirewall.onRemove`.
- **PowerShell CLIXML errors.** Windows PowerShell 5.1 writes stderr as CLIXML under
  `-EncodedCommand` with a redirected stderr; `PowerShellErrors.readable` (pure, tested) turns it
  back into text in `ActionFailures.describe`, `describeImageFailure` and `WindowsFirewall`, so the
  phone and Settings show the error, not `#< CLIXML`. Real-Windows confirmation: D38.
- **Screen readers on Windows.** `jdk.accessibility` (the Java Access Bridge) is in the jlink
  runtime (and in `check-mac-bundle.sh`'s module list), and `WindowsAccessBridge.enable` names it
  as the assistive technology before AWT starts (Windows only, only when the module is there, never
  over a user's own setting). NVDA check: D39.
- **One-copy files out of the install folder.** `FileInstanceLock.WINDOWS_FOLDER` is
  `dev.youdroid.mobideck` (was `MobiDeck`, which is the stable per-user MSI's install folder).
- **`.gitattributes`** (MobiDeck/): `*.ps1`, `*.sh`, `gradlew` and the script resources are LF on
  every checkout (Git for Windows' `autocrlf` would break the byte-for-byte sync tests).
- **CI.** A `push` trigger on `feat/mobideck` and `cache-read-only` false off pull requests, so the
  Gradle cache is written at all; signing secrets only in the steps that use them (job-wide only the
  `HAS_MAC_SIGNING` flag); the Windows job extracts the MSI (`msiexec /a`, no install) and smoke-tests
  the launcher **from the MSI** with `-RequirePairing`; `smoke-windows.ps1` watches PowerShell
  children every 0.2 s while the client runs (was one look at the end). `ci.md` follows.
- **Test plan.** D3 split into clean machine / after Cancel / Private-only-on-Public runs with a "no
  Allow rule on Public" check, "Remove…", and a non-English UAC + CLIXML check; D5's dry run uses
  `MOBIDECK_DRY_RUN=1` (the windowed app ignores `--dry-run`) and its webcam part is gone (no camera
  on Windows, as in Electron); D4 checks the takeover with Electron's Run value present and E6 no
  longer expects it; D2 covers the leftovers, "Remove…" before uninstalling and a stable uninstall;
  NVDA (D39); E7 requires the x86_64 DMG (D36) before `dist:mac` stops and E8 lists D36, D38, D39;
  A4 (App Store submission, release-plan step 6) and B0 (Android release bundle, step 5) added; the
  dropped received-file notification (C4) and clean-account DMG install (E1) checks are back.

Rejected / deferred:

- Dropping `-ExecutionPolicy Bypass` (review 1, #7): rejected for now. It does nothing for the
  `-EncodedCommand` text itself, but it does govern the module and format files (`.psm1`,
  `.ps1xml`) that auto-loading pulls in under a Restricted / AllSigned machine policy, and nothing
  here can test that on Windows. The EDR concern is real: signed `.ps1` files run with `-File` are
  follow-up D38.
- Firewall block rules an administrator made for the program are also turned into private + domain
  allow rules by "Allow…" (one UAC prompt, so an administrator agrees). Group-policy rules are not in
  the local store and are untouched; "Remove…" deletes all of the program's local inbound rules.
- Writing the pairing code to a file for the Windows smoke test (review 2, #2): only if the first CI
  run shows that the GUI launcher's redirected stdout stays empty (`final-test-plan.md` D1).

Gates after the fixes: `:desktop:server:test` 1035 (1 skipped, the Windows-only `powershell.exe`
round trip), `:desktopApp:test` 396 (3 skipped, Windows-only `-Plan` runs; 70 screens re-rendered),
`:shared:protocol` / `:shared:core` / `:shared:designsystem` all targets, `:shared:app:testAndroidHostTest`
114, `:shared:app:iosSimulatorArm64Test` 124, `:androidApp:assembleDebug`, `npm test` 943,
`node --test scripts/ci/*.test.mjs` 21, `actionlint` clean. End to end: `scripts/package-mac.sh --channel beta --version 1.0.78`
ad hoc (runtime now with `jdk.accessibility`), `check-mac-bundle.sh` passed, `smoke-unix.sh
--require-pairing` on the packaged launcher (port 7751, 6/6, SIGTERM, no osascript); the Android
emulator paired with the packaged launcher (`--headless start --no-os`, port 7752) by deep link and
a key press was logged as a dry run, no osascript / helper process (`build/desktop-p7-final-*.png`).

## Remaining to retire Electron

Rough effort for one engineer with the reference at hand; each phase keeps the ground rules above.

- [x] **Phase 3** live data, key state, touch strip, follow, remote input on / off, security
      follow-ups (done 2026-12-03).
- [x] **Phase 4** clipboard history + snippets UI, v1.6 relay (`RelayWire` → `:shared:protocol`,
      MDX1 framing), AWT clipboard and file pickers, `pasteClip` (D4) (done 2026-12-03; the checks
      that need macOS permissions are in `docs/final-test-plan.md`).
- [x] **Phase 5** camera / OBS: Camera Extension loopback (7719), MJPEG server (7720), "MobiDeck
      Webcam" window (done 2026-12-03, review fixes applied; the real Camera Extension and OBS checks
      are in `docs/final-test-plan.md`).
- [x] **Phase 6** packaging: jpackage DMG, hardened runtime + notarization script, Camera Extension
      embedding, start at login from the bundle, migration note, stable channel (agent side done
      2026-12-04, review fixes applied). Left for the user: Developer ID signing + notarization, the
      real extension activation (D34), the login-item checks, then the switch (`switch-over.md`)
      — about 1 day of round trips on the user's Mac.
- [x] **Phase 7** Windows: MSI, PowerShell helpers, firewall rule, `HKCU\…\Run`, CI (agent side
      done 2026-12-04, review fixes applied). Left for the user: [final-test-plan.md](final-test-plan.md)
      A-E, then delete `desktop-companion/` (E8) — ½ day.
- [ ] Open follow-ups that block the switch: D16 (iOS end to end on a real iPhone: pings, pairing
      tap-through), D17 (Accessibility block on the phone), D19 (the Electron window does not show
      the pairing pause), D22 (drag and drop onto Transfers), D27 (the phase-4 hand checks in
      `final-test-plan.md`), D29 (the phase-5 hand checks: real Camera Extension, OBS, the window
      on screen, a real phone camera), D32 (the webcam window's memory over a long call), D34 (the
      camera activation helper under a Developer ID signature), D35 (the phase-6 hand checks:
      notarization, SMAppService, the stable takeover of the Electron login item), D36 (an x86_64
      DMG for Intel Macs before `dist:mac` stops), D38 (the Windows PowerShell behaviour only
      checked by reading), D39 (NVDA on Windows).
      D1, D5, D9, D12 are done.

Total: roughly 1–1½ weeks of focused work left (the phase-6 user checks and phase 7).

## Follow-ups

- **D1** (fixed in phase 3 SECURITY) Pairing codes can be brute-forced across connections (5 guesses per code, unlimited
  rotations), and there is no `Origin` check. Same in the Electron companion: fix both together
  (global backoff after rotations, reject browser origins) with a PROTOCOL.md note.
- **D2** `HttpUrls`: WHATWG IPv4 host parsing (`http://127.1/` → `127.0.0.1`, `1.2.3.256` rejected)
  is not ported; Kotlin keeps such hosts as written.
- **D3** (fixed in phase 2 SETTINGS) Accessibility: native trust check (`AXIsProcessTrusted`), "Grant
  access…" button and the responsible-app name in the banner.
- **D4** (fixed: snippet part in phase 2 ACTIONS, `pasteClip` in phase 4 CLIPBOARD, which passes the history store to `ActionExecution`) `ActionExecution` prepares `snippet` through
  `ActionPreparer` with the profile's snippets. `pasteClip` still answers "not available" until the
  clipboard history lands (phase 4: pass a `ClipboardHistoryView` to `ActionExecution`).
- **D5** (fixed in phase 3 SECURITY) No WebSocket ping/timeout: a half-open TCP connection stays "connected" until the OS notices.
  Add `pingPeriod` / `timeout` after checking the phone clients answer pings (OkHttp, Darwin).
- **D6** (fixed in phase 2 FOUNDATION) `ServerIdentityStore.load()` runs `scutil` on every start and `systemEdges` walks processes
  (`ResponsibleApp.detect`) before the window opens. Both are off the UI thread now; cache the name
  and move the detection into `start` when the app structure changes.
- **D7** The phase-1 merge commits are titled `merge: …` (not Conventional Commits): squash or reword
  when the PR is merged.
- **D8** Not exercised end to end: a desktop-app window screenshot (the terminal lacks Screen
  Recording permission) and the mDNS `Name (2)` rename next to a running Electron companion.
- **D9** (fixed in phase 3 SECURITY) No "Open profile.json" action (renderer.ts `api.openProfile`), also missing on the deck-error
  banner: when the deck is invalid the editor offers only Reload. Needs the active deck's path on
  `DeckDocument.Unavailable` and a `Desktop.open` port on IO.
- **D10** The picker's Apps tab shows a generic symbol for every app; the reference shows real icons
  (apps/app-icons.ts `getAppIcons`, batched through the image resolver).
- **D11** No UI to set a key picture from a file (`ImagesApi.listImageFiles` is implemented, unused).
- **D12** (fixed in phase 3 SECURITY) profile.json has more than one writer in this process (the editor's `Mutex`; `DeckLibrary`
  for rename / duplicate). Temp files are unique now and the editor's conflict check catches a
  rename it did not see, but a rename landing between the editor's read and write is lost. Give each
  deck file one lock shared by both (as `exclusively` does for settings.json).
- **D13** An image file changed on disk with no deck change is not re-sent to phones and is re-read by
  the editor only on Reload or a deck switch (the resolver caches by mtime but nothing asks again).
- **D14** The Status screen's Accessibility banner updates only when Settings re-checks the grant.
- **D15** Keys cannot be dropped onto a page tab (only onto keys, folder keys and empty slots).
- **D16** Phase 2 was checked end to end on Android only; the iOS simulator ran unit tests but did not
  pair with the phase-2 server.
- **D17** The phone ignores `FEATURE_DISABLED` / Accessibility errors on input: a block shows only in
  the computer's window (phone UI work in `:shared:app`).
- **D18** The window's strip preview shows no app icon, and a long app strip scrolls sideways
  (STRIP-FOLLOW notes).
- **D19** The Electron companion has no "New code" button and does not show the pairing pause; a LAN
  host can keep it paused until it is restarted. Acceptable while Electron ships only to the team;
  fixed by the switch to the Kotlin companion (or port `startOver` + a banner to `app/`).
- **D20** JNA prints restricted-method warnings in the harness and test JVMs: add
  `--enable-native-access=ALL-UNNAMED` to the run / test JVM args (and to the packaged app, phase 6).
- **D21** Built-in toggles (Mute) cannot visibly flip in a dry run (their state is the real OS
  state); only custom toggles do. Check a real press once on a Mac before the beta.
- **D22** The Transfers screen sends with the "Send files… / Send folder…" pickers only; the Electron
  window also takes files dropped onto it (AWT `DropTarget` / Compose `onExternalDrag`).
- **D23** The phase-4 relay races fixed in Kotlin (cancel while an offer is checked, check-then-act
  names in `placeFiles`, a re-offer during `begin`) are still in the Electron companion
  (`src/relay/service.ts`, `receiver.ts`; there `fs.rename` even replaces a file taken meanwhile on
  macOS). Port them while Electron ships, or accept until the switch.
- **D24** `undoPartialStart` does not close the clipboard history service; the next `start()` closes
  it (no leak across runs, only an idle service between a failed start and the next).
- **D25** The snippet dialog and the editor dialogs each draw their own scrim / card frame; neither
  traps focus nor exposes dialog semantics, so Tab can walk into the rail behind the scrim. One
  shared `DeckModal` frame (focus group, Escape, `dialog` semantics) for all desktop dialogs.
- **D26** At most 50 finished clipboard receivers are kept for the Transfers list; their buffers are
  released now, but a 64 MiB clipboard transfer still needs 64 MiB of heap while it runs: set the
  packaged app's `-Xmx` with that in mind (phase 6).
- **D27** Phase-4 checks that need the user's Mac permissions (real JXA history and concealed items,
  a real pasteClip / `{clipboard}`, the AWT clipboard for relay text and pictures, `FileDialog`
  pickers, `~/Downloads/MobiDeck`, Show in Finder): `docs/final-test-plan.md`.
- **D28** A phone that opens a `mobideck://pair` link with an already-used code (the code rotates
  after every pairing) shows "Couldn't reach <name>. Check that the companion is running…" instead
  of a wrong / expired code message (seen on the iOS simulator in the phase-5 exit check; the server
  answered as designed). Check the Electron companion's close reason and the phone's mapping.
- **D29** Phase-5 checks that need the user's Mac (the real Camera Extension on 7719 after the
  system-extension approval, OBS on 7720, the "MobiDeck Webcam" window on screen):
  `docs/final-test-plan.md`.
- **D30** The MJPEG stream's cross-site refusal (403 for `Sec-Fetch-Site` cross-site / same-site
  or a foreign `Origin`) and the request-head deadline / pending-connection cap exist only in the
  Kotlin companion; the Electron `mjpeg-server.ts` still lets any web page embed the stream (camera
  demand + viewer slots, no pixel leak). Port while Electron ships, or accept until the switch.
- **D31** The "MobiDeck Webcam" window shows "Waiting for the phone…" when frames stall for over
  1.5 s, where the reference window shows the placeholder JPEG; draw the bundled placeholder there
  if OBS users prefer a picture.
- **D32** The window's decoder reuses two native bitmaps and Compose copies a mutable bitmap on each
  draw; check RSS and frame pacing over a 30-minute 1280×720@30 stream on the user's Mac (the
  window was never opened in agent runs), and a possible torn frame when the UI lags two frames.
- **D33** (fixed in the phase-5 review) Test cleanup that uses `File.deleteRecursively` follows
  symbolic links. `CollectFilesTest` has a `link-to-etc` fixture: its cleanup walked into /etc and
  hung for 20 minutes. Nothing under /etc is user-writable, so nothing was lost. It now deletes
  without following links. Never use `deleteRecursively` on a tree that holds symlinks to outside
  folders; `AppDiscoveryTest`'s links point inside its own temp folder.
- **D34** `mobideck-sysext` (the Camera Extension activator) is a bare executable in `Contents/MacOS`
  signed with the restricted `com.apple.developer.system-extension.install`. AMFI only honours a
  restricted entitlement a provisioning profile authorizes, and the app's
  `Contents/embedded.provisionprofile` likely does not cover a secondary executable (no
  `application-identifier` / `team-identifier`, identifier `<bundleId>.sysext`): macOS may kill it
  at launch, and the card then says "did not answer … the OBS route below works without it".
  Check on the first Developer ID build (`final-test-plan.md`); if it is killed, move the activator
  into an app-like helper bundle (`Contents/Library/Helpers/MobiDeck Camera Installer.app`, its own
  profile and those entitlements, the extension in *its* `Contents/Library/SystemExtensions`) or
  issue the request from the launcher itself. Only `CameraSystemExtension.helperIn` changes on the
  Kotlin side. Deferred from the phase-6 review: unverifiable without the user's identity.
- **D35** Phase-6 checks that need the user's identity or Mac: Developer ID signing, notarization
  (keychain profile or API key), the extension activation, SMAppService registration, the login
  launch and toggle-off in a copy started at login, the stable takeover of the Electron `.mainApp`
  item (and whether the helper may unregister `.mainApp` for the bundle), the rollbacks, mDNS of the
  packaged app: `docs/final-test-plan.md`.
- **D36** Only an arm64 DMG was built; an x86_64 (or universal) DMG needs an x86_64 JDK for jpackage
  / jlink and a separate AppCDS dump (archives are per-arch).
- **D37** Whether the AppCDS archive maps under a Developer ID hardened runtime, and whether the
  4.8 s first start from a freshly mounted DMG repeats on the first launch of the installed,
  notarized app (Gatekeeper's first assessment).
- **D38** Windows PowerShell behaviour the phase-7 review fixed by reading, never run: CLIXML stderr
  decoding (`PowerShellErrors`), UAC "No" as `Win32Exception` 1223 through `Process.Start` /
  `runas`, `[Console]::OutputEncoding` under `CREATE_NO_WINDOW`, netsh accepting `new action=allow
  profile=private,domain` on `name=all program=…` and `delete rule name=all dir=in program=…`.
  Check on a PC (`final-test-plan.md` D3). Also: every edge runs `powershell.exe -NoProfile
  -NonInteractive -ExecutionPolicy Bypass -EncodedCommand …` (the clipboard reader every 2 s while a
  phone watches), a pattern EDR / Defender for Endpoint flags; ship the scripts as Authenticode-signed
  `.ps1` files in the app image and run them with `-File` (no Base64, and Bypass can go).
- **D39** Windows screen readers: the Java Access Bridge (`jdk.accessibility`, turned on by
  `WindowsAccessBridge`) is unverified with NVDA / JAWS; Narrator does not read Java apps at all
  (`final-test-plan.md` D5 "Screen readers").
