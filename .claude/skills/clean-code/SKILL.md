---
name: clean-code
description: Clean-code rules for Kotlin + Jetpack Compose in this project. Use when writing, refactoring or reviewing any Kotlin/Compose code here — naming, function size, state handling, error handling, coroutines, comments, and Compose-specific hygiene.
---

# Clean Code — Kotlin & Jetpack Compose

Code is read far more than it is written. Optimise for the next person (or agent) who opens the file.
Each rule has a **why** — apply the why, not the letter, when they conflict.

## 1. Naming
- Names say *what it is / what it does*, in domain words: `fuelStats`, `nearestMosque`, `dueInKm` — not `data`, `helper`, `mgr`, `tmp`.
- Booleans read as questions: `isMoving`, `hasAccess`, `overLimit`, `currencyIsAuto`.
- Units in the name when a number has one: `distanceM`, `speedKmh`, `timeoutMs`, `tankL`. (*Why:* unit mix-ups are silent bugs.)
- Composables are nouns (`DockApps`, `PrayerChip`); event lambdas are `onX` (`onDismiss`, `onDrop`); state holders are `XState` / `XRepo` / `XStore`.
- No abbreviations except universal ones (`id`, `url`, `obd`, `gps`, `dtc`).

## 2. Functions
- One job, one level of abstraction. If you need "and" to describe it, split it.
- Aim for ≤ 30 lines for plain functions, ≤ 60 for a composable. A composable over ~80 lines almost always hides 2–3 child composables.
- ≤ 4 parameters for plain functions. More → a small `data class` or a state holder. (Composables may take more, but group related callbacks into an `Actions` class.)
- No boolean "mode" parameters that switch behaviour wholesale (`organizing: Boolean` that changes what tap does is a smell — prefer passing the behaviour, e.g. `onTap`).
- Pure where possible: calculations (`fuelStats`, `PrayerTimes.next`, `Dtc.parseMode03`) take inputs and return values, no hidden I/O. Pure code is trivially unit-testable.

## 3. Kotlin idioms
- Prefer `val`, immutable `data class`es and read-only collection types in APIs (`List`, not `MutableList`).
- Use `sealed interface` / `enum` for closed sets of states (`ObdState`), not strings or int codes.
- Null means "unknown / not available", never "error". Errors are exceptions or a `Result`/sealed type.
- `!!` is banned outside tests. Use `?:`, `requireNotNull(x) { "why" }`, or restructure.
- `runCatching` only around genuinely fallible platform calls, and never swallow `CancellationException` (rethrow it).
- Extension functions for small, obvious helpers (`Location.speedKmhOrNull()`); not for business logic that belongs to a class.
- Magic numbers become named constants with units: `private const val CAMERA_LOOKAHEAD_M = 600`.

## 4. Coroutines & threading
- Never block the main thread: disk, network, Geocoder, Bluetooth, package-manager icon loading go to `Dispatchers.IO` (or `Default` for CPU work).
- Structured concurrency only: launch from `viewModelScope`/`lifecycleScope`/an injected `CoroutineScope`. No `GlobalScope`.
- Every long-running loop checks `isActive` (or uses suspending calls) and has a back-off on failure.
- Expose state as `StateFlow` (read-only) backed by a private `MutableStateFlow`.
- Polling intervals and timeouts are named constants.

## 5. Jetpack Compose hygiene
- **State hoisting:** composables receive state + events; they don't reach into singletons/services. A composable that takes an `AppServices` god-object is untestable — pass the few values it needs.
- **Stability:** parameters should be stable (immutable data classes, `List` from kotlinx immutable or treated as immutable, lambdas). Unstable params (e.g. `MutableList`, classes with `var`) cause needless recomposition.
- `remember` expensive work keyed on its real inputs; `derivedStateOf` for values computed from frequently-changing state.
- Read fast-changing state (scroll, drag offset, animation) inside `graphicsLayer {}` / `drawBehind {}` / `offset {}` lambdas to skip recomposition.
- `collectAsStateWithLifecycle()` over `collectAsState()` for flows from repositories (stops collecting when not visible).
- `LaunchedEffect` keys must be the values the effect depends on; `rememberUpdatedState` for callbacks used inside long-lived effects/pointer handlers.
- No side effects in composition (no I/O, no `prefs.edit()` in a composable body).
- Every visual value comes from the theme (`ui/theme`): colours, type, shapes, spacing. No raw `Color(0xFF…)` or ad-hoc `sp` in screens.
- Touch targets ≥ 48dp (in-car: prefer ≥ 56dp). Icons that act need `contentDescription`.

## 6. Error handling
- Fail loud in development, degrade gracefully in the car: a launcher must never crash the home screen. Catch at the boundary (repository / transport), map to a user-meaningful state ("OBD: car not answering"), log with context.
- Don't catch `Exception` in the middle of logic just to continue — catch the specific exception you can handle.
- User-facing messages are plain language with a next step ("Pair the OBD dongle in the car's Bluetooth app (PIN 1234)").

## 7. Comments & docs
- Comment **why**, not what. Hardware quirks, protocol facts and non-obvious decisions deserve a comment (e.g. "this NWD firmware launches HOME from `persist.nwd.launcher.default`").
- KDoc on public classes and non-obvious public functions. No commented-out code; no `TODO` without an owner/ticket.

## 8. Files & structure
- One main concept per file; file named after it. Files over ~400 lines are a signal to split (by feature or by component).
- Group by feature (`obd/`, `car/`, `prayer/`, `road/`, `media/`, `ui/…`), not by type.
- No dead code, unused params, unused imports or leftover debug values.

## 9. Testing
- Pure logic (parsers, calculators, state machines) has unit tests: `Dtc.parseMode03`, `CarLog.fuelStats`, `PrayerTimes`, `parseMaxspeed`, `AppOrderStore.arrange`.
- Tests are named for behaviour: `fuelStats needs two full fills before reporting consumption`.
- Inject time (`now: Long`) and I/O so logic is testable without Android.

## Review checklist (quick)
- [ ] Names carry meaning and units
- [ ] No function/composable doing 3 jobs; no file > ~400 lines without reason
- [ ] No `!!`, no swallowed `CancellationException`, no main-thread I/O
- [ ] Composables hoisted, stable params, theme tokens only, ≥48dp targets
- [ ] Magic numbers named; comments explain why
- [ ] Pure logic covered by tests
