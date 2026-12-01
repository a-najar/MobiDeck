---
name: clean-architecture
description: Clean Architecture for this Android launcher — layers, dependency rule, where code belongs (UI / domain / data / platform), state management with ViewModels and UDF, dependency injection, and how to keep hardware-specific code (car head unit, OBD, GOC Bluetooth) behind interfaces. Use when adding features, moving code, or reviewing structure.
---

# Clean Architecture — AutoLauncher

Goal: business rules (fuel math, prayer times, trouble-code meaning, speed-limit matching) don't know
about Compose, Android, Bluetooth or SharedPreferences — so they're testable on the JVM and survive a
change of UI, storage or hardware. Pragmatic, not ceremonial: a 5k-line app needs the *dependency
rule* and *clear seams*, not 40 interfaces.

## 1. The layers

```
ui/        Compose screens + ViewModels (state holders)          ── depends on ──▶ domain
domain/    Models, pure calculators, use cases, repository INTERFACES (Kotlin only, no android.*)
data/      Repository IMPLEMENTATIONS: prefs/DataStore, Overpass HTTP, LocationManager, MediaSession,
           OBD transports (Classic / BLE / GOC socket)              ── implements ──▶ domain interfaces
platform/  Android glue: Activity, NotificationListenerService, intents, permission checks
di/        Wiring (manual container or Hilt)
```

**Dependency rule:** source dependencies point inward only — `ui → domain ← data`. `domain` imports
nothing from `android.*`, `androidx.compose.*`, or `data`. If a domain class needs time, location or
storage, it receives it through a constructor parameter or interface.

Feature-first packaging inside that: `feature/obd/{domain,data,ui}`, `feature/fuel/…`, `feature/dock/…`
is fine — the rule is about *direction of imports*, not folder names.

## 2. What goes where (this project — current layout)

| Concern | Layer | Where |
|---|---|---|
| L/100 km, range, next fill-up | domain (pure) | `domain/car/FuelCalculator` |
| Shared derived streams (speed/driving, fuel stats) | domain use case | `domain/usecase/ObserveSpeedUseCase`, `ObserveFuelStatsUseCase` |
| Persist trip/fuel/service log | data | `CarLogRepository` ← `SharedPrefsCarLogRepository` |
| ELM327 protocol, PID decoding | data (transport I/O) | `data/obd/Elm327` over an `ObdTransport`; DTC meaning in `domain/obd/Dtc` |
| Which transport (GOC socket vs Classic vs BLE) | data | `ObdTransportFactory`, used only by `BluetoothObdRepository` |
| How the car is reached (and reconnect rules) | data | `ObdLink`: `CarBluetoothLink` (GOC daemon quirks), `AndroidBluetoothLink`, `DemoLink`; shared poll loop + UI requests in `ObdSession` |
| Prayer time maths, speed-limit matching | domain (pure) | `domain/prayer/PrayerTimes`, `domain/road/RoadMatcher`; Overpass fetch is `data/road` |
| Dock & drawer order | domain rule + data store | `domain/apps/DockOrder`; `DockRepository`, `AppOrderRepository` |
| NWD head unit: wires, calls, MCU volume | data | `NwdHeadUnitRepository`, `NwdCallRepository`, `DeviceVolumeRepository` |
| Screen state, user intents | ui | `HomeViewModel`, `AppsViewModel`, `CarViewModel` (constructor-injected, `Factory` in companion) |
| Snackbar messages | ui state (not events) | `ui/common/UserMessages` queue; UI calls `onMessageShown(id)` |
| Overlay state (drawer, car sheet, organize) | ui element state | `rememberSaveable` in `HomeRoute`; Back via `BackHandler`, HOME via `addOnNewIntentListener` |
| Leave the launcher (maps, settings, app info) | platform | `ExternalNavigator` ← `IntentNavigator` |
| Wiring | di | `di/AppContainer` (manual DI, process lifetime) |

Every data source sits behind an interface; tests use the fakes in `test/.../testing/Fakes.kt`.
Keep `MainActivity` and `media.MediaListener` at their class names — the car's HOME role and
notification access are granted to those names.

## 3. State management — Unidirectional Data Flow

- Each screen has **one** ViewModel exposing `val state: StateFlow<ScreenState>` (immutable data class) and
  functions for intents (`onDockReorder(...)`, `onAddFuel(...)`).
- Composables: `Screen(state, onIntent…)` — stateless, previewable. A thin `ScreenRoute` collects the VM.
- ViewModels combine repository flows (`combine(...)`) into screen state; they own coroutines
  (`viewModelScope`) and survive configuration changes. **Not** the Activity, not composables.
- One-shot events (toast, navigate) via a `Channel`/`SharedFlow` or state flags consumed by the UI.
- Avoid passing a service locator (`AppServices`) into composables — that couples the whole UI to all data.

## 4. Dependency injection

- Constructor injection everywhere. Repositories take `Context`, `CoroutineScope`, `Clock` etc. as params.
- Manual DI is fine at this size: one `AppContainer` created in `Application.onCreate()` (not in
  `Activity.onCreate()` — services that outlive the activity, like trip logging and OBD, belong to the app
  process lifetime or a foreground `Service`).
- Hilt when the graph grows or multiple entry points (Service, Receiver, Activity) need the same singletons.

## 5. Boundaries for hardware & vendor quirks

The car head unit is unusual (GOC Bluetooth daemon, NWD firmware props, 32-bit, 2 GB RAM). Keep every quirk
behind an interface with a plain implementation for normal devices:
- `ObdTransport` (Classic / BLE / GOC local socket) — chosen by a factory, never by UI code.
- `HomeAppSetter`, `BluetoothCapabilities` — vendor-specific behaviour isolated in one class each.
This keeps the domain and UI testable on the emulator and portable to another head unit.

## 6. Lifetimes (critical for a launcher)

- A launcher Activity can be recreated at any time. Anything that must keep running while another app is in
  front (trip computer, OBD polling, fuel-fill detection) must not live in the Activity: put it in an
  app-scoped container (+ foreground service if it must survive process pressure).
- UI-only work (map, animations, Overpass lookups for the visible screen) pauses when not resumed.

## 7. Testing strategy by layer

- domain: JVM unit tests, no mocks needed for pure functions; fakes for repository interfaces.
- data: unit tests with fake transports / in-memory prefs; parsing tests with recorded ELM327 responses.
- ui: Compose UI tests on the stateless `Screen(state, …)`; screenshot tests for key states.

## 8. Smells to flag in review

- `android.*` or Compose imports in a calculator/parser/model.
- A composable that creates repositories, reads SharedPreferences, or launches intents itself.
- An Activity that owns business loops (`while(true) { carLog.tick() }`).
- God objects (`AppServices` passed everywhere; 500-line screen files mixing 6 features).
- Business rules duplicated in UI (e.g. alert thresholds computed inside a composable).
- Hardware selection (`if (GocSppTransport.available())`) leaking outside the data layer.

## 9. Migration guidance (incremental, never big-bang)

1. Extract pure logic first (it's free to test): fuel stats, alert rules, dock ordering.
2. Introduce a ViewModel per screen; move `collectAsState` + derived logic out of composables.
3. Move app-lifetime work (trip tick, OBD) from `MainActivity` into the app container / a service.
4. Put repository interfaces in domain; keep implementations where they are, then move.
Each step must build and pass tests on its own.
