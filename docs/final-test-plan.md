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
- [ ] **"Send clipboard" from the Transfers window** reads the real AWT clipboard (text, picture,
      and copied Finder files → sent as files).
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
