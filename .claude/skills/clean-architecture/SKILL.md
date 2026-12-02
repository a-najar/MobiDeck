---
name: clean-architecture
description: Clean Architecture for the MobiDeck Android app — layers, dependency rule, where code belongs (designsystem / ui / domain / data / platform), state management with ViewModels and UDF, and dependency injection. Use when adding features, moving code, or reviewing structure.
---

# Clean Architecture — MobiDeck

Goal: business rules don't know about Compose, Android or storage, so they're testable on
the JVM and survive a change of UI or data source. Pragmatic, not ceremonial: the app needs
the *dependency rule* and *clear seams*, not an interface for everything.

## 1. The layers

```
designsystem/  Deck theme, tokens, components, icons. Leaf library: imports nothing app-specific
ui/            Compose screens + ViewModels (state holders)       ── depends on ──▶ domain, designsystem
domain/        Models, pure logic, use cases, repository INTERFACES (Kotlin only, no android.*)
data/          Repository IMPLEMENTATIONS (network, DataStore, Room…)  ── implements ──▶ domain interfaces
platform/      Android glue: Activity, services, intents, permission checks
di/            Wiring (manual container, or Hilt when the graph grows)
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

| Concern | Layer | Where |
|---|---|---|
| Colours, type, shapes, spacing, motion | designsystem | `designsystem/theme/` (see `deck-design-system` skill) |
| Buttons, tiles, rows, tabs, hint bar, scaffold | designsystem | `designsystem/component/` |
| Press / hover / focus feedback | designsystem | `designsystem/foundation/DeckIndication` |
| Component showcase (previews) | ui | `ui/catalog/DesignSystemCatalog` |
| Remote-deck models, ports (`DeckRemote`, `DesktopDiscovery`, `PairingStore`), address parsing | domain | `domain/remote/` |
| Wire protocol v1 (JSON codec, defensive profile mapping) | data | `data/remote/RemoteProtocol`. Normative spec: `protocol/PROTOCOL.md` |
| WebSocket link, pairing handshake, reconnect back-off | data | `data/remote/WebSocketDeckRemote` (single-threaded scope: all state changes in one coroutine) |
| mDNS discovery (`_mobideck._tcp`) | data | `data/remote/NsdDesktopDiscovery` |
| Device id + per-desktop tokens (excluded from backup) | data | `data/remote/SharedPrefsPairingStore` |
| Remote screen state + intents | ui | `ui/remote/RemoteDeckViewModel` (`RemoteDeckUiState`, `RemoteDeckActions`) |
| Local-network permission, keep-screen-on, Settings intent | ui route (platform glue) | `ui/remote/RemoteDeckRoute` |
| Wiring (app-scoped remote link survives rotation) | di | `di/AppContainer`, created by `MobiDeckApplication` |
| v1.5 Webcam mode: demand/phase state machine, frame pacing + backpressure, frame sizing | domain | `domain/remote/Webcam.kt` (pure, JVM-tested) |
| Webcam mode screen state + camera permission + CameraX binding | ui | `ui/remote/WebcamViewModel`, `WebcamPane` (`WebcamRoute`), `WebcamCamera` |
| JPEG encoding of camera frames, CameraX analyzer | platform | `platform/camera/` (`JpegFrameEncoder`, `WebcamAnalyzer`) |
| Desktop companion (actions run here, Node, macOS + Windows) | separate project | `desktop-companion/` |
| Entry point, edge-to-edge setup | platform | `MainActivity` |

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

- Constructor injection everywhere. Repositories take `Context`, `CoroutineScope`, `Clock` etc. as params.
- Manual DI (`AppContainer` created in `Application.onCreate()`) is fine at this size; move to
  Hilt when the graph grows or multiple entry points need the same singletons.

## 5. Testing strategy by layer

- designsystem: JVM tests for tokens (contrast, guards); Compose UI / screenshot tests for components' states (default, focused, pressed, disabled).
- domain: JVM unit tests; fakes for repository interfaces.
- data: unit tests with fake transports / in-memory stores.
- ui: Compose UI tests on the stateless `Screen(state, …)`; screenshot tests for key states.

## 6. Smells to flag in review

- `android.*` or Compose imports in domain code.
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
