---
name: clean-code
description: Clean-code rules for Kotlin + Compose Multiplatform (Jetpack Compose on Android, Compose on iOS) in MobiDeck. Use when writing, refactoring or reviewing any Kotlin/Compose code here — naming, function size, state handling, error handling, coroutines, comments, and Compose-specific hygiene with the Deck design system.
---

# Clean Code — Kotlin & Jetpack Compose (MobiDeck)

Code is read far more than it is written. Optimise for the next person (or agent) who opens the file.
Each rule has a **why**. Apply the why, not the letter, when they conflict.

## 1. Naming
- Names say *what it is / what it does*, in domain words: `selectedTab`, `recentTiles`, `downloadQueue`. Avoid `data`, `helper`, `mgr`, `tmp`.
- Booleans read as questions: `isFocused`, `hasUpdate`, `wifiOn`.
- Units in the name when a number has one: `durationMs`, `sizeBytes`, `timeoutMs`. (*Why:* unit mix-ups are silent bugs.)
- Composables are nouns (`DeckTile`, `RecentShelf`); event lambdas are `onX` (`onSelect`, `onCheckedChange`); state holders are `XState` / `XRepository` / `XStore`.
- Design-system components are prefixed `Deck` (`DeckButton`). Feature composables are not.
- No abbreviations except universal ones (`id`, `url`, `ui`, `api`).

## 2. Functions
- One job, one level of abstraction. If you need "and" to describe it, split it.
- Aim for ≤ 30 lines for plain functions, ≤ 60 for a composable. A composable over ~80 lines almost always hides 2–3 child composables.
- ≤ 4 parameters for plain functions. More → a small `data class` or a state holder. (Composables may take more, but group related callbacks into an `Actions` class.)
- No boolean "mode" parameters that switch behaviour wholesale. Prefer an `enum` variant (`DeckButtonVariant`) or pass the behaviour (`onClick: (() -> Unit)?`).
- Pure where possible: calculations take inputs and return values, no hidden I/O. Pure code is trivially unit-testable.

## 3. Kotlin idioms
- Prefer `val`, immutable `data class`es and read-only collection types in APIs (`List`, not `MutableList`).
- Use `sealed interface` / `enum` for closed sets of states, not strings or int codes.
- Null means "unknown / not available", never "error". Errors are exceptions or a `Result`/sealed type.
- `!!` is banned outside tests. Use `?:`, `requireNotNull(x) { "why" }`, or restructure.
- `runCatching` only around genuinely fallible platform calls, and never swallow `CancellationException` (rethrow it).
- Extension functions for small, obvious helpers; not for business logic that belongs to a class.
- Magic numbers become named constants with units: `private const val SYNC_INTERVAL_MS = 30_000L`.

## 4. Coroutines & threading
- Never block the main thread: disk, network and image decoding go to `Dispatchers.IO` (or `Default` for CPU work).
- Structured concurrency only: launch from `viewModelScope`/`lifecycleScope`/an injected `CoroutineScope`. No `GlobalScope`.
- Every long-running loop checks `isActive` (or uses suspending calls) and has a back-off on failure.
- Expose state as `StateFlow` (read-only) backed by a private `MutableStateFlow`.

## 5. Jetpack Compose hygiene
- **No Material.** Use the Deck design system (`.claude/skills/deck-design-system/SKILL.md`). Material is excluded from the build; don't try to add it back.
- **State hoisting:** composables receive state + events; they don't reach into singletons/services.
- **Stability:** parameters should be stable (immutable data classes, `@Immutable` token classes, lambdas). Unstable params (e.g. `MutableList`, classes with `var`) cause needless recomposition.
- `remember` expensive work keyed on its real inputs; `derivedStateOf` for values computed from frequently-changing state.
- Read fast-changing state (scroll, drag offset, animation, focus scale) inside `graphicsLayer {}` / `drawBehind {}` / `offset {}` lambdas to skip recomposition.
- `collectAsStateWithLifecycle()` over `collectAsState()` for flows from repositories.
- `LaunchedEffect` keys must be the values the effect depends on; `rememberUpdatedState` for callbacks used inside long-lived effects/pointer handlers.
- No side effects in composition.
- Every visual value comes from `DeckTheme`: colours, type, shapes, spacing, sizes, motion. No raw `Color(0xFF…)`, `sp` or `dp` in screens.
- User-facing text lives in `:shared:app`'s `commonMain/composeResources/values/strings.xml` (`stringResource(Res.string.…)`), not string literals. Only strings the `:androidApp` shell reads stay in `shared/app/src/androidMain/res`.
- Touch targets ≥ `DeckTheme.sizes.minTouchTarget` (48dp). Icon-only controls need a `contentDescription`. Everything interactive must show focus for D-pad/keyboard users.

## 6. Error handling
- Fail loud in development, degrade gracefully in production. Catch at the boundary (repository / transport), map to a user-meaningful state, log with context.
- Don't catch `Exception` in the middle of logic just to continue. Catch the specific exception you can handle.
- User-facing messages are plain language with a next step ("Couldn't refresh. Check your connection and try again.").

## 7. Comments & docs
- Comment **why**, not what. Non-obvious decisions and platform quirks deserve a comment.
- KDoc on public classes and non-obvious public functions (every `Deck*` component has one). No commented-out code; no `TODO` without an owner/ticket.

## 8. Files & structure
- One main concept per file; file named after it. Files over ~400 lines are a signal to split.
- `designsystem/` (`:shared:designsystem`) is a leaf: it never imports from `ui/` or features. Features group by feature, not by type.
- Module map: domain + data in `:shared:core`, screens/ViewModels/DI in `:shared:app`, Android shell in `:androidApp`, iOS host in `iosApp/` (see `docs/kmp-architecture.md`). Shared code goes in `commonMain`; a platform need is a port with Android / iOS implementations, not an Android import.
- No dead code, unused params, unused imports or leftover debug values.

## 9. Testing
- Pure logic (parsers, calculators, state machines, design tokens) has unit tests in `commonTest` (they run on the JVM and on the iOS simulator).
- Tests are named for behaviour: `` `muted text meets AA on background and surface` ``.
- Inject time (`now: Long`) and I/O so logic is testable without Android or iOS.

## Review checklist (quick)
- [ ] Names carry meaning and units
- [ ] No function/composable doing 3 jobs; no file > ~400 lines without reason
- [ ] No `!!`, no swallowed `CancellationException`, no main-thread I/O
- [ ] No Material; composables hoisted, stable params, `DeckTheme` tokens only, ≥48dp targets, visible focus
- [ ] Magic numbers named; comments explain why
- [ ] Pure logic covered by tests
