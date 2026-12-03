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
- [ ] **Gatekeeper with a Developer ID build**: `--notarize` with `NOTARY_KEYCHAIN_PROFILE` (saved once
      with `xcrun notarytool store-credentials`; or an App Store Connect API key in `NOTARY_API_KEY` /
      `NOTARY_API_KEY_ID` / `NOTARY_API_ISSUER` — a password is never passed on argv) ends with "notarized and stapled"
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

### Phase 6 — SIGNING-EXTENSION (hardened runtime, signing, the embedded Camera Extension)

Needs the user's Developer ID (team 9647KTC422), a Developer ID provisioning profile for
`dev.youdroid.mobideck.companion.beta` with the System Extension capability, and the Mac's
system-extension approval. Agents only ran the ad-hoc structure build.

- [ ] **Developer ID signing.** `CSC_NAME="Developer ID Application: … (9647KTC422)"
      MOBIDECK_PROVISION_PROFILE=<profile> scripts/mac/sign-app.sh "<app>"` (sign-app.sh sets the
      extension's `CMIOExtensionMachServiceName` to `9647KTC422.dev.youdroid.mobideck.camera.extension`
      from the same team; `check-mac-bundle.sh` fails a team-signed bundle without the prefix). `codesign -dv --verbose=4` on the
      app shows `flags=…(runtime)` and the team; `codesign -d --entitlements - <app>/Contents/MacOS/mobideck-sysext`
      shows `com.apple.developer.system-extension.install`; `spctl -a -vv <app>` after notarization says
      "Notarized Developer ID". The keychain may ask to allow codesign the first time.
- [ ] **`mobideck-sysext` is allowed to launch with its restricted entitlement** (review finding,
      phase 6, follow-up D34): run `"<app>/Contents/MacOS/mobideck-sysext" status` from Terminal on
      the signed, notarized beta. It must print a JSON line. If it is killed at once (no output,
      Console: AMFI "No matching profile found" / "Restricted entitlements not validated"), the
      secondary executable cannot use the app's profile: move the activator into an app-like helper
      bundle (D34) before relying on the Webcam card. Until then the card shows "did not answer …
      the OBS route below works without it".
- [ ] **The signed JVM starts under the hardened runtime with the window** (the agents only ran it
      headless): open the installed beta; the window and tray come up (Skiko loads under
      `disable-library-validation`), a key press works, the relay sends a file (JNA).
- [ ] **Notarization** (`scripts/notarize-mac.sh`, PACKAGING): accepted with no "binary not signed" /
      "hardened runtime not enabled" issues for the jar-embedded `libskiko-*.dylib` and
      `libjnidispatch.jnilib` (sign-app.sh signs them inside the jars).
- [ ] **Install the camera from the Webcam card.** With MobiDeck Beta in /Applications: the card's
      "MobiDeck Camera extension" row says "Not installed" → "Install camera" → "Needs approval" →
      "Open System Settings" opens Login Items & Extensions → allow it under Camera Extensions → within
      5 s the row says "Active", and "MobiDeck Camera" is listed in FaceTime / Photo Booth.
      Check that `mobideck-sysext` as a second executable in `Contents/MacOS` is accepted as the
      requesting app (its main bundle is MobiDeck Beta.app, the profile is the app's). **If sysextd
      rejects it** (missing entitlement / extension not found), the fallback is to make the helper a
      nested app (`Contents/Library/Helpers/MobiDeck Camera Installer.app` with its own profile and the
      extension inside it) — the Kotlin side only needs the helper path changed.
- [ ] **Run from outside /Applications** (e.g. the DMG or Downloads): "Install camera" ends in "Move
      “MobiDeck Beta” to the Applications folder, open it from there, and try again."
- [ ] **Replacement next to the Electron-era MobiDeckCamera.app** (same extension ID, same team):
      with MobiDeckCamera.app's extension active, the beta's row says "Active" without a new request.
      After a newer extension build is embedded in the beta, "Install camera" replaces it (no second
      camera, FaceTime keeps the device); with an *older* one embedded, the beta keeps the installed
      copy ("kept-newer" → the row re-checks and stays "Active").
- [ ] **Ownership after deleting a host**: the extension belongs to the app that last activated it.
      Delete that app from /Applications → "MobiDeck Camera" disappears from FaceTime; the other app's
      card says "Not installed" and re-installs it.
- [ ] **Restart required**: replacing an extension in use may answer `willCompleteAfterReboot` → the
      row says "Restart required" until the restart.
- [ ] **The real camera after activation**: the beta's log says "connected to the MobiDeck camera
      extension (127.0.0.1:7719)" (CAMERA-IO checks above, now with the embedded copy).

Covered without permissions (agent run): `createDistributable` (beta, Corretto 17) → `embed-camera-extension.sh`
(extension built with `CODE_SIGNING_ALLOWED=NO`, structure checks, helper `--self-test`) →
`sign-app.sh` ad hoc → `codesign --verify --deep --strict` ok, launcher `flags=adhoc,runtime` with
the entitlements; `MOBIDECK_SYSEXT_DRY_RUN=1 mobideck-sysext check|status` inside the bundle →
`{"state":"unsupported","code":"adhoc-signature"}` (no request submitted); the headless check of the
signed bundle (temp `MOBIDECK_HOME`, camera ports 7721/7722, port 7712) listened and stopped on
SIGTERM; no `osascript` or helper process; `lsregister -u` afterwards. The activator, the reply
mapping and the card's states are unit-tested over `ScriptedHelperCommand` / `FakeSystemExtensionActivator`;
renders in `desktopApp/build/screens/webcam-extension-*.png`.

### Phase 6 — LOGIN-SWITCH (start at login, tray-only start, migration note, the switch)

Runbook: [switch-over.md](switch-over.md). All of these need the installed, signed beta.

- [ ] **SMAppService registration** (Developer ID build, macOS 13+): Settings › Start at login on.
      System Settings › General › Login Items lists "MobiDeck Beta" under Allow in the Background;
      `sfltool dumpbtm | grep -A5 companion.beta.login` shows the agent. If macOS asks for approval
      the row shows "Allow in the background" + **Allow in System Settings**; the button opens Login
      Items and the row turns into a plain "on" toggle within ~2 s of allowing it.
- [ ] **Registration loads the job at once**: right after switching it on, no second MobiDeck Beta
      appears in the menu bar (the job runs `mobideck-login-helper launch --at-login`, which opens
      the already running app through LaunchServices; `ps` shows one `MobiDeck Beta` process and no
      lingering `mobideck-login-helper`).
- [ ] **Switching it off in a copy that was started at login keeps it running** (review finding,
      phase 6): log in so the beta starts through the agent, open the window, Settings › Start at
      login off → the app, its server and phone connections stay up. Same with the item switched off
      in System Settings › Login Items. (Were the job the app, launchd would terminate it.)
- [ ] **Login launch is tray only**: log out and in; MobiDeck Beta is in the menu bar with no window;
      "Show window" opens it; phones connect on 7711.
- [ ] **Ad-hoc build falls back**: an ad-hoc signed beta's toggle still turns on (ServiceManagement
      refuses; `~/Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.fallback.plist` appears with
      `open -a … --args --at-login`); after a re-login the app is in the menu bar without a window;
      switching it off removes the file.
- [ ] **Switching it off** unregisters the agent (Login Items no longer lists it) and removes any
      fallback plist; a re-login starts nothing.
- [ ] **Fallback first, Developer ID later** (review finding, phase 6): with the fallback LaunchAgent
      on (ad-hoc build), install a Developer ID build and switch Start at login off and on: it
      registers through SMAppService (the fallback's label `…beta.login.fallback` no longer collides
      with the agent's `…beta.login`), and the fallback plist is gone.
- [ ] **Helper signature**: `codesign -dv "MobiDeck Beta.app/Contents/MacOS/mobideck-login-helper"`
      shows the app's identity and hardened runtime (SIGNING-EXTENSION's `sign-app.sh`).
- [ ] **First-run note**: with the Electron app's `~/.mobideck` in place and no `desktop-app.json`,
      the beta's first window shows the note with the right counts of paired phones and decks;
      "Got it" hides it, and it never comes back (also not after a restart). With an empty data
      folder no note appears.
- [ ] **Stable switch dry run** (on the user's Mac only, Electron quit first): the stable build's
      Info.plist has `dev.youdroid.mobideck.companion` / "MobiDeck"; `--headless start --no-os`
      with a temp `MOBIDECK_HOME` listens on 7710 (`--no-os`: no mDNS or osascript under the Electron
      app's identity); the Electron login item was switched off before the replacement, so a re-login
      opens the stable app tray only.
- [ ] **Stable takes over the Electron login item** (review finding, phase 6): leave the Electron
      app's "Start at login" **on**, replace it with the stable build and open it once. Login Items
      no longer lists the Electron-style item, the Settings row says on, and a re-login starts the
      stable app in the menu bar only (no window). `mobideck-login-helper legacy-status` from
      Terminal prints `notRegistered`.
- [ ] **Rollbacks leave no login item behind**: stage 1 and stage 2 rollbacks in switch-over.md
      start with Start at login off in the app being removed; afterwards Login Items lists nothing for
      it and `~/Library/LaunchAgents` has no `dev.youdroid.mobideck.companion*.plist`.

Covered without permissions: the SMAppService item over a dry-run helper (register / refused →
LaunchAgent fallback / requires approval / not found / broken helper), the LaunchAgent in a temp
home, the factory over a temp bundle, the helper process edge with a shell script, the instance lock,
the Settings row and its re-check loop, the migration record over a temp data folder (unknown keys
kept), the stable channel table (`ReleaseChannelSwitchTest`); since the review fixes also
`EmbedScriptsTest` (the real `embed-login-helper.sh` on a fake `.app` in a temp dir: helper built and
run with `--help` only, the generated agent plist parsed, `check-mac-bundle.sh`'s login checks pass),
the adoption of the Electron `.mainApp` item over the fake helper, the separate fallback label, and
`check-mac-bundle.sh` failing a bundle without the helper / agent plist or with an agent whose job
is the app. Before the review only the template was checked, not the generated plist.

### Phase 6 — INTEGRATION

- [ ] **The first start from a freshly mounted DMG took 4.8 s** (later starts 0.32-0.36 s, AppCDS
      mapped). Check on the user's Mac whether the first launch of the installed, notarized beta is
      also slow (Gatekeeper's first assessment) and whether a second launch is fast.
- [ ] **mDNS of the packaged beta** (the Local Network prompt): agents ran the packaged app only with
      `--no-os` (no mDNS). Open the installed beta, allow Local Network, and check the phone lists it
      under Nearby computers.

Covered without permissions (INTEGRATION): `scripts/package-mac.sh` ad hoc end to end with the login
helper and the Camera Extension embedded and signed inside-out; the DMG attached `-nobrowse -readonly`
in the build folder; the packaged launcher `--headless start --no-os` on 7745 paired with the Android
emulator by deep link, key presses logged as dry runs; the DMG and the .app deleted afterwards.

Covered without permissions (REVIEW FIXES, 2026-12-04): the DMG rebuilt ad hoc and mounted read-only;
`check-mac-bundle.sh --run` passed on the mounted app (login helper and agent plist checks, headless
start on 7712 in 0.41 s, no osascript); the embedded agent plist runs `mobideck-login-helper launch
--at-login` (the helper only ever ran `--help`); the packaged launcher `--headless start --no-os` on
7745 paired with the Android emulator by deep link and logged two presses as dry runs
(`build/desktop-p6-final-android-packaged.png`); no osascript, sysext or login-helper process.

## Needs a Windows PC (or VM)

### Phase 7 — WIN-EDGES (key presses, input helper, readers and setters on Windows)

Every Windows edge now starts PowerShell as `-EncodedCommand` (the reference used `-Command`), so
these checks also prove that each reference script survives the new argv. Run the beta from the MSI
on Windows 10 and 11 with a phone paired; nothing here needs admin rights.

- [ ] **Keys**: hotkeys `ctrl+shift+escape` (Task Manager), `alt+f4`, `ctrl+/` and `ctrl+]` in an
      editor; `win+d` and `f20` answer "Not available on this computer".
- [ ] **Media keys**: play / pause, next, previous with Spotify and the Media Player app; volume up /
      down / mute change the system volume (the OSD shows).
- [ ] **Typed text** into Notepad: `say "hi" — 'ok'`, `+^%~(){}[]`, a line break and a tab, `é ü ß`,
      `👍🏽` and CJK text arrive exactly (SendKeys); the same strings through the remote keyboard
      (SendInput, `t <base64>`).
- [ ] **openApp** with an exe name (`notepad`) and a Start menu `.lnk` picked in the editor (a path
      with spaces and `&`); **openUrl** (default browser); a **shell** key (`Get-Date | Out-File …`)
      runs as PowerShell; the catalog's Lock screen key locks.
- [ ] **Trackpad / remote input**: move, scroll both ways, left / right / middle click and drag,
      modifier keys (`ctrl+c`, `alt+tab`, the Windows key as `cmd` / `win`); switching remote input off
      in Settings releases a held button; Task Manager shows one `powershell.exe` helper, gone after
      quitting MobiDeck (also after killing it: the helper ends with its parent).
- [ ] **Dry run** (`--dry-run`): presses and slider moves are only logged; the input helper answers
      `ok dry` and nothing moves.
- [ ] **Clipboard history**: copies from Notepad and a browser show up within ~2 s (Unicode intact);
      a password copied from Bitwarden / KeePassXC / 1Password (they set
      `ExcludeClipboardContentFromMonitorProcessing`) is never listed and `{clipboard}` stays empty for
      it; a 3,000-char copy is skipped.
- [ ] **Foreground app follow**: switching between Notepad, a browser and Teams changes the strip's
      app region and the followed page; switching to the MobiDeck window keeps the previous app.
- [ ] **Volume / brightness sliders**: the volume slider follows the system volume both ways (Core
      Audio); brightness on a laptop panel moves both ways (WMI); on a desktop monitor without WMI
      brightness the brightness slider stays unavailable.
- [ ] **App list and icons**: the editor's app picker lists Start menu apps of all users and this
      user (no uninstallers / readmes); an app key's icon appears (32×32 scaled, as the reference); a
      picture file (`.jpg` with spaces in the path) becomes a key image.
- [ ] **Outlook unread**: with classic Outlook running the unread live key shows the inbox count;
      with Outlook closed it shows "Not running" and Outlook is not started. Meeting keys bring Zoom /
      Teams forward (only when running) and send their shortcut.

Covered without Windows (WIN-EDGES, macOS with `Platform.Windows` and fakes): the Windows cases of
`build-commands.test.ts`, `meeting.test.ts`, `levels.test.ts`, `frontmost.test.ts`,
`os-reader.test.ts`, `platform-commands.test.ts`, `commands.test.ts` / `service.test.ts` (scripts
compared after decoding `-EncodedCommand`), and `windowsEdges` end to end over `ScriptedWindowsProcess`
/ `FakeHelperSpawner` / `FakeLineSpawner` (`ST/windows/WindowsEdgesTest`: presses and their failures,
dry run, remote-input stdin lines, slider monitor and setters, foreground app, clipboard polls
including concealed copies, key pictures, Outlook unread, the Mute toggle); the resources against the
TypeScript constants (`helper-scripts-sync.test.ts`). On the Windows CI job `WindowsRunnersTest` also
runs its guarded check: a real `powershell.exe` gets quotes, spaces and Unicode intact through
`-EncodedCommand`, `env` and stdin, and `-STA` gives an STA thread (read-only, prints and exits).

### Phase 7 — WIN-PACKAGING (MSI, firewall, mDNS, start at login, one copy, signing)

Needs a Windows 10/11 PC or VM (a standard user account plus an administrator's password for the UAC
checks), WiX 3 and a JDK 17 with jpackage. Nothing here was run on Windows by the agent: every piece is
unit-tested on macOS with fakes (`WindowsFirewallTest`, `WindowsLoginItemTest`, `WindowsDiscoveryTest`,
`FirewallViewModelTest`, `AppLaunchTest`, `WindowsPackagingTest`), the PowerShell scripts were never
parsed by PowerShell (no `pwsh` on the Mac): the first Windows CI run is their syntax check.

- [ ] **Build**: `powershell -File scripts\package-windows.ps1 -Channel beta -Version 1.0.0 -Plan`
      prints the four steps; without `-Plan` it writes
      `desktopApp\build\packaging\main\msi\MobiDeck Beta-1.0.0.msi` and the app image
      `…\app\MobiDeck Beta\MobiDeck Beta.exe`; `-Channel stable` without `-AllowStable` exits 2.
- [ ] **Install per user without UAC**: as a standard user, double-click the MSI: no UAC prompt, no
      folder chooser; the app lands in `%LOCALAPPDATA%\MobiDeck Beta`; Start menu › MobiDeck › MobiDeck
      Beta and a desktop shortcut exist, both with the MobiDeck icon; Apps & features lists "MobiDeck
      Beta" with the icon. Launching it shows no console window.
- [ ] **Upgrade**: build 1.0.1, install it over 1.0.0: one entry in Apps & features (same upgrade code
      `86BAD44A-…`), version 1.0.1, settings and paired phones kept. A stable MSI installs next to the beta.
- [ ] **Uninstall** from Apps & features: `%LOCALAPPDATA%\MobiDeck Beta` is gone, `%USERPROFILE%\.mobideck`
      (decks, paired phones) stays, the `HKCU\…\Run` value is left only if the user had it on (Windows
      uninstallers do not know it; switch it off in the app first; note for the release notes).
- [ ] **Firewall prompt, first run**: on a PC whose Wi-Fi is a *Private* network, the first start shows
      "Let phones on this network connect" above the window (`build/screens/firewall-prompt.png`). If
      Windows' own "Windows Defender Firewall has blocked some features" dialog appears too, click
      Cancel (as a standard user would) and check the MobiDeck prompt still works (the cancelled dialog
      leaves block rules; "Allow…" turns them into allow rules with `netsh … set rule name=all
      program=… new action=allow` — confirm netsh accepts `name=all` with `set`).
- [ ] **UAC**: "Allow phones on this network" shows exactly one UAC prompt for netsh.exe; **No** →
      the banner says Windows did not change the firewall, Settings › Phones on this network still
      offers "Allow…"; **Yes** → "Phones on this network can now reach MobiDeck Beta", Settings shows
      Allowed; `Get-NetFirewallRule -DisplayName "MobiDeck Beta (TCP 7711)"` shows one inbound allow rule
      for `…\MobiDeck Beta.exe`, profiles Private, Domain. The prompt never shows again on the next start.
- [ ] **A phone connects** over Wi-Fi to the beta on 7711 after the rule exists (and not before, on a
      PC where the firewall is on), pairing included.
- [ ] **Public network**: set the Wi-Fi to Public: Settings shows the "This network is set to Public…"
      text with "Check again"; no prompt, no elevation.
- [ ] **Firewall off** (Windows Security › Firewall off for every profile): no prompt, no Settings row.
- [ ] **mDNS from a phone**: with the rule in place the phone lists the PC under Nearby computers, with
      WSL / Hyper-V / VirtualBox / a VPN (Tailscale, WireGuard) running: the advertised addresses are the
      Wi-Fi / Ethernet ones only (Status shows them), and with Bonjour (iTunes) installed it still works.
      Before the rule: the Status screen says Windows is blocking MobiDeck from the local network.
- [ ] **Start at login**: Settings › Start at login on → `reg query HKCU\Software\Microsoft\Windows\CurrentVersion\Run /v "MobiDeck Beta"`
      shows `"C:\Users\…\AppData\Local\MobiDeck Beta\MobiDeck Beta.exe" --at-login` (quotes intact).
      Sign out and in: MobiDeck Beta is in the tray with no window. Task Manager › Startup apps lists it;
      disabling it there turns the Settings toggle off; turning the toggle on again re-enables it in
      Task Manager. Off removes the value.
- [ ] **Stable takes over the Electron app's login item** (switch-over only): with the Electron app's
      start at login on (a Run value `electron.app.MobiDeck` or `dev.youdroid.mobideck.companion`),
      the first start of the stable MSI replaces it with a `MobiDeck` value (`--at-login`); the beta
      never touches it.
- [ ] **Second launch**: with the app in the tray and its window closed, start it again from the Start
      menu: no second tray icon, no "port in use", the running copy's window comes to the front within
      ~½ s; the second process exits. A login launch while it runs exits silently.
      `%LOCALAPPDATA%\MobiDeck\dev.youdroid.mobideck.companion.beta.lock` / `.show` exist.
- [ ] **Authenticode**: with a code-signing certificate, `WINDOWS_CERT_PFX_BASE64` +
      `WINDOWS_CERT_PASSWORD` (or `WINDOWS_CERT_SHA1`) set, `package-windows.ps1` signs the launcher
      before the MSI and then the MSI; `Get-AuthenticodeSignature` on both says Valid with a timestamp;
      the imported certificate is gone from Cert:\CurrentUser\My afterwards; no password in the log.
      SmartScreen on a second PC shows the publisher.
- [ ] **AppCDS on Windows**: measure the packaged start (`--headless start --no-os`, port poll) on the
      Windows CI job; add a Windows archive only if it pays like on macOS (~13 %).

### Phase 7 — CI

The workflow (`.github/workflows/mobideck-desktop.yml`, see `docs/ci.md`) cannot run from a Mac
checkout: agents validated it with `actionlint` 1.7.12 (with shellcheck) only.

- [ ] **First run on a real pull request** (user): both `desktop` jobs and `companion-node` green; the
      DMG and MSI artifacts download and are named `MobiDeck-Beta-1.0.<run>-macos-dmg` /
      `…-windows-msi`.
- [ ] **Windows test steps**: the first Windows run is the first time `:desktop:server:test` and
      `:desktopApp:test` run on Windows. Tests that assume POSIX beyond the guarded list in
      `docs/ci.md` (e.g. `/`-separated paths compared as strings) show up there; guard them (guard
      line only) or fix the production path if it is a real Windows bug.
- [ ] **Windows smoke test**: `scripts/ci/smoke-windows.ps1` never ran (no PowerShell here). Check
      that the GUI launcher writes "Pairing code:" to the redirected stdout (then the pairing checks
      run instead of `skip:`), that `Stop-Process` stops it, and that no `powershell.exe` child shows
      up with `--no-os`.
- [ ] **Signing paths** (only with secrets): the macOS keychain import + `CSC_NAME`, and
      `sign-windows.ps1` on the MSI once WIN-PACKAGING lands. Not exercised by agents.

Covered without permissions (CI): `node --test scripts/ci/*.test.mjs` (21 tests: the smoke client
against a fake companion with each protocol fault, its CLI, and `smoke-unix.sh` end to end: pass,
protocol failure, SIGTERM ignored, early exit, bad usage); `smoke-unix.sh --require-pairing` against
the real `mobideck-server start --port 7799 --no-os` (installDist) and against the packaged
`MobiDeck Beta.app` launcher (`:desktopApp:createDistributable`, `--headless start --port 7799
--no-os`, temp `MOBIDECK_HOME`): all six handshake checks ok, stopped on SIGTERM, no osascript; the
bundle unregistered from LaunchServices afterwards.
