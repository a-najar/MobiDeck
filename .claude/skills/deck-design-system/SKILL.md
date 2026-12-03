---
name: deck-design-system
description: MobiDeck's custom, Material-free Compose Multiplatform design system (DeckTheme, module :shared:designsystem, Android + iOS + desktop) with a handheld-gaming-console look. Use whenever building or changing any UI in MobiDeck — screens, components, colours, typography, spacing, icons, focus/press feedback — or reviewing UI code. Covers the token model, the component catalogue, how to add a component, and the hard "no Material" rule.
---

# Deck design system — MobiDeck

MobiDeck does **not** use Material Design at any layer. The UI is built on Compose
`foundation` + `ui` only, with our own theme, components, icons and interaction feedback,
following the custom-design-system pattern in
https://developer.android.com/develop/ui/compose/designsystems/custom.

Visual language: a handheld gaming console UI — layered near-black blue-slate surfaces,
one vivid blue accent, tight corners, uppercase section labels, focus shown as a white ring
with blue glow plus a slight scale-up, shoulder-button tabs (L1/R1) and a button-hint footer
(Ⓐ Select Ⓑ Back). It's *inspired by* console UIs; never copy a vendor's logo, font
(no Motiva Sans) or artwork.

## 1. Hard rules (machine-enforced)

| Rule | Enforced by |
|---|---|
| No `androidx.compose.material*` artifact on any classpath | `configurations.configureEach { exclude(...) }` in the root `build.gradle.kts` (every subproject, every target). Imports fail to compile |
| No Material imports, no `Theme.Material*` XML parent | `NoMaterialTest` (`:shared:designsystem` androidHostTest; scans every `*Main` source set) |
| Text/surface colour roles meet WCAG AA | `DeckColorsContrastTest`. **Fix the token, never lower the threshold** |

Consequences: no `MaterialTheme`, `Scaffold`, `Text`, `Button`, `Icon`, `Switch`, `Card`,
`ripple`, `Icons.Default.*`, `Surface`, `LocalContentColor` from Material. Use the Deck
equivalents below. If you need something that doesn't exist, **build a Deck component**
(section 5). Don't add the dependency back.

## 2. Where things live

The design system is its own Compose Multiplatform module, `:shared:designsystem`
(android, iOS, desktop JVM), under
`shared/designsystem/src/commonMain/kotlin/dev/youdroid/mobideck/designsystem/`. The catalog and
every screen live in `:shared:app` (`shared/app/src/commonMain/kotlin/dev/youdroid/mobideck/ui/`).

```
designsystem/                                  (:shared:designsystem, commonMain)
  theme/       DeckColors, DeckTypography, DeckShapes, DeckDimens (spacing/sizes/motion),
               DeckTheme (CompositionLocals + `object DeckTheme` accessors)
  foundation/  DeckIndication: press / hover / focus feedback, replaces the ripple
  icon/        DeckIcons: our own 24×24 line icons (ImageVector)
               DeckSymbols: the PROTOCOL v1.3 named key icons — deckSymbol(name), DECK_SYMBOL_NAMES
  component/   DeckText, DeckIcon, DeckSurface, DeckDivider, DeckButton, DeckIconButton,
               DeckToggle, DeckListRow, DeckToggleRow, DeckSectionHeader, DeckTile,
               DeckTabs, DeckGlyph, DeckHintBar, DeckScaffold, DeckTopBar,
               DeckKey, DeckKeyPlaceholder (remote-deck keys; content scales with key size),
               DeckKeyStateDecor (internal: v1.4 gauge / badge / LED layer of DeckKey),
               DeckPageIndicator (page dots), DeckFolderBar (open-folder back + breadcrumb),
               DeckTextField, DeckCodeField,
               DeckSpinner, DeckBanner, DeckProgressBar (v1.6 transfers)
               DeckNavRail (desktop companion section rail; pointer-first, not used on phones)
ui/catalog/    (:shared:app, commonMain) DesignSystemCatalog: living showcase of every component (preview-only now;
               the app starts on ui/remote/RemoteDeckRoute)
```

`designsystem/` must never import from `ui/` or any feature package. It's a leaf library, and it
stays free of Android-only APIs (it must compile for iOS and the desktop JVM target).

## 3. Tokens: always read through `DeckTheme`

```kotlin
DeckTheme.colors.surfaceRaised   DeckTheme.typography.label   DeckTheme.shapes.large
DeckTheme.spacing.lg             DeckTheme.sizes.minTouchTarget   DeckTheme.motion.focusScale
```

- **Colours are roles, not hues.** Depth order: `background → surface → surfaceRaised →
  surfaceHigh`. Text: `textPrimary`, `textSecondary`, `textMuted` (muted only on
  background/surface). One `accent` for selection/primary actions. `DeckPalette` is
  `internal` on purpose; screens never touch raw hex.
- **No raw `Color(0x…)`, `.sp`, or `.dp` in screens.** Add a token if one is missing.
  The only allowed literals are in `designsystem/theme/`. Exception: **user content**, such as
  the per-key background colour a desktop profile sends to `DeckKey`. That is data, not
  styling — and it is rendered *calmly* (see section 6), never as a key fill.
- **Dark only.** The console look is dark by design; `DeckColors.Dark` is the single
  scheme. A light scheme would be a new `DeckColors` instance + contrast tests, not ad-hoc
  overrides.
- Type scale has 8 roles (`display, title, heading, body, bodyStrong, label, sectionLabel,
  caption`). If a screen wants a ninth, question the screen first.
- Spacing is a 4dp scale (`xxs 2 … xxl 32`).

Token locals are `staticCompositionLocalOf` (rarely change, cheap reads). Content colour
and text style are `compositionLocalOf` (`LocalDeckContentColor`, `LocalDeckTextStyle`,
internal) because they change per surface. Components set them via `ProvideDeckContent`,
so `DeckText` inside a primary button is automatically `onAccent`.

## 4. Interaction & focus: the heart of the look

- `DeckTheme` installs `DeckIndication` as `LocalIndication`. Every `clickable` /
  `toggleable` / `selectable` gets: **press** = dark dim, **hover** = light lift,
  **focus** = white ring + accent glow on the element's shape.
- Components pass `indication = rememberDeckIndication(shape)` so the ring follows their
  shape. **Do not `clip()` before the clickable.** It cuts the outer half of the ring.
  Shape the background with `background(color, shape)` instead, and clip only inner
  content such as tile art.
- Tiles additionally **scale up** on focus/hover (`DeckMotion.focusScale`), read inside
  `graphicsLayer {}` so the animation never recomposes. Give tile rows vertical padding so
  the scaled tile and glow aren't clipped.
- **D-pad / keyboard / gamepad navigation is first-class.** Every interactive element must
  be focusable (the foundation modifiers do this) and show visible focus. Test with a
  keyboard (`adb shell input keyevent KEYCODE_DPAD_DOWN`) or the emulator D-pad.
- Rows that toggle use `DeckToggleRow`: **one** focus stop, `Role.Switch`; the inner
  `DeckToggle(onCheckedChange = null)` is visual only.
- Min touch target `DeckTheme.sizes.minTouchTarget` (48dp) for everything interactive,
  even when the visual is smaller (see `DeckToggle`, `DeckGlyph`).
- **Haptics = a mechanical key deck.** Never call `LocalHapticFeedback`; use
  `LocalDeckHaptics` (`designsystem/foundation/DeckHaptics.kt`). Pressable keys call
  `DeckPressHaptics(interactionSource, enabled)`: click on press, lighter click on release.
  Sliders fire `Detent` (every step, never finer than 5 %) and `Edge` at 0/100 %. Strength and
  the release click are user settings; the default local is silent (previews/tests).
- **Key gestures (v1.4).** `DeckKey(input = …)` swaps the plain click for custom input. The input
  gets the key's `MutableInteractionSource` and must emit `PressInteraction`s into it, so the key
  still sinks, dims and clicks. It also owns semantics and focus: `onClick` = tap, `onLongClick` =
  hold, and a "Double-tap" custom action. The deck uses it for hold / double-tap
  (`ui/remote/KeyGestures.kt`, timing in the pure `domain/remote/KeyGestureDecision.kt`), and only
  on keys that advertise a gesture while the desktop has the `gestures` feature. Every other key
  stays a plain clickable with no added latency. A hold fires `DeckHapticEvent.Hold` (a heavy
  click while the finger is still down) and a double-tap fires `DeckHapticEvent.DoubleTap` (two
  quick clicks), on top of the normal press/release clicks. Touch-strip items are tap only.
- Gamepad hints (`DeckHintBar`, `DeckTabs` L1/R1) must also be tappable on touch devices
  when they represent an action.

## 5. Adding a component: checklist

1. Check the catalog. Can an existing component take a parameter instead?
2. File `designsystem/component/DeckXxx.kt`, composable `DeckXxx`, `modifier: Modifier = Modifier`
   as the first optional parameter.
3. Build from `foundation`/`ui` primitives (`Box`, `Row`, `BasicText`, `clickable`,
   `toggleable`, `selectable`, `Canvas`). Every value comes from `DeckTheme`; new values become tokens.
4. Interactive → `rememberDeckIndication(shape)`, correct `Role`, ≥ 48dp target, disabled =
   `alpha(DeckTheme.motion.disabledAlpha)` + `enabled = false`.
5. Semantics: icon-only controls require a `contentDescription`, set on the clickable node itself (the icon inside is decorative, `contentDescription = null`) — VoiceOver reads a bare "button" otherwise (F22); headers use `heading()`.
6. Animate with `DeckTheme.motion` durations; read per-frame values in `graphicsLayer` /
   `offset {}` / `drawBehind` lambdas.
7. Variants are an `enum` (`DeckButtonVariant`), not boolean flags.
8. Add it to `DesignSystemCatalog` in a realistic context, and list it in section 2 above.
9. New colour role? Add a contrast assertion to `DeckColorsContrastTest`.

## 6. Icons

`DeckIcons` holds our own line icons (24×24 grid, 2px round stroke, ~3px padding),
built with `ImageVector.Builder` + `addPathNodes`. They're tinted by `DeckIcon`. Never
add `material-icons-*`. Draw the icon or bring an SVG converted to path data.

### DeckSymbols — named key icons (PROTOCOL.md v1.3)

- The names come **only** from the table in `protocol/PROTOCOL.md` § "v1.3 — named icons,
  calm colours". `DeckSymbolsTest` parses that table and fails if a name has no symbol or
  `DECK_SYMBOL_NAMES` drifts from it. New name → add it to the spec first, then draw it.
- `deckSymbol(name: String?): ImageVector?` returns the cached vector, or null for unknown
  names. Callers fall back to `glyph`, then label: `DeckKey(icon = deckSymbol(key.iconName), glyph = key.glyph, …)`.
  The domain keeps any well-formed name (`^[a-z0-9-]{1,32}$`) so a newer desktop can't break us.
- Same drawing rules as `DeckIcons` (reuse them where they fit: power, settings, search,
  home, reload, download). Line art everywhere; **solid** only for media-transport shapes
  (play, pause, stop, skip, seek) and the record / run dots, which are filled *and* stroked so
  their corners round like the lines. Keep each icon optically centred in the 24 grid.
- Review the whole set in `DeckSymbolsPreview` / the catalog's "Key icons" grid
  (`android preview render "?:shared:designsystem" --fqn=…DeckSymbolsKt.DeckSymbolsPreview`) after any change.
- **No emoji in built-in UI.** Emoji render differently per device and clash with the
  monochrome line style. Emoji survive only as a user-authored `glyph` fallback.

### Calm colours on keys

`DeckKey` always fills with `surfaceRaised` and uses theme content colours (`textPrimary`);
art precedence is `image` → `icon` → `glyph` → label. A user `background` colour is shown
only as a thin rounded accent bar (`DeckTheme.sizes.keyAccentBar`) inside the bottom edge,
null → no bar. `foreground` is ignored. Don't reintroduce coloured key fills: a deck of
saturated keys is exactly the "too many colours" problem this rule fixes.

### Live state on keys (v1.4 `keyState`)

`DeckKey` takes `caption`, `gauge`, `badge` and `lit`; `ui/remote/KeyStateFace.kt` resolves them
from the desktop's override with the pure `RemoteKey.face(override)` (`domain/remote/KeyFace.kt`):
override image → override icon → layout art; override label replaces the layout's.

- **caption**: one line in `textSecondary` under the label (CPU %, artist, date). Art shrinks to
  make room; never a second colour.
- **gauge** (0..1): a `keyAccentBar`-thin bar along the bottom edge, `accent` on a `divider`
  track. It takes the place of the user accent bar while shown.
- **badge**: count in an `accentDeep` pill with `onAccent` text at the top end, capped at "99+".
- **lit** (an "on" toggle): `surfaceHigh` fill, the icon tinted `accent`, and a small accent LED
  top-start. Off and unknown look the same as a normal key. The phone **never** flips a toggle
  itself; only the desktop's `on` lights it. Toggle keys expose "On"/"Off" as `stateDescription`.

## 7. Window / platform

- Android (`:androidApp`): `androidApp/src/main/res/values/themes.xml` uses `android:Theme.NoTitleBar` (not `Theme.Material*`) with
  `windowDrawsSystemBarBackgrounds=true` and transparent bars. Without that flag the
  old base theme blocks edge-to-edge.
- iOS (`iosApp/`): the SwiftUI host shows `:shared:app`'s `MainViewController()`; the same
  `DeckScaffold` insets handling applies, and there is no Material on that side either.
- `:androidApp`'s `MainActivity` calls `enableEdgeToEdge(SystemBarStyle.dark(TRANSPARENT), …)`; `DeckScaffold`
  paints the bars and pads by `WindowInsets.safeDrawing`.
- The `edge-to-edge` skill's Material-component advice does **not** apply here. Use its
  insets guidance with `DeckScaffold` / `windowInsetsPadding`.

## 8. The deck screen (remote-deck mode)

The connected deck is **full screen, Stream Deck style**: system bars hidden (immersive,
swipe to peek), no top bar, keys sized to the space (height-bound, up to 1.25× wider than
tall, `keyMax` cap), a `deckRail`-wide rail holding disconnect / status dot / page controls.
In landscape the rail goes **on the display-cutout side** with its items at the ends, so the
camera band holds the rail instead of wasting space beside the keys; in portrait it is a
bottom bar. Pages change by swipe (`HorizontalPager`) or the rail chevrons. Messages float
over the grid (`DeckBanner` overlay) rather than taking rows. Don't reintroduce fixed-size
key content: everything inside `DeckKey` is proportional to the key's shorter side.

**Folders (v1.4).** Folder pages (`RemotePage.hidden`) are never part of the pager or the page dots:
the pager and the rail use `profile.visiblePages`. An open folder replaces the pager (zoom in on
open, zoom out on leave, `DeckTheme.motion.contentDurationMs` / `pageAwayScale`) under a
`DeckFolderBar` whose back button is always there, so a folder is never a dead end; a folder page
without a Back key also gets one drawn in slot 0 when that slot is free. System Back leaves the
innermost folder. Navigation logic lives in `:shared:core`'s `domain/remote/DeckNavigation.kt` (pure, commonTest),
the composable in `ui/remote/FolderNavigation.kt`. A follow-app `showPage` jump animates through
the same pager scroll as the rail chevrons.

**Clipboard and snippet keys (v1.4)** are ordinary keys: the desktop gives them the `clipboard`
/ `snippet` symbols and does all the work at press time. A clipboard key's preview (≤ 24 chars)
arrives as a `keyState` **label** override and is drawn like any other override — no special
component, no extra panel. Treat that label as private user content: never log it, never put it in
a toast, notification, accessibility announcement beyond the key's own label, or saved state, and
drop it with the other overrides on each layout / disconnect. A "Clipboard" page is just a page the
desktop added to the layout.

### Trackpad & keyboard mode (v1.4)

`ui/remote/TrackpadPane.kt` replaces the deck area, so the rail stays where it is. It opens
from a rail button (the `trackpad` symbol) that only shows while the desktop advertises
`pointer` or `keyboard`. Back, or the header arrow, returns to the keys. The same rules apply as
everywhere else:

- **Calm surface.** One `surfaceRaised` pad on `shapes.large` with a muted `trackpad` symbol
  and a caption hint. Don't add grids, gradients or coloured borders.
- **Haptics.** Use `LocalDeckHaptics`, never the platform API. A tap or click plays `KeyDown`,
  a hold-to-drag plays `Grab`, and releasing the drag plays `KeyUp`.
- **Keyboard access.** `Left click` / `Right click` buttons sit under the pad so D-pad and
  keyboard users can click without gestures.
- **Special keys.** The special-key bar uses small `KeyCap`s: a lowercase text label or a
  rotated `ChevronRight` for the arrows, and every one needs a `contentDescription`. Modifiers
  are one-shot toggles, lit with `accent`. The bar scrolls sideways and has padding inside the
  scroll so focus rings aren't clipped.
- **Pure logic in `domain/remote`.** Gesture recognition (`TrackpadGestureRecognizer`), the
  acceleration curve (`PointerAcceleration`) and keyboard diffing (`RemoteTyping`) are plain
  Kotlin in `:shared:core` with commonTest tests, and the composable only feeds them events. Pointer and scroll messages
  are coalesced to 60/s or fewer in `WebSocketDeckRemote`, not in the UI.
- **Previews.** Gate IME and focus side effects on `LocalInspectionMode`, because the preview
  renderer draws a soft keyboard for any focused text field.

### Webcam mode (v1.5)

`ui/remote/WebcamPane.kt` replaces the deck area like trackpad mode (one rail mode at a time;
opening one closes the other). Its rail button (the `camera` symbol) shows only while the desktop
advertises `camera`. Header: back arrow, title, flip (`repeat` symbol). Body: one `surfaceRaised`
panel on `shapes.large` holding the live preview while streaming, otherwise a muted `camera` /
`camera-off` symbol and one sentence saying what it waits for. Footer: a polite live-region status
line ("Waiting for a Mac app to use the camera" / "Streaming to <Mac> · 30 fps") and Stop / Resume.
The camera permission is asked only here, after an explanation, never at launch. The camera is
bound only while frames are wanted; the preview view keeps the screen on by itself.

Settings that belong to the *desktop* rather than the phone go in the Deck settings panel
(`DeckSettingsPanel`) as their own section, built from existing components. Example: the v1.4
deck (profile) switcher, `ui/remote/ProfileSwitcher.kt`. It is a `DeckSectionHeader` and a
`DeckSurface` of `DeckListRow`s. The active row has `selected` semantics, the `layers` symbol and
a "Showing" label, never a coloured fill. A section is shown only when the desktop advertises the
matching feature.

Screens that act on **untrusted input**, such as a scanned `mobideck://pair` QR link, show what
will happen before doing it. `PairingLinkScreen` uses the same layout as the pairing pane. It
shows the desktop's name in a `DeckSurface`, the addresses in `caption` / `textSecondary`, and
one plain warning sentence. Ghost **Cancel** sits next to primary **Pair**, and the last error
appears as a `DeckBanner(tone = Error)`. Nothing happens until the user taps Pair.

## 9. Review checklist

- [ ] Zero `androidx.compose.material` imports; no Material-named lookalikes re-exported
- [ ] Only `DeckTheme.*` tokens in screens; no raw colours, `sp`, `dp`
- [ ] Every interactive element: Deck indication, visible focus, role, ≥ 48dp, no pre-clip
- [ ] Focus traversal works with D-pad; tile rows padded for scale + glow
- [ ] Contrast test updated for any new colour role
- [ ] Component appears in `DesignSystemCatalog`
- [ ] `./gradlew :shared:designsystem:allTests :shared:app:testAndroidHostTest :shared:app:iosSimulatorArm64Test :androidApp:lintDebug` passes (see docs/kmp-architecture.md)
