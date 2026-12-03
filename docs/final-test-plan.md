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

### Phase 6 — LOGIN-SWITCH (start at login, tray-only start, migration note, the switch)

Runbook: [switch-over.md](switch-over.md). All of these need the installed, signed beta.

- [ ] **SMAppService registration** (Developer ID build, macOS 13+): Settings › Start at login on.
      System Settings › General › Login Items lists "MobiDeck Beta" under Allow in the Background;
      `sfltool dumpbtm | grep -A5 companion.beta.login` shows the agent. If macOS asks for approval
      the row shows "Allow in the background" + **Allow in System Settings**; the button opens Login
      Items and the row turns into a plain "on" toggle within ~2 s of allowing it.
- [ ] **Registration loads the job at once**: right after switching it on, no second MobiDeck Beta
      appears in the menu bar (the login launch finds the instance lock and quits; `ps` shows one
      `MobiDeck Beta` process).
- [ ] **Login launch is tray only**: log out and in; MobiDeck Beta is in the menu bar with no window;
      "Show window" opens it; phones connect on 7711.
- [ ] **Ad-hoc build falls back**: an ad-hoc signed beta's toggle still turns on (ServiceManagement
      refuses; `~/Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.plist` appears with
      `open -a … --args --at-login`); after a re-login the app is in the menu bar without a window;
      switching it off removes the file.
- [ ] **Switching it off** unregisters the agent (Login Items no longer lists it) and removes any
      fallback plist; a re-login starts nothing.
- [ ] **Helper signature**: `codesign -dv "MobiDeck Beta.app/Contents/MacOS/mobideck-login-helper"`
      shows the app's identity and hardened runtime (SIGNING-EXTENSION's `sign-app.sh`).
- [ ] **First-run note**: with the Electron app's `~/.mobideck` in place and no `desktop-app.json`,
      the beta's first window shows the note with the right counts of paired phones and decks;
      "Got it" hides it, and it never comes back (also not after a restart). With an empty data
      folder no note appears.
- [ ] **Stable switch dry run** (on the user's Mac only, Electron quit first): the stable build's
      Info.plist has `dev.youdroid.mobideck.companion` / "MobiDeck"; `--headless start --dry-run`
      with a temp `MOBIDECK_HOME` listens on 7710; the Electron login item was switched off before
      the replacement, so a re-login opens the stable app tray only.

Covered without permissions: the SMAppService item over a dry-run helper (register / refused →
LaunchAgent fallback / requires approval / not found / broken helper), the LaunchAgent in a temp
home, the factory over a temp bundle, the helper process edge with a shell script, the instance lock,
the Settings row and its re-check loop, the migration record over a temp data folder (unknown keys
kept), the stable channel table (`ReleaseChannelSwitchTest`); `embed-login-helper.sh` run on a fake
`.app` under `desktopApp/build/` (arm64 and universal; the helper only ever run with `--help`).
