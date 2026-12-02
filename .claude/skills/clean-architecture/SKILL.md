---
name: clean-architecture
description: Clean Architecture for the MobiDeck Kotlin Multiplatform app (Android + iOS; modules :shared:core, :shared:designsystem, :shared:app, :androidApp, iosApp) — layers, dependency rule, where code belongs (designsystem / ui / domain / data / platform), state management with ViewModels and UDF, and dependency injection. Use when adding features, moving code, or reviewing structure.
---

# Clean Architecture — MobiDeck

Goal: business rules don't know about Compose, Android, iOS or storage, so they're testable in
`commonTest` (JVM, iOS simulator and desktop) and survive a change of UI or data source. Pragmatic, not ceremonial: the app needs
the *dependency rule* and *clear seams*, not an interface for everything.

## 1. The layers

```
designsystem/  Deck theme, tokens, components, icons. Leaf library: imports nothing app-specific   (:shared:designsystem)
ui/            Compose Multiplatform screens + ViewModels (state holders) ── depends on ──▶ domain, designsystem   (:shared:app)
domain/        Models, pure logic, use cases, repository INTERFACES (Kotlin only, no android.* / platform.*)   (:shared:core)
data/          Repository IMPLEMENTATIONS (network, key-value stores, okio)  ── implements ──▶ domain interfaces   (:shared:core)
platform/      Platform ports in commonMain + Android / iOS implementations (camera, permissions…)   (:shared:app)
di/            Wiring: common AppContainer + AndroidAppContainer / IosAppContainer   (:shared:app)
shells         Android: Activity, Application, foreground service (:androidApp). iOS: SwiftUI host (iosApp/)
```

**Dependency rule:** source dependencies point inward only: `ui → domain ← data`, and
`ui → designsystem`. `domain` imports nothing from `android.*`, `androidx.compose.*` or
`data`. `designsystem` imports nothing from `ui`, `domain` or `data`. If a domain class
needs time or storage, it receives it through a constructor parameter or interface.

Feature-first packaging is fine (`feature/library/{domain,data,ui}`). The rule is about the
*direction of imports*, not folder names.

**Kotlin Multiplatform modules** (full map: `docs/kmp-architecture.md`): `domain/` + `data/` live in
`:shared:core`, `designsystem/` in `:shared:designsystem`, `ui/` + `di/` + `platform/` ports in
`:shared:app`, and the Android shell (Activity, Application, foreground service) in `:androidApp`.
`commonMain` never imports `android.*`, `java.*`, `okhttp3.*` or `platform.*`: a platform need is a
port (interface) in `commonMain` with Android / iOS implementations wired in `di/`; `expect`/`actual`
only for tiny leaf utilities.

## 2. What goes where (current layout)

Paths are `module › source set › package path`. The full map is `docs/kmp-architecture.md`.

| Concern | Layer | Where |
|---|---|---|
| Colours, type, shapes, spacing, motion | designsystem | `:shared:designsystem` › commonMain › `designsystem/theme/` (see `deck-design-system` skill) |
| Buttons, tiles, rows, tabs, hint bar, scaffold | designsystem | `:shared:designsystem` › commonMain › `designsystem/component/` |
| Press / hover / focus feedback | designsystem | `:shared:designsystem` › commonMain › `designsystem/foundation/DeckIndication` |
| Component showcase (previews) | ui | `:shared:app` › commonMain › `ui/catalog/DesignSystemCatalog` |
| Remote-deck models, ports (`DeckRemote`, `DesktopDiscovery`, `PairingStore`), address parsing | domain | `:shared:core` › commonMain › `domain/remote/` |
| Wire protocol v1: message types both directions, JSON codec, pairing link | protocol | `:shared:protocol` › commonMain › `dev.youdroid.mobideck.protocol` (`RemoteProtocol`, `ClientMessage`, `ServerMessage`, `PairingUri`). Normative spec: `protocol/PROTOCOL.md`; golden fixtures `protocol/fixtures/` |
| Phone-side defensive mapping of wire messages to the domain | data | `:shared:core` › commonMain › `data/remote/RemoteProtocolMapping`, `KeyStateProtocol`, `StripProtocol` |
| WebSocket link, pairing handshake, reconnect back-off | data | `:shared:core` › commonMain › `data/remote/WebSocketDeckRemote` (single-threaded scope: all state changes in one coroutine), over the `DeckSocketFactory` port |
| WebSocket transport | data | `:shared:core` › androidMain › `OkHttpDeckSocketFactory`; ktorMain (iOS + desktop only) › `KtorDeckSocketFactory` |
| mDNS discovery (`_mobideck._tcp`) | data | `:shared:core` › androidMain › `data/remote/NsdDesktopDiscovery`; iosMain › `BonjourDesktopDiscovery` |
| Device id + per-desktop tokens (excluded from backup) | data | common `KeyValuePairingStore` over the `KeyValueStore` port; androidMain › `SharedPrefsPairingStore`; iosMain › Keychain store |
| Remote screen state + intents | ui | `:shared:app` › commonMain › `ui/remote/RemoteDeckViewModel` (`RemoteDeckUiState`, `RemoteDeckActions`) |
| Local-network permission, keep-screen-on, Settings intent | ui route + platform ports | `:shared:app` › commonMain › `ui/remote/RemoteDeckRoute`, through `platform/` ports (`PlatformPermissions`, `DisplayControl`, …) implemented in androidMain / iosMain |
| Wiring (app-scoped remote link survives rotation) | di | `:shared:app` › commonMain › `di/AppContainer`; androidMain › `AndroidAppContainer` (created by `:androidApp`'s `MobiDeckApplication`); iosMain › `IosAppContainer` |
| v1.5 Webcam mode: demand/phase state machine, frame pacing + backpressure, frame sizing | domain | `:shared:core` › commonMain › `domain/remote/Webcam.kt` (pure, commonTest) |
| Webcam mode screen state + camera permission + camera binding | ui | `:shared:app` › commonMain › `ui/remote/WebcamViewModel`, `WebcamPane` (`WebcamRoute`); `platform/camera/WebcamCamera` port |
| JPEG encoding of camera frames, CameraX analyzer / AVFoundation capture | platform | `:shared:app` › androidMain › `platform/camera/` (`JpegFrameEncoder`, `WebcamAnalyzer`); iosMain › `platform/camera/IosWebcamCamera` |
| Desktop companion (actions run here, Node, macOS + Windows) | separate project | `desktop-companion/` (shipping); Kotlin replacement in progress: `:desktop:server` + `:desktopApp`, see `docs/desktop-compose-plan.md` |
| Android entry point, edge-to-edge setup | shell | `:androidApp` › `MainActivity` |
| iOS entry point | shell | `iosApp/` (SwiftUI) hosting `:shared:app` › iosMain › `MainViewController()` (framework `MobiDeckShared`) |

**Remote-deck trust rule:** the phone never sends commands. It sends "key X pressed", and
the desktop owns what keys do. Never add a message that carries an action, a URL or a
script from the phone. Protocol changes go to `protocol/PROTOCOL.md` first, then to both sides.

Extend this table as features land. It's the map agents use to put code in the right place.

## 3. State management: Unidirectional Data Flow

- Each screen has **one** ViewModel exposing `val state: StateFlow<ScreenState>` (immutable data class) and
  functions for intents (`onTabSelected(...)`, `onInstall(...)`).
- Composables: `Screen(state, onIntent…)`, stateless and previewable. A thin `ScreenRoute` collects the VM.
- ViewModels combine repository flows into screen state and own coroutines (`viewModelScope`).
- Pure UI element state (selected tab, expanded panel) may stay in `rememberSaveable` in the screen.
- One-shot events (toast, navigate) via a `Channel`/`SharedFlow` or state flags consumed by the UI.

## 4. Dependency injection

- Constructor injection everywhere. Repositories take their stores, `CoroutineScope`, `Clock` etc. as params
  (platform types such as `Context` only in androidMain implementations).
- Manual DI is fine at this size: the common `AppContainer` takes its platform pieces as ports;
  `AndroidAppContainer` (created in `:androidApp`'s `Application.onCreate()`) and `IosAppContainer`
  supply them. Move to a DI library when the graph grows or multiple entry points need the same singletons.

## 5. Testing strategy by layer

Tests sit next to their source set: `commonTest` (runs on Android host JVM, iOS simulator and,
in core/designsystem, desktop), `androidHostTest`, `iosTest`. Shared fakes live in
`shared/core/src/testFixtures/kotlin`.

- designsystem: commonTest for tokens (contrast, guards); Compose UI / screenshot tests for components' states (default, focused, pressed, disabled).
- domain: commonTest unit tests; fakes for repository interfaces.
- data: unit tests with fake transports / in-memory stores; platform implementations in androidHostTest / iosTest.
- ui: Compose UI tests on the stateless `Screen(state, …)`; screenshot tests for key states.

## 6. Smells to flag in review

- `android.*`, `platform.*` or Compose imports in domain code; Android-only APIs in `:shared:core` or
  `:shared:designsystem` (both must also compile for the `desktop` JVM target).
- Feature code inside `designsystem/`, or `designsystem/` importing a feature.
- Screens styling themselves with raw values instead of `DeckTheme` tokens, or re-implementing a component that exists.
- A composable that creates repositories, reads storage, or launches intents itself.
- Business rules duplicated in UI.
- Any `androidx.compose.material*` usage (build-excluded; a workaround to sneak it in is a blocker).
- Network access without the `ACCESS_LOCAL_NETWORK` gate (target 37 + Android 17 blocks LAN traffic silently).
- Logging or backing up pairing tokens.

## 7. Migration guidance (incremental, never big-bang)

1. Extract pure logic first (it's free to test).
2. Introduce a ViewModel per screen; move flow collection and derived logic out of composables.
3. Put repository interfaces in domain; keep implementations where they are, then move.
Each step must build and pass tests on its own.
