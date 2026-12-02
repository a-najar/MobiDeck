# MobiDeck desktop window redesign: tabs, layout, tokens

Everything below comes from reading `index.html`, `styles.css`, all renderer modules, `main.ts` and `preload.cts`. I did not launch the app.

Files read (all absolute):
- /Users/ahmadnajar/WebstormProjects/droid-remote-config/MobiDeck/desktop-companion/app/renderer/index.html
- /Users/ahmadnajar/WebstormProjects/droid-remote-config/MobiDeck/desktop-companion/app/renderer/styles.css
- /Users/ahmadnajar/WebstormProjects/droid-remote-config/MobiDeck/desktop-companion/app/renderer/renderer.ts
- /Users/ahmadnajar/WebstormProjects/droid-remote-config/MobiDeck/desktop-companion/app/renderer/clipboard.ts, folders.ts, multistep.ts, profiles.ts, relay.ts, remote-input.ts, webcam.ts, pairing-qr.ts, icons.ts
- /Users/ahmadnajar/WebstormProjects/droid-remote-config/MobiDeck/desktop-companion/app/main.ts (window at lines 540–560; dev-capture selectors at lines 750–940)
- /Users/ahmadnajar/WebstormProjects/droid-remote-config/MobiDeck/desktop-companion/scripts/copy-renderer-assets.ts (copies only `index.html`, `styles.css` and the logo)

Environment facts that shape the spec:
- Electron 45 (Chromium 140). `:has()`, container queries, `color-mix()` and `align-items: safe center` are all available.
- The CSP is `style-src 'self'`. That means no `style="…"` attributes and no `<style>` blocks. Setting styles from JS through `el.style.x` (CSSOM) still works.
- `font-src 'none'` means system fonts only.
- **There is no light variant today.** `:root` sets `color-scheme: dark` and there is no `prefers-color-scheme` rule. This matches the phone design system, which is dark only. The spec keeps the app dark only but sends every colour through tokens, so a light theme later is just one token block. It also adds `forced-colors` support (Windows High Contrast), which is the real way this window gets shown "light" today.

---

## 1. Information architecture

### 1.1 Shell (always visible)

```
┌ app-header (48px) ─────────────────────────────────────────────────────────────┐
│ [logo24] MobiDeck  “Studio Mac”(ellipsis)      [● 2 connected]  Deck [Main ▾][⚙]│
├ app-tabs (40px, role=tablist) ─────────────────────────────────────────────────┤
│ ▦ Deck  ▭ Touch strip  ☐ Phones  ⇄ Transfer •  ◉ Webcam  ⚙ Settings (!)         │
├ #problem (global critical banner, only when the companion is not running) ─────┤
│ main.app-panels → exactly one visible tabpanel, which scrolls by itself        │
└────────────────────────────────────────────────────────────────────────────────┘
```

**Header contents:**
- App name.
- `#server-name` (ellipsis plus `title`).
- `#status` pill, which reads "Starting… / Not running / Running / N connected".
- Active deck switcher: a new `#deck-switcher` `<select>` with a visible "Deck" label.
- `#deck-manage`, a ghost icon button that jumps to Settings › Decks.

**Tabs.** Each tab has a 16px icon from `iconSvg()` plus a label. Labels are never icon-only. Shortcuts are fixed and never renumber.

| # | Tab id (button / panel) | Label | Icon (`icons.ts`) | Shortcut |
|---|---|---|---|---|
| 1 | `#tab-deck` / `#deck-view` (ids kept) | Deck | `grid` | ⌘/Ctrl+1 |
| 2 | `#tab-strip` / `#strip-view` (ids kept) | Touch strip | `fn` | ⌘/Ctrl+2 |
| 3 | `#tab-phones` / `#phones-view` | Phones | `phone` | ⌘/Ctrl+3 |
| 4 | `#tab-transfer` / `#transfer-view` | Transfer | `share` | ⌘/Ctrl+4 |
| 5 | `#tab-webcam` / `#webcam-view` | Webcam | `camera` | ⌘/Ctrl+5 |
| 6 | `#tab-settings` / `#settings-view` | Settings | `settings` | ⌘/Ctrl+6 |

Notes on the tabs:
- **Why "Transfer" and not "Between computers".** Six tabs with icon, label and badge at 720px have about 688px. Measured at 13px/600, "Between computers" pushes the bar to about 685px, which wraps or scrolls. "Transfer" brings the bar to about 620px. Its card title still says "Send to another computer".
- **Webcam tab on Windows/Linux.** Hide `#tab-webcam` there, because the webcam card is only ever shown on macOS. Use `navigator.userAgent.includes('Macintosh')`, which `relay.ts` already uses.
- **Webcam tab on macOS when not running.** Show the tab with an empty state.
- **Landing tab.** On the first `render(state)` only: open Phones if `state.devices.length === 0`, otherwise Deck.
- **Panel ids follow `${name}-view`.** `renderer.ts` `showView` already toggles `byId(\`${v}-view\`)`, so it generalises with no special cases.

**Badges** live in `.app-tab-badge`. They are driven by CSS `:has()`, so no TS is needed. Each badge contains visually-hidden text so screen readers hear it.

| Tab | Condition (CSS `:has`) | Visual | SR text |
|---|---|---|---|
| Deck | `#deck-error:not([hidden])` | 14px danger circle with "!" | ", profile.json has an error" |
| Deck | `#config-warning:not([hidden])` and no deck-error | 14px warning circle with "!" | ", last edit was ignored" |
| Touch strip | `#strip-error:not([hidden])` | danger "!" | ", profile.json has an error" |
| Transfer | `#relay-transfers .relay-transfer.idle` (tone `idle` = running or waiting, see `relay-model.ts:134`) | 6px accent dot | ", transfer running" |
| Webcam | `#wc-pill.ok` (Streaming) | 6px accent dot | ", streaming" |
| Settings | `#a11y-grant:not([hidden])`, or `#ri-error:not([hidden])` | warning "!" | ", needs attention" |

The Phones tab gets no badge, because the header pill already carries the connection count.

### 1.2 Mapping every existing element (nothing omitted)

| Current element (ids) | New home | Notes |
|---|---|---|
| `header.top`: logo, `h1`, `#server-name`, `#status` | Header | Do not add classes to `#status`. `renderer.ts:141` overwrites `className`. |
| `#problem` (`#problem-text`, `#retry`) | Global banner between the tab bar and the panels | The only global banner. Add `role="alert"`. |
| `#config-warning` (`#config-warning-text`) | Deck panel, top | Warning tone, plus the Deck badge |
| `#pairing` (`#code`, `#pairing-qr`, `#pairing-qr-hint`, `#addresses`) | Phones › "Pair a phone" card | |
| `#accessibility` (`#a11y-ok`, `#a11y-grant`, `#a11y-help`) | Settings › "This computer" › Accessibility | Settings badge |
| `#remote-input` (`#ri-enabled`, `#ri-enabled-text`, `#ri-speed`, `#ri-speed-value`, `#ri-error`) | Settings › "This computer" › Remote input | |
| `#webcam` (`#wc-pill`, `#wc-rows`, `#wc-window`, `#wc-stream`, `#wc-url`, `#wc-copy`, `#wc-message`, `.wc-howto`, privacy note) | Webcam panel | Do not add classes to `#wc-pill` (`webcam.ts:36` overwrites `className`). |
| `#relay-card` (`#relay-peer`, `#relay-blocked`, `#relay-drop`, `#relay-clip`, `#relay-message`) | Transfer › "Send to another computer" card | |
| `#relay-transfers` (now inside `#relay-card`) | Transfer › new "Transfers" card `#transfers-card` that spans both columns | Move the `<ul>`. The card hides itself through `:has(#relay-transfers[hidden])`. |
| `#relay-receive-card` (`#relay-recv-files`, `#relay-recv-clip`, `#relay-dir`, `#relay-dir-change`) | Transfer › "Receive from other computers" card | |
| `#decks` (`#deck-list`, `#deck-new`, `#deck-import`, `#deck-message`, help line) | Settings › "Deck content" › Decks | Do not add classes to `#deck-message` (`profiles.ts:36` overwrites `className`). |
| (new) `#deck-switcher`, `#deck-manage` | Header | Rendered by `profiles.ts` from the same `ProfilesView` |
| Paired phones card (`#devices`) | Phones › "Paired phones" card (add `id="devices-card"`) | |
| Recent key failures card (`#failures`) | Phones › "Recent key failures" card (add `id="failures-card"`) | Runtime activity from phones |
| `#clipboard-card` (`#clip-state`, `#clip-enabled`, warn line, `#clip-max`, `#clip-add-page`) | Settings › Deck content › Clipboard history | Do not add classes to `#clip-state` (`clipboard.ts:62` overwrites `className`). |
| `#snippets-card` (`#snippet-add`, `#snippet-list`, help) | Settings › Deck content › Snippets | |
| `.view-switch` with `#tab-deck` and `#tab-strip` | Removed as a segment. These two buttons become top-level tabs 1–2 with the same ids. | `main.ts:765` clicks `#tab-strip` |
| `#toast` | Direct child of `<body>`, `position: fixed` | Do not add classes (`renderer.ts:203` overwrites `className`). |
| `#deck-view`: `#tabs`, `#add-page`, `#add-folder`, `#add-app` | Deck › toolbar row | |
| `.page-actions`: `#page-info`, `#rename-page`, `#delete-page`, `#delete-folder` | Deck › page bar row | |
| `#folder-path` | Deck › page bar, first item (replaces the page label while in a folder) | |
| `#follow-row` (`#follow-enabled`, `#follow-page-name`, `#follow-chips`, `#follow-app-input`, `#follow-app-list`, `#follow-app-add`, `#follow-default`) | Deck › collapsible panel `#follow-panel`, opened by a new `#follow-toggle` ("Auto-switch") in the page bar | See the note below the table. |
| `#deck-error` (`#deck-error-text`, `#deck-error-open`) | Deck panel, directly above the grid | Deck badge |
| `#grid` | Deck › grid area | |
| `.editor-foot` (`#open-profile`) | Deck › `<details class="help">` "How editing works", collapsed, last row | |
| `#strip-view`: `.strip-preview-card` (`#strip-app`, `#strip-preview`, `#strip-status`) | Touch strip › Preview card (give it class `card`) | |
| `#strip-error` (`#strip-error-text`) | Touch strip, below the preview | |
| Strip card (`#strip-enabled`, `#strip-escape`, `#strip-fn`) | Touch strip › "Strip" card | |
| Control strip card (`#strip-controls`) | Touch strip › "Control strip" card | |
| App buttons card (`pre.snippet`, `#strip-open-profile`) | Touch strip › `<details class="help">` "Custom app buttons (profile.json)", collapsed | |
| `#popover` | `<body>`, unchanged | |
| `#gestures`, `#steps-editor`, `#picker` (`#picker-tab-apps`, `#picker-tab-actions`, `#picker-apps`, `#picker-actions`, `#action-form`…), `#icon-chooser`, `#snippet-dialog`, `#prompt`, `#deck-prompt`, `#deck-import-dialog` | `<body>`, **keep this DOM order** | Restyled only (see section 2) |

**Why the follow row stays in the Deck tab** (the product owner suggested Settings). Its app chips are per page ("Show “Main” when…"). Also, `folders.ts:224` disables the inputs while `#follow-enabled` is off. Splitting it across tabs would show disabled controls with no visible reason.

### 1.3 Settings section order

There is one scrolling column, max 640px, with two groups. Each group has an uppercase section label.
- **THIS COMPUTER:** Accessibility (macOS only), then Remote input.
- **DECK CONTENT:** Decks (`id="decks"` is kept so `#deck-manage` can `scrollIntoView` it), then Snippets, then Clipboard history.

There is no sub-nav, because five cards don't need one.

---

## 2. Layout system

### 2.1 Grid, spacing and widths
- Spacing uses a 4px scale (same names as the phone): `--space-xxs 2`, `--space-xs 4`, `--space-sm 8`, `--space-md 12`, `--space-lg 16`, `--space-xl 24`, `--space-xxl 32`. No other px values for gaps, margins or padding.
- Panel padding: `--space-lg` (16) at every size. Gap between cards: `--space-lg`. Gap inside a card: `--space-md`.
- Max content widths:
  - Deck and Touch strip: `--content-wide: 1280px`.
  - Phones and Transfer: `--content-max: 960px`.
  - Webcam: `--content-narrow: 720px`.
  - Settings: `--content-form: 640px`.
  - Every panel has a `.panel-inner { width: 100%; max-width: var(--…); margin-inline: auto; }`.
- Breakpoints use window width because panels are full width: **compact < 880px**, **regular 880–1279px**, **wide ≥ 1280px**.

### 2.2 Each tab at each size

| Tab | 720×560 (compact) | 960×680 (regular) | 1440×900 (wide) |
|---|---|---|---|
| Deck | Toolbar row, page bar row (wraps if needed), grid, help. Vertical budget: 472 − 32 padding − 32 toolbar − 32 page bar − 32 help − 3×12 gaps = **~308px grid area**. A 3-row deck gives ~92px keys; with a banner ~72px. | Same, keys ~120px | Same; keys capped at `--key-max: 144px`; the grid is centred inside a 1280px max width |
| Touch strip | Preview card full width; settings `grid-template-columns: repeat(auto-fit, minmax(280px, 1fr))` gives 2 columns; help collapsed | 2 columns | 2 columns, max 1280 |
| Phones | `grid-template-columns: minmax(280px, 320px) minmax(0, 1fr)`: pairing on the left, phones + failures stacked on the right | Same | Same, max 960, left column 360 |
| Transfer | One column: Send, Receive, Transfers | `minmax(0, 3fr) minmax(280px, 2fr)`: Send / Receive; Transfers spans both (`grid-column: 1 / -1`) | Same, max 960 |
| Webcam | One column; `dl` with 1 pair per row | `dl` with 2 pairs per row (`grid-template-columns: max-content 1fr max-content 1fr`) | Same, max 720 |
| Settings | One column, max 640 | Same | Same, centred |

### 2.3 Card anatomy

```html
<section class="card" id="…">
  <div class="card-head">            <!-- min-height: var(--control-h); flex; align-items:center; gap: --space-sm -->
    <h2 class="card-title">Paired phones</h2>   <!-- flex:1; min-width:0; type: heading -->
    [optional trailing: .pill | .btn]          <!-- flex:none -->
  </div>
  <p class="card-desc">…</p>         <!-- caption, --color-text-2, optional -->
  …body: flex column, gap --space-md
  <p class="card-foot">…</p>         <!-- caption, --color-text-3, help/privacy -->
</section>
```

- `.card` has background `--color-surface-1`, a 1px `--color-border` border, radius `--radius-md` and padding `--space-lg`. It is `display:flex; flex-direction:column; gap:var(--space-md); min-width:0`.
- Card titles are sentence case at 13/600 (the "heading" role). Uppercase is used only for the `.section-label` overline, which appears in Settings group labels and picker group titles.
- Headings get no margins. Spacing comes only from `gap`. Delete `h2 { margin-bottom: 8px }`, `.row h2 { margin-bottom: 2px }` and `.dialog h2 { margin: 0; flex: 1 }`.

### 2.4 Typography scale (8 roles, like the phone)

System font stack (unchanged). Mono stack: `ui-monospace, 'SF Mono', SFMono-Regular, Menlo, Consolas, monospace`.

| Token | Use | Value |
|---|---|---|
| `--type-display` | Pairing code | 700 32px/1.1 mono, letter-spacing .12em |
| `--type-title` | Dialog titles, empty-state titles | 600 16px/22px |
| `--type-heading` | Card titles, `h1` app name (15px) | 600 13px/18px |
| `--type-body` | Default | 400 13px/1.45 |
| `--type-body-strong` | Names in lists | 600 13px/1.45 |
| `--type-label` | Buttons, tabs, field labels, pills | 600 12px/16px |
| `--type-section` | Overline labels | 700 11px/14px, uppercase, .08em |
| `--type-caption` | Help text, meta, key labels | 400 12px/16px (key label 11px/600, the absolute minimum; key badges go from 9px to 11px) |

### 2.5 Button hierarchy (one size: height `--control-h` 32px)

| Class (keep the TS-generated names) | Look | Use |
|---|---|---|
| `.btn.primary` | Fill `--color-accent-deep`, text `--color-on-accent` (4.99:1); hover adds inset ring `0 0 0 1px rgba(255,255,255,.35)`; press adds `--color-press-overlay` | **One per region**: Add key, Use (deck), Save/Add/Import in dialogs, Grant access…, Retry |
| `.btn` (secondary) | Fill `--color-surface-3`, text `--color-text`; hover adds `--color-hover-overlay` | New folder, Send clipboard, Copy, New deck, Edit |
| `.btn.ghost` (new) | Transparent, text `--color-text-2`; hover adds `--color-hover-overlay` and text turns `--color-text` | Rename page, Auto-switch, Refresh, Cancel, dialog close, page "+" |
| `.btn.danger` | Fill `--color-danger` (5.29:1) | Confirm (remove phone), Delete in the snippet dialog |
| `.btn.ghost.danger` | Transparent, text `--color-danger-text` | Delete page, Delete folder |
| `.btn.icon` | 32×32 square, `padding:0`, inline-flex centred, 16px SVG or one ASCII glyph; `aria-label` required | `#add-page` (use "+", not the full-width "＋" U+FF0B), the ✕ close buttons, ↑/↓ in the control list |
| `.link` | Accent text, underline on hover, **inline in prose only** | `#open-profile`, `#strip-open-profile`. Standalone links (`#rename-page`, `#delete-page`, `#delete-folder`, `#relay-dir-change`, `#clip-add-page`, the deck-row actions, the transfer Cancel/Show in Finder) become `.btn.ghost` (or `.btn.ghost.danger`). |

Disabled: `opacity: var(--disabled-alpha)` (.4), `cursor: default`, no hover change.

### 2.6 Rules that prevent overflow and overlap (non-negotiable)

1. Every flex or grid child that holds text gets `min-width: 0`. Add this to `.card`, `.card-head > *`, `.list li > .grow`, `.panel-inner > *`, `.app-title`, `.relay-transfer-head > .relay-name`, `.deck-head .grow`.
2. Single-line user strings get `white-space: nowrap; overflow: hidden; text-overflow: ellipsis` plus a `title` with the full text. This applies to device names, deck names, page tabs (`max-width: 16em`), file names, `#server-name`, `#relay-dir`, the strip app label, picker rows and the popover title. Most TS already sets `title`. Add `title` for deck rows and device rows.
3. Machine strings that must stay readable get `overflow-wrap: anywhere` and are never ellipsised: addresses, URLs in `#wc-url` (the input scrolls), `.wc-rows dd`, `#config-warning-text`, the failure `.message`, `#problem-text`.
4. No fixed heights on text containers. The only fixed heights allowed are `--control-h` on controls, `.chip` in the strip, and keys. Remove `min-height: 18px` from `.page-actions`, `max-width: 220px` from `.snippet-text`, and `width: 160px` from `.follow-input` (use `flex: 1 1 12em; min-width: 8em`).
5. Toolbars and button rows use `display:flex; flex-wrap:wrap; align-items:center; gap: var(--space-sm)`. Every control in a row has the same height, `--control-h`. Inputs and selects get `height: var(--control-h); padding: 0 var(--space-sm)`; textareas are exempt.
6. Page tabs (`#tabs`) scroll horizontally with `padding: var(--space-xs)` so focus rings aren't clipped. The scrollbar stays visible but thin (`scrollbar-width: thin`), and an edge fade (`mask-image`) shows there is more. When a tab gets focus, call `tab.scrollIntoView({ inline: 'nearest' })`.
7. Dialogs:
   - `.overlay { overflow: auto; align-items: safe center; justify-content: safe center; padding: var(--space-xl) }`.
   - `.dialog { width: min(var(--dialog-w), 100%); max-height: calc(100vh - 2 * var(--space-xl)); overflow: auto }`.
   - Dialogs with internal lists (`.picker`, `.icons-dialog`) use `height: min(600px, 100%); overflow: hidden`, and only their list scrolls.
   - Widths: `--dialog-sm: 400px` (`#prompt`, `#deck-prompt`), `--dialog-md: 520px` (picker, steps, gestures, snippet, deck-import), `--dialog-lg: 640px` (icons).
   - `.dialog-head` and `.dialog-actions` get `position: sticky` (top/bottom 0) with background `--color-surface-1` inside a scrolling dialog.
8. Key grid (replaces `styles.css:403–420`):

```css
.grid-wrap { flex:1; min-height:0; container-type:size; overflow:auto; display:grid; place-content: safe center; padding: var(--space-sm); }
.grid {
  --gap: var(--grid-gap);
  --fit-w: calc((100cqw - (var(--cols) - 1) * var(--gap)) / var(--cols));
  --fit-h: calc((100cqh - (var(--rows) - 1) * var(--gap)) / var(--rows));
  --key: clamp(var(--key-min), min(var(--fit-w), var(--fit-h)), var(--key-max));
  display:grid; gap:var(--gap); grid-template-columns: repeat(var(--cols), var(--key)); grid-auto-rows: var(--key);
}
```
   `--key-min: 56px`. Below that the area scrolls instead of shrinking. The 8px wrap padding leaves room for the ring, the glow and the 1.03 hover scale.
9. The popover (`#popover`) stays JS-positioned. Close it on tab switch (already done in `showView`), on `window` `resize`, and on `scroll` of `#deck-view`.
10. z-index layers, all as tokens:

| Token | Value | Elements |
|---|---|---|
| `--z-base` | 0 | Panels |
| `--z-sticky` | 10 | `.app-header`, `.app-tabs`, sticky dialog head/actions |
| `--z-popover` | 20 | `#popover` |
| `--z-overlay` | 40 | `.overlay`. Then explicit per id, matching today's DOM order: `#gestures` 40, `#steps-editor` 41, `#picker` 42, `#icon-chooser` 43, `#snippet-dialog` 44, `#prompt` 45, `#deck-prompt` 46, `#deck-import-dialog` 47 |
| `--z-toast` | 60 | `#toast` (`position:fixed; bottom: var(--space-lg); left:50%; transform:translateX(-50%); max-width:min(480px, calc(100vw - 32px)); pointer-events:none`) |

11. `[hidden] { display:none !important }` stays. Never show an element by overriding `[hidden]`; `:has()` rules must target *other* elements.

---

## 3. Per-tab wireframes (960×680; components top to bottom)

### Deck (`#deck-view`)

```
┌ toolbar ───────────────────────────────────────────────────────────────────────┐
│ [Main][Media][▣ Tools][Games ›fade] [+]                 [New folder] [■ Add key] │  #tabs #add-page · spacer · #add-folder(.btn) #add-app(.btn.primary)
├ page bar ──────────────────────────────────────────────────────────────────────┤
│ Folder · Main › Tools · 3 of 15 keys · 5 × 3     [Rename] [Delete page] [Auto-switch ▾] │
│  #folder-path (folders only) · #page-info          ghost   ghost.danger   #follow-toggle ghost
├────────────────────────────────────────────────────────────────────────────────┤
│ ⚠ Your last edit to profile.json was ignored…  (#config-warning, .banner.warn)  │
│ ┌ #follow-panel (only when expanded) ───────────────────────────────────────┐  │
│ │ [■] Switch pages with the app in front                                   │  │
│ │ Show “Main” when [Safari ✕][Chrome ✕] [App…________] [is in front]       │  │
│ │ Other apps: [stay on the current page ▾]                                 │  │
│ └──────────────────────────────────────────────────────────────────────────┘  │
│ ✖ profile.json could not be read… [Open profile.json]  (#deck-error)           │
│                    ┌────┐ ┌────┐ ┌────┐ ┌────┐ ┌────┐                          │
│                    │ 🖼 │ │ 🖼 │ │  + │ │  + │ │  + │   #grid (centred, square) │
│                    └────┘ └────┘ └────┘ └────┘ └────┘                          │
│ ▸ How editing works                       (details.help, includes #open-profile) │
└────────────────────────────────────────────────────────────────────────────────┘
```
- Toolbar: `#tabs` is `flex: 1 1 auto; min-width: 0`. The buttons are `flex: none`.
- Page bar: `#folder-path` and `#page-info` are text (`--type-caption`, `--color-text-2`). Join them with " · ". `#page-info` drops `flex:1`; put `.spacer` before the buttons.
- `#follow-toggle`: `aria-expanded` and `aria-controls="follow-panel"`. Collapsed by default. `#follow-panel` is a `.card` (surface-1) with `#follow-row` inside.
- Remove the `.follow-row` border; the card provides it.

### Touch strip (`#strip-view`)

```
┌ card: Preview ─────────────────────────────── [🖼 Safari — built-in buttons] ┐  card-head: title + #strip-app (ellipsis)
│ ┌ #strip-preview (.touchbar, --color-strip) ────────────────────────────────┐ │
│ │ [esc] [fn] │ [◀][▶][⟳] ······························· │ [☀][🔊][⏯] │ │
│ └───────────────────────────────────────────────────────────────────────────┘ │
│ #strip-status (caption)                                                       │
└───────────────────────────────────────────────────────────────────────────────┘
✖ #strip-error banner
┌ card: Strip ────────────────┐ ┌ card: Control strip ────────────────────────┐
│ ◉ Show the Touch strip      │ │ The controls on the right…                  │
│ ◉ Esc key on the left       │ │ [✓] ☀ Brightness ············ [↑][↓]        │
│ ◉ Function keys F1–F12      │ │ [✓] 🔊 Volume ················ [↑][↓]        │
└─────────────────────────────┘ └─────────────────────────────────────────────┘
▸ Custom app buttons (profile.json)   details.help: paragraph, pre.snippet, #strip-open-profile
```
The three toggles are `.toggle-row` (see 5.3). Each control-list row is a grid: `24px 18px 1fr 32px 32px`, which fixes the arrow alignment problem (7.1).

### Phones (`#phones-view`)

```
┌ card: Pair a phone ──────────┐ ┌ card: Paired phones ──────────────────────────┐
│ ┌──────────┐                 │ │ ● Pixel 8            Connected      [Remove]  │
│ │  QR 168  │  #pairing-qr    │ │ ○ iPad mini   Last seen 2 h ago     [Remove]  │
│ └──────────┘                 │ └───────────────────────────────────────────────┘
│ Or enter this code:          │ ┌ card: Recent key failures ────────────────────┐
│ ┌──────────────────────────┐ │ │ open-terminal · 2 min ago                     │
│ │        123 456           │ │ │ Accessibility is not allowed…  (selectable)   │
│ └──────────────────────────┘ │ │ (list max-height 240px, scrolls)              │
│ Manual: [192.168.1.4:7710]   │ └───────────────────────────────────────────────┘
│ #pairing-qr-hint (caption)   │
└──────────────────────────────┘
```
Put the QR first: scanning is faster than typing. The code sits below it at `--type-display`.

### Transfer (`#transfer-view`)

```
┌ card: Send to another computer ───────────┐ ┌ card: Receive from other computers ┐
│ To  [Studio-PC                    ▾]      │ │ ◉ Files                             │
│ #relay-blocked (caption, warning)         │ │ ◉ Clipboard (paste right away)      │
│ ┌ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ┐   │ │ Save files to                       │
│   Drop files or folders here              │ │ [~/Downloads/MobiDeck……] [Change…]  │
│   or click to choose     (#relay-drop)    │ │ card-foot: Only from computers…     │
│ └ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ┘   │ └─────────────────────────────────────┘
│ [Send clipboard]   #relay-message         │
└───────────────────────────────────────────┘
┌ card: Transfers (#transfers-card, spans both columns, hidden when empty) ───────┐
│ ↑ holiday-photos.zip ………  Studio-PC · 1.2 GB   [▓▓▓▓▓░░░] Sending · 64%  [Cancel] │
└────────────────────────────────────────────────────────────────────────────────┘
```
- "To": a `.field` with `.field-label` above a full-width `select.search`.
- `#relay-drop`: `min-height: 96px`, dashed 1px `--color-border-control`, radius `--radius-md`.

### Webcam (`#webcam-view`)

```
┌ card: Webcam ─────────────────────────────────────────────────── [Streaming] ┐  #wc-pill
│ Your phone as this Mac's camera.                                             │
│ Camera extension  Connected        Webcam window   Closed                    │  #wc-rows
│ Mac apps          Using (1280×720) Stream viewers  1                         │
│ Phone             Pixel 8 (back)   Frame rate      30 fps                    │
│ [Open webcam window]                                                         │  #wc-window (.btn.primary; text change is optional)
│ Stream page (this Mac only)                                                  │
│ [http://127.0.0.1:…/stream____________________________] [Copy]               │  #wc-stream
│ #wc-message                                                                  │
│ ▸ Use in Zoom/Meet with OBS                                                  │  .wc-howto
│ card-foot: Frames go from the phone to this Mac only…                        │
└──────────────────────────────────────────────────────────────────────────────┘
```

### Settings (`#settings-view`)

```
THIS COMPUTER                                                  (.section-label)
┌ card: Accessibility ─────────────────────── [Allowed] | [Grant access…] ┐
│ Needed for hotkey and text keys.   #a11y-help (caption, when needed)    │
└─────────────────────────────────────────────────────────────────────────┘
┌ card: Remote input ────────────────────────────────────────────── (◉) ──┐  #ri-enabled as .switch in card-head
│ Trackpad & keyboard mode on your phone.                                 │
│ Pointer speed ─────────●───────────── 1×                                │
│ card-foot: Off by default. While on…   #ri-error (danger text)          │
└─────────────────────────────────────────────────────────────────────────┘
DECK CONTENT
┌ card: Decks ────────────────────────────────────── [New deck] [Import…] ┐
│ ● Main                         profile.json            On phones        │
│   Rename · Duplicate · Export…                                          │
│ ○ Streaming                                                  [Use]      │
│ #deck-message · card-foot: One deck is on your phones at a time…        │
└─────────────────────────────────────────────────────────────────────────┘
┌ card: Snippets ────────────────────────────────────────────── [Add] ────┐
│ help · #snippet-list rows: name / preview (ellipsis) · [Edit]           │
└─────────────────────────────────────────────────────────────────────────┘
┌ card: Clipboard history ──────────────────────────────── [Off] pill ───┐
│ ◉ Show my recent copies on my phones                (toggle-row)        │
│ ⚠ warn-line (privacy)                                                   │
│ Keep the last [8 ▾] copies          [Add a Clipboard page to the deck]  │
└─────────────────────────────────────────────────────────────────────────┘
```
`#clip-state` gets `max-width: 50%` and ellipsis plus a `title`, or goes on its own line below the head. Its text "On · last 8 copies, in memory only" is long (see 7.8).

### Dialogs (all)

```
┌ .dialog ───────────────────────────────── [Refresh] [✕] ┐  .dialog-head: h2.dialog-title (title role, sentence case) + ghost/icon buttons, all 32px
│ body (scrolls inside the dialog)                        │
├──────────────────────────────────────────────────────────┤
│                                    [Cancel] [■ Save]    │  .dialog-actions sticky bottom; Cancel = .btn.ghost
└──────────────────────────────────────────────────────────┘
```
Dialog titles stop being uppercase.

---

## 4. States

| State | Where | What the user sees |
|---|---|---|
| Starting | Header | `#status` "Starting…". The panels show their loading states. |
| Companion not running | Global | `#problem` banner (danger) with `#retry` (`.btn.primary`). Panels show "Available while MobiDeck is running" empty states (below). |
| Deck loading | Deck | `.empty-state#deck-loading` "Loading the deck…", shown by `#deck-view:has(#grid:empty):has(#deck-error[hidden]) #deck-loading`. |
| profile.json unreadable | Deck, Touch strip, Snippets | `#deck-error` banner (Deck), `#strip-error` (Strip), snippet list "profile.json could not be read." (already rendered by `clipboard.ts`). Badges on Deck and Strip. |
| Last edit ignored | Deck | `#config-warning` (warning) plus the Deck badge |
| No phone paired | Phones (landing tab) | The Pair card is the hero. `#devices` shows "No phones paired yet." The Deck tab shows a one-line `.inline-hint#deck-no-phone`: "No phone paired yet. [Pair a phone]" (`data-goto-tab="phones"`), shown by `body:has(#devices > li.empty) #deck-no-phone`. |
| Pairing unavailable (`#pairing[hidden]`) | Phones | `.empty-state` "Pairing starts when MobiDeck is running.", shown by `#phones-view:has(#pairing[hidden])`. |
| No other computers | Transfer | `#relay-peer` disabled ("No other computer connected"), drop zone disabled. Add `.inline-hint#relay-no-peers`: "Connect your phone to another computer running MobiDeck, then pick it here.", shown by `:has(#relay-peer:disabled)`. |
| Relay unavailable (`#relay-card[hidden]`) | Transfer | `.empty-state` "Sending between computers is available while MobiDeck is running." |
| Webcam unavailable (`#webcam[hidden]`, macOS) | Webcam | `.empty-state` "The webcam is available while MobiDeck is running." |
| Decks unavailable (`#decks[hidden]`) | Settings, header | Header `#deck-switcher-wrap` hidden. Settings shows a one-line hint in place of the card. |
| No snippets / no failures | Settings / Phones | The existing `li.empty` text, styled `--color-text-3` and centred with `--space-lg` padding |
| Accessibility missing | Settings | `#a11y-grant` primary, `#a11y-help`, Settings badge |
| Field-level errors | Inline, under the control | `#ri-error`, `#relay-message.form-error`, `#deck-message.form-error`, `#wc-message`. In dialogs: `#action-error`, `#steps-error`, `#snippet-error`, `#deck-import-error`, directly above `.dialog-actions`. |
| Edit refusals | Toast (error tone, 7s, unchanged) | Bottom-centre, fixed |

**Banner rule.** Banners appear only in the tab they concern. `#problem` is the only global one.

`.empty-state` anatomy:
- centred column, `padding: var(--space-xxl) var(--space-lg)`, `gap: var(--space-sm)`;
- a 32px muted icon;
- a `--type-title` line;
- one caption sentence;
- an optional single `.btn.primary`.

---

## 5. Accessibility and keyboard

### 5.1 Tablists
- `.app-tabs` is `role="tablist" aria-label="Sections"`. Each `.app-tab` has `role="tab"`, `aria-selected`, `aria-controls="<name>-view"` and `id="tab-<name>"`. Each panel has `role="tabpanel" aria-labelledby="tab-<name>" tabindex="-1"`.
- Roving tabindex: the active tab gets `tabindex="0"`, the others `-1`.
  - ←/→ move to the previous/next tab **and activate it**. Activation is cheap; the strip preview hold is handled in `showView`.
  - Home/End go to the first/last tab.
  - Hidden tabs (Webcam off macOS) are skipped.
- ⌘1–⌘6 on macOS, Ctrl+1–Ctrl+6 elsewhere. Ctrl+Tab and Ctrl+Shift+Tab go to the next/previous tab.
  - **Ignore the shortcut** when any `.overlay` is open, when `#popover` is open, or when `event.target.closest('.recorder')`. The shortcut recorder legitimately captures ⌘1.
  - If focus was inside the panel being hidden, move focus to the newly active tab button.
  - Add the shortcut to each tab's `title`, e.g. "Deck (⌘1)".
- `[data-goto-tab]` (and optional `[data-goto-section]`) buttons switch tabs, then `scrollIntoView({block:'start'})` and focus the section's `.card-title`. Give it `tabindex="-1"`.
- Page tabs (`#tabs`) already have `role="tab"`. Add `aria-controls="grid"`, a roving tabindex and ←/→ handling in `renderDeck` (`renderer.ts:422`).
- Give the picker's Apps/Actions tabs the same arrow-key behaviour.

### 5.2 Focus
- Replace the scattered rules at `styles.css:266, 529–536, 734–739, 1205` with one global rule:

```css
:focus-visible { outline: 2px solid var(--color-focus-ring); outline-offset: 2px; box-shadow: 0 0 0 6px var(--color-focus-glow); }
.app-row:focus-visible, .icon-cell:focus-visible { outline-offset: -2px; }  /* inside scrolling lists */
```
- Every scroll container whose children take focus (`#tabs`, `.app-tabs`, `.icon-grid`, `.app-list`, `.steps-list`, `.touchbar`, `.grid-wrap`, every panel) needs inner padding of at least `--space-sm` so the ring and glow aren't clipped.
- `.slot:hover, .slot:focus-visible { transform: scale(var(--focus-scale)) }` with `--focus-scale: 1.03`. This is the console tile lift, and it is disabled under reduced motion.

### 5.3 Toggles: one focus stop

```html
<label class="toggle-row">
  <span class="toggle-text"><span class="toggle-title">Files</span><span class="toggle-desc">…</span></span>
  <input id="relay-recv-files" class="switch" type="checkbox" role="switch" />
</label>
```
- `.switch` is CSS only: `appearance:none`, a 36×20 track, a 14px thumb, `accent` when checked, and a `--color-border-control` outline when off (3:1).
- The row has `min-height: 40px`. Use it for `#strip-enabled`, `#strip-escape`, `#strip-fn`, `#relay-recv-files`, `#relay-recv-clip`, `#clip-enabled` and `#follow-enabled`. Keep the ids; `.checked` works unchanged.
- **`#ri-enabled`:** add `aria-labelledby` pointing at the card title (give it `id="ri-title"`) and `aria-hidden="true"` on `#ri-enabled-text`. Today its accessible name is literally "Off" (see 7.15).
- List checkboxes in `#strip-controls` stay plain `.check` checkboxes.

### 5.4 Contrast (computed, WCAG relative luminance)

| Foreground / background | Ratio | Verdict |
|---|---|---|
| `--color-text` #fff on bg / s1 / s2 / s3 | 19.3 / 17.8 / 16.0 / 12.9 | ✓ |
| `--color-text-2` #c4c9ce on bg / s1 / s2 / s3 | 11.6 / 10.7 / 9.6 / 7.7 | ✓ |
| `--color-text-3` #8a929b on bg / s1 / s2 | 6.1 / 5.6 / 5.1 | ✓ (**never on s3**, 4.1) |
| `--color-accent` #1a93ee text on bg / s1 / s2 | 5.9 / 5.5 / 4.9 | ✓ (not on s3, 4.0) |
| White on `--color-accent-deep` #0a6fd1 | 4.99 | ✓ (today white on #1a93ee is **3.25 ✗**) |
| White on `--color-danger` #c9303a | 5.29 | ✓ (today white on #e5484d is **3.9 ✗**) |
| `--color-danger-text` #ff6b6f on s1 / s2 | 6.4 / 5.8 | ✓ |
| `--color-success` #59bf40 on s1 | 7.6 | ✓ |
| `--color-warning` #f2b33d on s1 | 9.6 | ✓ |
| `--color-border-control` #5f6775 vs s1 / bg (non-text 3:1) | 3.1 / 3.4 | ✓ (today #1d222b vs #14181f is **1.2 ✗**) |

Signalling is never by colour alone:
- Badges carry SR text and a shape ("!" versus a dot).
- The device `.dot` sits next to "Connected / Last seen…" text.
- Transfer rows keep their status text.

### 5.5 Targets, motion, selection and forced colours
- **Hit targets.** At least 32×32 everywhere:
  - buttons, inputs, selects, page tabs and `.seg`: 32px tall;
  - app tabs: 40px;
  - `.toggle-row` and `.check`: min-height 32px;
  - `.control-list` arrows: 32×32;
  - `.follow-chip-remove`: 20px visual plus `::after { inset: -6px }` for a 32px hit area.
- **Reduced motion:**

```css
@media (prefers-reduced-motion: reduce) { *, *::before, *::after { transition-duration: .01ms !important; animation-duration: .01ms !important; scroll-behavior: auto !important; } .slot:hover, .slot:focus-visible { transform: none; } }
```
- **Motion tokens:** `--motion-fast: 120ms` (hover, border), `--motion-base: 200ms` (progress bar, scale), `--ease-standard: cubic-bezier(.2, 0, 0, 1)`.
- **Selectable text.** Allow `user-select: text` on `#problem-text`, `#config-warning-text`, `#failures .message`, `.wc-rows dd`, `#relay-dir` and `#deck-error-text`, so users can copy errors and paths.
- **Forced colours:**

```css
@media (forced-colors: active) { .app-tab[aria-selected="true"] { outline: 2px solid Highlight; } .app-tab-badge, .slot, .card, .switch { border: 1px solid CanvasText; } :focus-visible { outline-color: Highlight; box-shadow: none; } }
```

---

## 6. Tokens and class naming

### 6.1 Colours (`:root`, `color-scheme: dark`)

| Old | New | Value | Role |
|---|---|---|---|
| `--bg` | `--color-bg` | #0b0e13 | Window and panel background (phone `background`) |
| `--surface` | `--color-surface-1` | #14181f | Cards, dialogs, popover, header, tab bar |
| `--surface-2` (as fill) | `--color-surface-2` | #1d222b | Keys, list rows on cards, inputs fill, transfer rows (phone `surfaceRaised`) |
| — (new) | `--color-surface-3` | #2c323d | Secondary buttons, selected/active tab chip (phone `surfaceHigh`) |
| `--surface-2` (as border) | `--color-border` | rgba(255,255,255,.08) | Decorative card and divider lines (phone `divider`) |
| `#3a414d`, `#3a404b` (raw) | `--color-border-control` | #5f6775 | Input, select, switch-off, dashed drop and empty-key outlines (3:1) |
| `--accent` | `--color-accent` | #1a93ee | Links, selection indicator, progress, focus glow source |
| — (new) | `--color-accent-deep` | #0a6fd1 | Primary button fill (phone `accentDeep`) |
| — (new) | `--color-on-accent` | #ffffff | |
| `rgba(26,147,238,.22/.25)` | `--color-accent-tint` | `color-mix(in srgb, var(--color-accent) 22%, transparent)` | Selected rows/cells, key badges |
| `--text` | `--color-text` | #ffffff | |
| `--text-2` | `--color-text-2` | #c4c9ce | Secondary text |
| — (new) | `--color-text-3` | #8a929b | Captions/meta, only on bg, s1 and s2 (phone `textMuted`) |
| `--ok` | `--color-success` | #59bf40 (phone green; replaces #2fbf71) | |
| `rgba(47,191,113,.15)` | `--color-success-tint` | `color-mix(in srgb, var(--color-success) 15%, transparent)` | |
| `--danger` (fills) | `--color-danger` | #c9303a | Danger buttons |
| `--danger` (text) | `--color-danger-text` | #ff6b6f | Danger text and links, errors |
| `rgba(229,72,77,…)` | `--color-danger-tint` / `--color-danger-line` | color-mix 12% / 50% of `--color-danger-text` | Banners |
| `--warn` | `--color-warning` | #f2b33d | |
| `rgba(245,165,36,…)` | `--color-warning-tint` / `--color-warning-line` | color-mix 10% / 45% | |
| `#000` (`.touchbar`) | `--color-strip` | #000000 | |
| `#3a404b` (`.level`) | `--color-strip-track` | `var(--color-surface-3)` | |
| `rgba(5,7,10,.6)` | `--color-scrim` | rgba(5,7,10,.72) | |
| — | `--color-focus-ring` | #ffffff | |
| — | `--color-focus-glow` | rgba(26,147,238,.55) | |
| — | `--color-hover-overlay` / `--color-press-overlay` | rgba(255,255,255,.06) / rgba(0,0,0,.22) | |
| `.qr-light` #fff / `.qr-dark` #000 | **Unchanged literals** | | Functional: a QR must be dark on light |

Keep the old names as aliases for one release (`--surface: var(--color-surface-1)` and so on). Grep for any leftover use before deleting them. A future light theme becomes a `:root[data-theme="light"]` block overriding only `--color-*`. Tints are derived through `color-mix`, so they follow automatically.

### 6.2 Other tokens
- **Spacing:** as in 2.1.
- **Radii:** `--radius-sm: 4px` (buttons, inputs, chips, pills inside keys); `--radius-md: 8px` (cards, dialogs, keys, banners, touchbar, drop zone, transfer rows); `--radius-pill: 999px`. **Remove** 6px (`.seg`, `.app-icon`, `.action-icon`, `.key-badge`, `.chip`) and 10px (`.touchbar`, `.relay-drop`).
- **Shadows:** `--shadow-popover: 0 10px 30px rgba(0,0,0,.55)`; `--shadow-dialog: 0 16px 40px rgba(0,0,0,.6)`; `--shadow-toast: 0 6px 20px rgba(0,0,0,.45)`.
- **Sizes:** `--header-h: 48px`, `--tabbar-h: 40px`, `--control-h: 32px`, `--hit-min: 32px`, `--key-min: 56px`, `--key-max: 144px`, `--grid-gap: 12px` (8px below 880 window width), `--content-wide 1280`, `--content-max 960`, `--content-narrow 720`, `--content-form 640`, `--dialog-sm 400`, `--dialog-md 520`, `--dialog-lg 640`, `--disabled-alpha: .4`, `--focus-scale: 1.03`.
- **Type:** `--font-sans`, `--font-mono`, plus the 8 roles in 2.4, each as `--type-*-size`, `--type-*-weight` and `--type-*-line`.
- **Z and motion:** as in 2.6 and 5.5.

### 6.3 Class naming plan
- **Shell (new, `app-` prefix):** `.app-header`, `.app-logo`, `.app-title`, `.app-server`, `.app-deck`, `.app-tabs`, `.app-tab`, `.app-tab-icon`, `.app-tab-badge` (+ `.warn`/`.danger`/`.busy`), `.app-banner`, `.app-panels`, `.panel`, `.panel-inner`, `.panel-grid`, `.sr-only`.
- **Components (component + bare modifier, matching what TS already generates):** `.card`, `.card-head`, `.card-title`, `.card-desc`, `.card-foot`, `.section-label`, `.btn` (+ `.primary` `.ghost` `.danger` `.icon`), `.link`, `.field`, `.field-label`, `.search` (stays the single input/select/textarea class because TS creates `el('input','search')`; don't add a second input class), `.toggle-row`, `.switch`, `.check`, `.pill` (+ `.ok` `.bad` `.warn`), `.banner` (+ `.danger` `.warn`), `.list`, `.empty-state`, `.inline-hint`, `.toolbar`, `.help` (details), `.spacer`.
- **Feature prefixes:** `deck-*` (`.deck-toolbar`, `.deck-pagebar`), `strip-*`, `phones-*`, `relay-*`, `wc-*`, `settings-*`.
- **Utilities kept:** `.muted` → `--color-text-2`, `.small` → caption, `.grow`, `.name`, `.mono`, `.pad`.
- **Do not rename these TS-toggled state and modifier classes:** `active`, `dragging`, `drop-target`, `folder`, `empty`, `plus`, `over`, `disabled`, `selected`, `invalid`, `recording`, `has-keys`, `text-only`, `none`, `on`/`off`, `ok`/`idle`/`error`, `strong`, `form-error`, `warn-line`, `toast error`, `pill ok|bad`, `btn primary|danger`, `link danger`.
- **Retire:** `.view-switch` (keep only as `.picker-tabs`, which `.seg` styling uses), `.sidebar`, `.layout`, `.editor`, `.editor-bar`, `.page-actions` (rename to `.deck-pagebar`), `.editor-foot`, `.deck-buttons`, `.wc-actions`, `.button-row` (all become `.toolbar`), `.ri-switch`, `.ri-speed` (become `.field` and `.switch`).

---

## 7. Current problems found (fix each deliberately)

1. **`.control-list` arrows misaligned** (`styles.css:904–923`). `.name { flex:1 }` sits inside `label.check`, but the label itself doesn't grow, so the ↑/↓ buttons start at a different x on every row. **Fix:** make the `li` a grid (`24px 18px 1fr 32px 32px`) or give `.control-list .check` `flex:1`.
2. **Toolbar height mismatch.** `#add-page.btn.icon` is about 22px (`line-height:1; padding:4px 8px`, `styles.css:359`) next to `.tab` and `.btn` at about 29px. The full-width "＋" glyph also has odd metrics. The same happens in `.dialog-head`: `#picker-refresh` (29px) sits beside `#picker-close` (22px). **Fix:** every control is `--control-h`.
3. **`.steps-dialog` overflows at 560px height** (`styles.css:1226`). It has `max-height:100%` but no `overflow`. The list (up to 320px) plus settings plus actions is about 600px, so Save/Cancel paint outside the dialog box.
4. **Tall dialogs are clipped at the top.** `.overlay { align-items:center }` (`:592`) puts the top of a dialog taller than the window out of reach. `#deck-import-dialog` (risky list 220px) and `#gestures` have no `max-height`. **Fix:** see 2.6 rule 7.
5. **`.dialog h2 { flex:1 }`** (`:614`) applies to `h2`s that are direct column children (`#prompt`, `#snippet-dialog`, `#deck-import-dialog`). They will balloon vertically as soon as a dialog gets a min or max height.
6. **Toast is inside the editor** (`#toast` inside `main.editor`, `.toast { position:absolute; bottom:56px }`, `:542`). It overlaps the grid's last row. Toasts triggered from sidebar actions (clipboard page, snippets) show over the editor. In a tabbed layout it would sit inside a panel. **Fix:** move it to `<body>` with `position: fixed`.
7. **Page tabs and focus.** `.tabs { overflow-x:auto; scrollbar-width:none }` (`:322`) clips the page-tab focus outline top and bottom, because `overflow-x:auto` forces `overflow-y:auto`. With the scrollbar hidden, overflowed page tabs are invisible at 720px wide.
8. **`#clip-state` pill overflows its card.** The pill is `nowrap` (`.pill`, `:229`) and reads "On · last 8 copies, in memory only" (about 220px) in a card whose content box is about 246px, beside the title. It sticks out about 60px.
9. **`.addresses li` long addresses overflow** (`:164`). There is no `overflow-wrap`, so IPv6 or long host:port strings run past the card.
10. **`.strip-preview-card` isn't a `.card`** (`index.html:245`). It has no padding or background, so its content edge sits about 13px left of the cards below. Its `.row { align-items: baseline }` (`:760`) with the inline-flex `#strip-app` image drops the app label below the title baseline.
11. **Mismatched input heights.** `.wc-url` (`:1635`, padding 4/6, about 26px) next to `#wc-copy` (29px). `.follow-input`/`.follow-select` (`:1424`, about 24px, background `--surface`) next to `.btn` (29px) and `.follow-chip` (about 22px). `.search.compact` (`:1449`, about 22px). This makes three different input styles.
12. **Inconsistent heading spacing.** `h2 { margin-bottom: 8px }`, `.row h2 { margin-bottom: 2px }` and `.dialog h2 { margin: 0 }` give different title-to-content gaps between cards with and without a head row. `.list li:first-child { padding-top:0 }` leaves 6px at the bottom only, so lists look bottom-heavy.
13. **Button-row spacing is inconsistent.** `.deck-buttons { margin:8px 0 }`, `.wc-actions { margin:4px 0 10px }`, `.button-row { }` (no margin) and `.relay-drop { margin:10px 0 }` give an irregular vertical rhythm.
14. **Contrast failures.**
    - `.btn.primary` white on #1a93ee: 3.25:1.
    - `.btn.danger` white on #e5484d: 3.9:1.
    - Control boundaries (`.search`, `.follow-input`, `.relay-drop` dashed, `.slot.empty` dashed) use `--surface-2` against `--surface`/`--bg`: about 1.2–1.4:1 (WCAG 1.4.11 needs 3:1).
    - `.key-badge` is 9px (`:1350`) and `.icon-name` is 10px (`:1217`), which is too small.
15. **`#ri-enabled` accessible name is "Off"/"On"** (`index.html:63–66`). The wrapping label's text is the state, so a screen reader says "Off, switch, off".
16. **Hit targets under 32px.**
    - `.btn` about 29px, `.btn.icon` about 22px, `.tab` and `.seg` about 29px.
    - `.link` about 17px; used standalone for `#rename-page`, `#delete-page`, `#relay-dir-change`, `#clip-add-page`, deck-row actions and transfer Cancel.
    - `.control-list button` 26×24, `.follow-chip-remove` about 14px, `.check input` 15px.
17. **Missing or inconsistent focus styles.**
    - No `:focus-visible` rule for `#ri-speed` (range), `.follow-input`, `.follow-select`, `.follow-chip-remove`, `details summary` or `#relay-drop` (which only changes its border).
    - `.icon-cell:focus-visible { outline-offset:1px }` is clipped at the `.icon-grid` edges by its `overflow-y:auto`.
    - `.recorder.recording { outline:none }` removes focus indication while recording.
18. **Overlay stacking depends on DOM order.** All `.overlay` elements are `z-index:30` (`:595`); the comment at `index.html:298` relies on source order. **Fix:** use explicit layers (2.6 rule 10).
19. **Popover doesn't follow layout changes.** `#popover` is positioned once from the slot rect (`renderer.ts:516–522`) and never closes on resize, so it detaches from its key when the window is resized.
20. **Duplicate rule:** `.picker` height is declared twice, `min(560px,100%)` at `:638` and `min(600px,100%)` at `:965`.
21. **Grid space at minimum size.** `.editor-foot` (`index.html:236`) is a permanent 4–6 line paragraph, and `#follow-row` is always expanded. At 720×560 they take about 170px from `.grid-wrap`, which squeezes keys below 60px. The grid also has no minimum, so the `--key` formula (`:416`) can shrink keys to nothing.
22. **Fixed sidebar width.** `.sidebar { width:300px; flex:none }` (`:99`) leaves the editor about 388px at 720px wide. `.editor-bar` doesn't wrap, so page tabs collapse to about 150px.
23. **Key accent bar touches the label.** `.slot .accent { bottom:3px }` against `.slot` `padding-bottom:4px` (`:431`, `:509`) means the accent bar touches the label's descenders on small keys. **Fix:** `.slot { padding-bottom: var(--space-sm) }`.
24. **Off-scale radii and raw colours.**
    - Radii of 6px and 10px.
    - Raw `#000` (`:783`), `#3a404b` (`:845`) and `#3a414d` (`:1121`, `:1255`, `:1202`).
    - About ten rgba literals of accent, ok, danger and warn.
    - The `.relay-transfer` radius is a literal `8px` instead of `var(--radius)` (`:1695`).
25. **Fixed widths on text containers:** `.snippet-row .snippet-text { max-width:220px }`, `.follow-input { width:160px }`, `.prompt { width:340px }` (no `max-width`), `.popover { width:240px }` (acceptable, but add `max-width: calc(100vw - 16px)`).
26. **Asymmetric paddings:** `.top { padding:14px 16px 12px }`, `.sidebar { padding:12px 12px 16px 16px }`, `.editor { padding:12px 16px }`, `.strip-view { gap:12px }` versus `.view { gap:8px }`.
27. **No reduced-motion handling** for the `.relay-drop` and `.relay-bar-fill` transitions. No `forced-colors` handling.
28. **`user-select:none` on `body`** prevents copying error text and paths (`#failures .message`, `#config-warning-text`, `#problem-text`, `#relay-dir`, `.wc-rows dd`).
29. **`aria-label="Pairing code"` on `<p id="code">`** is not reliably announced on a generic element. **Fix:** a visible "Pairing code" `.field-label` above it.
30. **Copy says "on the left".** It must change because there is no left column any more:
    - `clipboard.ts:213` "Add one under Snippets on the left first." → "Add one in Settings › Snippets first."
    - `clipboard.ts:222` "(Snippets, on the left)" → "(Settings › Snippets)"
    - `clipboard.ts:231` "under Clipboard history on the left" → "in Settings › Clipboard history"

---

## 8. Out of scope / must not change

**Behaviour, IPC and CSP.** None of these change:
- the `window.mobideck`, `mobideckRemoteInput`, `mobideckWebcam` and `mobideckRelay` APIs (`preload.cts`);
- the CSP meta (no inline `<style>`, no `style=""`, no inline scripts, no web fonts);
- two-click arming for Remove/Delete, textContent-only rendering, and the Escape handling order (`renderer.ts:776`, the capture-phase handler at `multistep.ts:386`, `profiles.ts:221`, `clipboard.ts:275`);
- `api.setStripPreview(view === 'strip' && visible)` must still fire only while the Touch strip tab is active.

**Ids queried by TS** (keep them, or change TS in the same commit):

```
a11y-grant a11y-help a11y-ok accessibility action-back action-cancel action-error action-fields action-form
action-form-icon action-form-title action-submit actions-list actions-search add-app add-folder add-page addresses
clip-add-page clip-enabled clip-max clip-state code config-warning config-warning-text deck-error deck-error-open
deck-error-text deck-import deck-import-cancel deck-import-confirm deck-import-dialog deck-import-error deck-import-name
deck-import-risky deck-import-risky-list deck-import-save deck-import-summary deck-list deck-message deck-new deck-prompt
deck-prompt-cancel deck-prompt-form deck-prompt-input deck-prompt-title decks delete-folder delete-page devices failures
folder-path follow-app-add follow-app-input follow-app-list follow-chips follow-default follow-enabled follow-page-name
follow-row gestures gestures-close gestures-rows gestures-title grid icon-auto icon-chooser icon-close icon-grid icon-note
icon-search icon-title open-profile page-info pairing pairing-qr pairing-qr-hint picker picker-actions picker-close
picker-list picker-refresh picker-search picker-status picker-tab-actions picker-tab-apps picker-title popover problem
problem-text prompt prompt-cancel prompt-form prompt-hint prompt-input prompt-title relay-blocked relay-card relay-clip
relay-dir relay-dir-change relay-drop relay-message relay-peer relay-receive-card relay-recv-clip relay-recv-files
relay-transfers remote-input rename-page retry ri-enabled ri-enabled-text ri-error ri-speed ri-speed-value server-name
snippet-add snippet-cancel snippet-chips snippet-delete snippet-dialog snippet-error snippet-form snippet-list snippet-name
snippet-text snippet-title status steps-add steps-add-pause steps-cancel steps-close steps-delay steps-editor steps-empty
steps-error steps-form steps-hint steps-label steps-label-field steps-list steps-title steps-total strip-app strip-controls
strip-enabled strip-error strip-error-text strip-escape strip-fn strip-open-profile strip-preview strip-status tab-deck
tab-strip tabs toast wc-copy wc-message wc-pill wc-rows wc-stream wc-url wc-window webcam
```

**Ids built from templates:**
- `${v}-view` → `deck-view`, `strip-view` (`renderer.ts:1312`);
- `picker-${t}` → `picker-apps`, `picker-actions`;
- `picker-tab-${t}`;
- `app-${i}`, `action-${i}` (picker `aria-activedescendant`).

**Ids created at runtime:** `pop-icon`, `action-label`, `action-peer`, `action-snippet`, `action-clip`, `shortcut-recorder`.

**Ids referenced only by markup or CSS:** `deck-import-title`, `steps-save`, `clipboard-card`, `snippets-card` (the `aria-labelledby` and `aria-controls` targets must keep matching).

**Data hooks:** `data-slot`, `data-path`, `data-entry`, `data-role` (`up`/`down`/`remove`), `data-gesture`.

**Class hooks queried by TS:** `.slot` (`closest`), `.drop-target`, `.invalid`, `.step-ms`.

**Elements whose `className` TS overwrites.** Never add structural classes to these; style them by id or by the existing class:
- `#status`
- `#toast`
- `#clip-state`
- `#wc-pill`
- `#deck-message`
- `#steps-total` (classList toggles only, so this one is safe)

**`main.ts` dev-capture selectors** (lines 756–939). These must keep working:
- `#add-app`, `#picker-close`, `#picker-tab-actions`
- `[data-entry="shortcut"]`, `#shortcut-recorder`
- `#grid .slot:not(.empty)`, `#pop-icon`, `#icon-close`, `#popover button`
- `#gestures-close`, `#steps-close`, `#tab-strip`

The tab-strip capture also needs the strip panel to become visible when `#tab-strip` is clicked, so keep a click handler on that button.

**Build.** `scripts/copy-renderer-assets.ts` copies only `index.html`, `styles.css` and the logo. A new TS module (for example `renderer/app-tabs.ts`) is fine because `tsc` compiles it and `renderer.ts` imports it. New CSS files or images need that script updated; prefer keeping a single `styles.css`.

**Small TS changes this spec needs (keep them minimal):**
1. A new `app-tabs.ts`: the tablist, roving tabindex, ⌘/Ctrl+1..6, `[data-goto-tab]`, `#follow-toggle` `aria-expanded`, and tab icons through `iconSvg`. Generalise `renderer.ts` `showView`/`View` to the six names, keeping `closePopover()` + `syncPreviewHold()` + `loadStrip()`.
2. `profiles.ts`: render `#deck-switcher` (an option per profile; `disabled` when `!valid`; selected = `active`; `change` → `run(() => api.selectProfile(id))`; hide `#deck-switcher-wrap` when `view` is undefined). Surface the outcome through a `toast` passed in from `renderer.ts`, because `#deck-message` is not visible from the header.
3. `renderer.ts`: pick the landing tab on the first render; close the popover on resize and on panel scroll; add `aria-controls="grid"`, roving tabindex and arrow keys to the page tabs.
4. `clipboard.ts`: the three copy strings in 7.30.

---

### Top 5 changes by impact
1. Six top-level tabs with a slim header and the deck switcher. This removes the 12-card sidebar and gives the key grid the full width.
2. One control height (32px) and one input style. This fixes most visible misalignments (7.2, 7.11).
3. A dialog overflow model (`safe center`, `max-height` in vh, internal scroll, explicit z-layers). This fixes the overlaps at 560px height (7.3, 7.4, 7.18).
4. A Deck panel diet: collapsible auto-switch, the help moved into `<details>`, and the key-grid `clamp` with min and max sizes. Keys stay at 70px or more at 720×560 and grow to 144px when there is room.
5. Accessibility token fixes: primary on `--color-accent-deep`, the danger fill, a 3:1 control border, one global focus ring with glow, and 32px hit targets.

### What already works well (keep it)
- The square-key container-query grid (`styles.css:412–420`) and the calm key look: a neutral surface with a thin user-colour accent bar, matching the phone.
- Careful security and UX behaviour: textContent-only rendering, two-click destructive confirms, inline form errors next to fields, and the import "risky actions" confirmation.
- Most lists already use ellipsis plus a `title`, and many interactive parts (picker listbox with `aria-activedescendant`, the relay progressbar, `role="alert"` on errors) already have correct ARIA. The redesign mainly needs to make this consistent, not invent it.
