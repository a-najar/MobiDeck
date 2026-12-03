# Final test plan (Kotlin desktop companion)

Checks that automated runs deliberately skip. Agents never trigger macOS privacy prompts, so every
OS edge in tests and end-to-end runs is a fake or a dry run. Run these by hand on a Mac before the
switch-over from the Electron companion.

## Needs the user's Mac permissions

### Phase 4 (clipboard history, snippets, v1.6 relay)

- [ ] **Clipboard history with the real JXA reader.** In the beta app, switch Clipboard history on,
      connect a phone, copy text in any app. The phone's Clipboard page shows a preview within about
      a second. Copy a password from 1Password (concealed type): it never appears.
- [ ] **pasteClip for real.** Press a Clipboard-page key: the text is typed into the frontmost app
      (osascript / Accessibility; the first run may ask for Accessibility or Automation permission).
- [ ] **Snippet with `{clipboard}`** types the current clipboard text (real `Clipboard.readText`).
- [ ] **Relay clipboard into the real pasteboard.** Two computers (or the beta app plus the Electron
      app on another Mac): "Copy from A → paste on B" on the phone; ⌘V on B pastes the text. Repeat
      with a copied picture (PNG through AWT `ImageIO`).
- [ ] **"Send clipboard" from the Transfers window** reads the real AWT clipboard: copied text goes
      as text even when the app also put a picture on the clipboard (copy cells in Numbers, text in
      Pages or Word), a copied picture as a PNG, copied Finder files as their names (as the
      Electron companion does).
- [ ] **A stalled clipboard helper** never hangs history: with history on, keep copying while the
      system is under load; previews keep updating (the helper is killed after 5 s).
- [ ] **File pickers.** "Send files…" / "Send folder…" open the macOS `FileDialog` (folders with
      `apple.awt.fileDialogForDirectories`); "Change…" for the save folder.
- [ ] **Real downloads folder.** Received files land in `~/Downloads/MobiDeck` (not the data folder),
      ` (2)` names on collisions; the folder may need the Downloads folder permission.
- [ ] **"Show in Finder"** (`open -R`) selects the received file.
- [ ] **Received-file notification** shows (if notifications are implemented as more than log lines).
- [ ] **Drag and drop** onto the Transfers screen — not implemented in phase 4 (pickers only).

Covered without permissions (phase 4 integration run): two headless harnesses (7712 / 7713, temp
`MOBIDECK_HOME`, fake clipboards, dry-run actions) with the Android emulator paired to both —
clipboard text A → B, a 2 MB file A → B (sha256 match), cancel mid-transfer (CANCELLED on both
sides, `.partial` cleaned), clipboard history previews on the phone's Clipboard page and a
pasteClip press logged as a dry run.

Re-checked after the review fixes (same setup, Android emulator): clipboard A → B, a 2 MB file
A → B (sha256 equal) sent twice (the second saved as `final-2mb (2).bin`), cancel of a 300 MB
transfer (Cancelled on both sides, `.partial` empty), clipboard B → A from the phone's panel,
history previews on the Clipboard page and a dry-run pasteClip. Screenshots
`build/desktop-p4-final-*.png`.

### Phase 5 — CAMERA-IO (extension link, MJPEG stream for OBS)

- [ ] **The real Camera Extension on 127.0.0.1:7719** (needs the system-extension approval). With the
      MobiDeck Camera Extension installed and enabled, start the beta app: the log says "connected to
      the MobiDeck camera extension (127.0.0.1:7719)". Select "MobiDeck Camera" in FaceTime / Zoom:
      the extension's demand reaches the phone, the phone's video shows in the call. Disable and
      re-enable the extension: the app reconnects within 10 s without a restart.
- [ ] **OBS with the real stream on 127.0.0.1:7720.** Add a Browser Source `http://127.0.0.1:7720/webcam`
      (1280×720): the phone's video letterboxed on black, the placeholder about once a second while
      the phone is off. With the Electron app still running on 7720 the beta app only warns that the
      port is in use (the OBS route is off), nothing else breaks.

Covered without permissions (CAMERA-IO unit runs): the link against an in-process fake extension
on ephemeral ports (hello + source, demand, frames byte for byte, drop past 2 MiB, back-off
1 s → 10 s on a manual clock, oversized / unknown / malformed frames) and the MJPEG server on
ephemeral ports (multipart parts, placeholder timing, 4 viewers + 503, 403 for foreign Hosts,
page + CSP, 404 / 405 / HEAD, drop-not-queue for a stalled viewer, taken port).

### Phase 5 — WEBCAM-UI and the exit check

- [ ] **The "MobiDeck Webcam" window on screen** (launches the desktop window, so it was never opened
      here). Status → Webcam card → "Open webcam window": a 1280×720 window titled "MobiDeck Webcam"
      shows the phone's video letterboxed on black; closing it drops the window's demand (the phone
      stops when nothing else wants video); "Open" again brings the open window forward.
- [ ] **"Copy" on the Webcam card** puts the stream page URL on the real clipboard.
- [ ] **A real phone camera** (Android device and iPhone) streaming through the beta app to the
      real Camera Extension (see CAMERA-IO above).

Covered without permissions (exit check, 2026-12-03): the harness with the fake extension on 7741
and the MJPEG server on 7742; the Android emulator's virtual camera streamed to it (frames in the
fake extension and in `/webcam.mjpg`, an extension demand of 640×360@15 reached the phone, the
placeholder after Stop, 403 / 503); the iOS simulator paired and opened Webcam mode. The Webcam card
and window content are headless renders (`desktopApp/build/screens/webcam-*.png`).

### Phase 5 — review fixes

- [ ] **The "MobiDeck Webcam" window over a long call** (D32): open it with the phone streaming
      1280×720@30 for 30 minutes; the app's memory (Activity Monitor) stays flat, no torn or
      flickering frames. Pause the phone's camera (e.g. take a call on it) without leaving Webcam
      mode: within ~1.5 s the window shows "Waiting for the phone…" instead of a frozen picture.
- [ ] **OBS Browser Source still works with the cross-site refusal**: the Browser Source on
      `http://127.0.0.1:7720/webcam` and on `http://127.0.0.1:7720/webcam.mjpg` both show video; a
      web page on another site embedding `<img src="http://127.0.0.1:7720/webcam.mjpg">` gets
      nothing and the Webcam card's "Stream viewers" stays 0.
- [ ] **VoiceOver on the Webcam card**: "Use in Zoom/Meet with OBS" is announced with Collapsed /
      Expanded and changes when activated.

Covered without permissions: the MJPEG server's head deadline, pending-connection cap, cross-site
403 and close racing accepts on ephemeral ports; the window's staleness, clear vs. decode and
bitmap reuse in unit tests; the e2e re-check on the Android emulator (`build/desktop-p5-final-*`).

### Phase 6 — PACKAGING (DMG, Info.plist, JVM options, AppCDS, notarization)

Build with `scripts/package-mac.sh` (ad-hoc) or
`CSC_NAME="Developer ID Application: …" scripts/package-mac.sh --notarize` (needs `scripts/mac/sign-app.sh`).

- [ ] **Install from the DMG on a clean user account.** Open
      `desktopApp/build/packaging/dmg/MobiDeck-Beta-<v>-arm64.dmg`: "MobiDeck Beta" and an Applications
      link, the MobiDeck icon; drag it over, eject, launch from /Applications. No Dock icon
      (LSUIElement), the tray icon appears, "Show window" opens the window; the Electron "MobiDeck"
      keeps running next to it (other bundle ID, 7711 vs 7710).
- [ ] **First-run prompts carry the usage strings**: Local Network ("…announces this computer on your
      local network…") when a phone first discovers it; Automation (Apple Events) on the first media /
      keystroke key; Camera, if macOS asks the extension host.
- [ ] **Gatekeeper with a Developer ID build**: `--notarize` with `NOTARY_KEYCHAIN_PROFILE` (or
      `APPLE_ID` / `APPLE_TEAM_ID` / `APPLE_APP_SPECIFIC_PASSWORD`) ends with "notarized and stapled"
      for the .app and the DMG; `spctl -a -vv -t install <dmg>` and `spctl -a -vv <app>` say
      "Notarized Developer ID"; the app opens on another Mac without the "unidentified developer"
      alert, also offline (stapled ticket). Agents never run it (the user's identity).
- [ ] **AppCDS after a real install**: with a temp `MOBIDECK_HOME`,
      `JAVA_TOOL_OPTIONS=-Xlog:cds "/Applications/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta" --headless help`
      shows no "different version" / "mismatch" warning (checked here from the mounted DMG only, not
      after a Finder copy).
- [ ] **The windowed app with the packaged JVM options**: open the window, every section and the
      webcam window; no "restricted method" warnings for the app in Console (D20).
- [ ] **`-Xmx768m` against a 64 MiB relay clipboard transfer** (D26): send a 64 MiB clipboard item to
      the packaged beta while its webcam window shows the phone; no OutOfMemoryError in the log, the
      memory in Activity Monitor settles afterwards.

Covered without permissions (PACKAGING, 2026-12-03): `scripts/package-mac.sh` ad-hoc end to end (app
166 MB, DMG 71 MB); `scripts/check-mac-bundle.sh --run` on the built app (Info.plist keys, `.cfg`
options, runtime modules, `codesign --verify --deep --strict`, the headless start listening on 7712
in 0.39 s with no osascript child); the DMG mounted `-nobrowse` inside the build folder (signature
valid, AppCDS mapped from there); never registered with LaunchServices; `notarize-mac.sh --plan` only.
