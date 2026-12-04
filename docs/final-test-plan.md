# Final test plan: the checks only you can run

This is one ordered checklist of everything the agents could not check in phases 1-7 of the Compose
desktop companion and in the KMP phone work. It covers:

- every "Needs the user" item from the old phase sections of this file;
- F4, F17 and F18 in [kmp-fixes.md](kmp-fixes.md);
- the user steps in [release-plan.md](release-plan.md): step 3 (A1), step 5 (B0) and step 6 (A4);
- D8, D16, D17, D21, D27, D29, D32, D34, D35, D36, D37, D38 and D39 in
  [desktop-compose-plan.md](desktop-compose-plan.md);
- the runbook in [switch-over.md](switch-over.md).

The agents never trigger a macOS privacy prompt, never sign with your identity, never install into
`/Applications`, and have no Windows PC. Everything they could check with fakes, dry runs, the
Android emulator and the iOS simulator is listed under "Already covered" at the end of each section.

**Order.** Work through A → B → C → D → E. A produces the signed builds that B and C need. B and C
can be done in either order. D needs a Windows PC and can run in parallel with B and C. E comes last:
**`desktop-companion/` is deleted only after A-D pass.**

**Tracking.** Every section (A1-A4, B0-B5, C1-C8, D1-D6, E1-E8) has an issue titled `Test <ID>: …` on the
[MobiDeck Roadmap](https://github.com/users/a-najar/projects/2) board; close it when its checks pass.

**How to report.** Tick the box here and add a short note under the item, with the date, the build
(e.g. `MobiDeck Beta 1.0.42`) and the device. When an item fails, leave it unticked, write
`FAILED: <one line>` under it, and open the follow-up where the item's **Report** line says:

- **Desktop:** a new `D<n>` entry in [desktop-compose-plan.md](desktop-compose-plan.md) › Follow-ups.
- **Phone:** a new `F<n>` entry in [kmp-fixes.md](kmp-fixes.md).
- **CI:** a comment on the pull request whose run failed.

Logs to attach:

- **Compose app on macOS:** run it from Terminal to capture stdout: `"/Applications/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta" 2>&1 | tee ~/mobideck-beta.log`.
- **Windows:** start `MobiDeck Beta.exe` from PowerShell and redirect its output the same way.
- **Electron app:** `~/Library/Logs/MobiDeck/main.log`.
- **Phones:** `adb logcat` (Android) or Console.app with the device selected (iOS).

Names used below:

- **Beta:** the Compose app `MobiDeck Beta`. It uses bundle ID `dev.youdroid.mobideck.companion.beta` and port 7711.
- **Electron:** the shipping `MobiDeck.app`. It uses bundle ID `dev.youdroid.mobideck.companion` and port 7710.
- **Stable:** the Compose app built with `-Pmobideck.channel=stable`. It takes over the Electron app's name, bundle ID and port 7710.

---

## A. Needs the paid Apple Developer account

Team ID: `9647KTC422`. Do A1-A3 first; B, C and E use the builds they produce.

### A1. TestFlight build of the phone app (release-plan step 3, F4 prerequisite)

- [ ] **Team ID.** In `iosApp/Configuration/Config.xcconfig`, set `TEAM_ID=9647KTC422`. In App Store
      Connect, register the bundle ID `dev.youdroid.mobideck`. Then open `iosApp/iosApp.xcodeproj`:
      Signing & Capabilities shows "Automatically manage signing" with the team and no errors.
      **Expected:** a device build runs on your iPhone from Xcode.
      **Report:** kmp-fixes.md (new F).
- [ ] **Archive and upload.** In Xcode, choose Product › Archive (Release, Any iOS Device), then
      Distribute App › App Store Connect › Upload. Set the version and build from `Config.xcconfig`
      (`MARKETING_VERSION` / `CURRENT_PROJECT_VERSION`) and raise the build number for each upload.
      **Expected:** no ITMS-91053 privacy-manifest warning (`PrivacyInfo.xcprivacy` is in the
      bundle), and the build reaches "Ready to Test".
      **Report:** kmp-fixes.md.
- [ ] **Internal group.** Create a TestFlight internal group for the team, add the build, and
      install it on your iPhone through TestFlight.
      **Expected:** it launches and shows the Connect screen.
      **Report:** kmp-fixes.md.

### A2. Developer ID signing and notarization of MobiDeck Beta (D35, D37)

You need a "Developer ID Application" certificate in your login keychain. You also need a Developer
ID provisioning profile for `dev.youdroid.mobideck.companion.beta` with the System Extension
capability.

- [ ] **Sign.**
  1. Build:
     `CSC_NAME="Developer ID Application: … (9647KTC422)" MOBIDECK_PROVISION_PROFILE=<profile> scripts/package-mac.sh`.
     It runs `scripts/mac/sign-app.sh` inside-out.
  2. Check `codesign -dv --verbose=4 "desktopApp/build/packaging/main/app/MobiDeck Beta.app"`: it
     shows `flags=…(runtime)` and `TeamIdentifier=9647KTC422`.
  3. Check `codesign -d --entitlements - "<app>/Contents/MacOS/mobideck-sysext"`: it shows
     `com.apple.developer.system-extension.install`.
  4. Check `codesign -dv "<app>/Contents/MacOS/mobideck-login-helper"`: it shows the same team and
     the hardened runtime.

  The keychain may ask once to allow codesign. **Expected:** `scripts/check-mac-bundle.sh <app>`
  passes; it fails a team-signed bundle whose extension Mach service lacks the `9647KTC422.` prefix.
  **Report:** desktop-compose-plan.md (D35).
- [ ] **Notarize.**
  1. Save credentials once: `xcrun notarytool store-credentials` with the profile named in
     `NOTARY_KEYCHAIN_PROFILE`, or use an App Store Connect API key in `NOTARY_API_KEY` /
     `NOTARY_API_KEY_ID` / `NOTARY_API_ISSUER`.
  2. Run `scripts/package-mac.sh --notarize`.

  **Expected:**
  - The run ends with "notarized and stapled" for the .app and the DMG.
  - No "binary not signed" or "hardened runtime not enabled" issues are reported for the
    jar-embedded `libskiko-*.dylib` / `libjnidispatch.jnilib`.
  - `spctl -a -vv -t install <dmg>` and `spctl -a -vv <app>` both say "Notarized Developer ID".
  - No password appears on any command line.

  **Report:** D35.
- [ ] **Gatekeeper on another Mac, offline.** Copy the DMG to a second Mac with Wi-Fi off. Open it
      and drag the beta to Applications.
      **Expected:** it opens without the "unidentified developer" alert, thanks to the stapled
      ticket.
      **Report:** D35.
- [ ] **First start time and AppCDS under the hardened runtime (D37).** Time the first launch of the
      installed, notarized beta. The agents measured 4.8 s from a freshly mounted DMG and 0.32-0.36 s
      for later launches. Then run
      `MOBIDECK_HOME=$(mktemp -d) JAVA_TOOL_OPTIONS=-Xlog:cds "/Applications/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta" --headless help`.
      **Expected:** the second launch is under 1 s, and the CDS log shows no "different version" /
      "mismatch" warning.
      **Report:** D37.
- [ ] **The window under the hardened runtime.** Open the installed beta.
      **Expected:**
      - The window and the tray icon come up. Skiko loads under `disable-library-validation`.
      - Every section and the webcam window open.
      - A key press works.
      - The relay sends a file (JNA).
      - Console shows no "restricted method" warnings for the app (D20).

      **Report:** D35.

### A3. Camera Extension activation (D29, D34)

Needs the signed, notarized beta from A2 in `/Applications`.

- [ ] **`mobideck-sysext` may launch (D34).** In Terminal, run
      `"/Applications/MobiDeck Beta.app/Contents/MacOS/mobideck-sysext" status`.
      **Expected:** one JSON line.
      **If it is killed at once** (no output, and Console shows AMFI "No matching profile found" /
      "Restricted entitlements not validated"): stop here and report it. The fix is to move the
      activator into a helper app bundle (D34). Until then the Webcam card says "did not answer …
      the OBS route below works without it".
      **Report:** D34.
- [ ] **Install from the Webcam card.** Go to Status › Webcam card › "MobiDeck Camera extension".
      The row moves through:
      1. "Not installed"
      2. **Install camera**
      3. "Needs approval"
      4. **Open System Settings** opens Login Items & Extensions; allow the extension under Camera
         Extensions.
      5. Within 5 s the row says "Active".

      **Expected:** "MobiDeck Camera" is listed in FaceTime and Photo Booth. If sysextd rejects the
      request (missing entitlement / extension not found), report it: the fallback is a nested helper
      app.
      **Report:** D34.
- [ ] **Outside /Applications.** Run the beta from the mounted DMG or from Downloads and press
      "Install camera".
      **Expected:** "Move “MobiDeck Beta” to the Applications folder, open it from there, and try
      again."
      **Report:** D35.
- [ ] **Replacing the Electron-era MobiDeckCamera.app extension** (same extension ID, same team).
      **Expected:**
      - With that extension active, the beta's row says "Active" without a new request.
      - With a newer extension build embedded in the beta, "Install camera" replaces the old one:
        there is no second camera, and FaceTime keeps the device.
      - With an older build embedded, the beta keeps the installed one ("kept-newer"), and the row
        stays "Active".
      - If the replaced extension was in use, the row says "Restart required" until you restart.

      **Report:** D35.
- [ ] **Ownership.** The extension belongs to the app that last activated it. Delete that app.
      **Expected:** "MobiDeck Camera" disappears from FaceTime. The other app's card says "Not
      installed" and can install the extension again.
      **Report:** D35.
- [ ] **Connected.** With the extension active, start the beta.
      **Expected:** the log says "connected to the MobiDeck camera extension (127.0.0.1:7719)".
      Disable and re-enable the extension: the beta reconnects within 10 s without a restart.
      **Report:** D29.

### A4. App Store submission of the phone app (release-plan step 6, after TestFlight feedback)

- [ ] **App Privacy.** In App Store Connect, answer App Privacy: local network and camera use, no
      tracking, no data collected off the device (the privacy manifest from A1 must agree).
      **Expected:** the answers save, and the privacy manifest raises no warning on upload.
      **Report:** release-plan.md step 6.
- [ ] **Screenshots and review notes.** Upload iPhone screenshots (the Deck, Connect, Webcam). The
      review notes say the app needs the free desktop companion on the same Wi-Fi, with download
      links, and give the reviewer a way in without one (a demo mode, or a hosted companion and
      pairing steps).
      **Expected:** the submission is accepted for review.
      **Report:** release-plan.md step 6.
- [ ] **Apple review.** Submit.
      **Expected:** approved, typically within 1-3 days. A rejection's reason goes into a new F entry.
      **Report:** a new F in kmp-fixes.md.

---

## B. Real phones

Use one iPhone (the TestFlight build from A1) and one Android phone (`:androidApp:assembleDebug`, or
the release bundle from release-plan step 5). Run each block **against the Electron app (7710)** and
**against MobiDeck Beta (7711)** where it says "both". Phones and the computer must be on the same
Wi-Fi.

### B0. Android release bundle (release-plan step 5)

- [ ] **Build.** `./gradlew :androidApp:bundleRelease` with the existing release signing.
      **Expected:** a signed `.aab` under `androidApp/build/outputs/bundle/release/`; `bundletool
      build-apks --connected-device` installs it on the Android phone.
      **Report:** a new F in kmp-fixes.md.
- [ ] **Release smoke test on a real phone.** With the release build: pairing (QR and deep link),
      Nearby computers (NSD), a key press, webcam mode and the relay (B1, B3 and B4's first checks).
      **Expected:** the same as with the debug build; nothing stripped by R8 is missing.
      **Report:** a new F in kmp-fixes.md.

### B1. Pairing and discovery (F4, D16)

- [ ] **Local Network prompt, iPhone, first run (F4a).** Install fresh and open Connect.
      **Expected:**
      - The iOS Local Network alert appears once.
      - While it is up, no explainer flashes behind it.
      - **Allow** → Nearby computers lists the Mac.
      - Reinstall, then **Don't Allow** → the explainer appears once the alert closes, with a
        Settings link.

      Note which error code was reported: PolicyDenied or NoAuth (F4b).
      **Report:** kmp-fixes.md F4.
- [ ] **Local Network prompt, Mac side (both).** On the first discovery by a phone, macOS asks
      whether the beta may find devices on the local network. The prompt shows the usage string
      ("…announces this computer on your local network…").
      **Expected:** after **Allow**, the phone lists the computer under Nearby computers, by the
      computer's name. With the Electron app running too, the beta's entry may be named "Name (2)"
      (D8).
      **Report:** D35 (beta), F4 (phone).
- [ ] **Pair by QR (both, both phones).** On the computer, open Phones › Pair a phone; on the phone,
      tap Scan QR. On the iPhone, check portrait, landscape, and a scan that first fails and is then
      retried (the dropped-scan fix).
      **Expected:** the deck appears within 2 s, and the computer's Phones list shows the phone.
      **Report:** F4 (iPhone scanner), D16 (beta).
- [ ] **Pair by deep link and by address (both).** Open a `mobideck://pair?...` link from Notes or
      Messages. On the iPhone, also open one while MobiDeck is closed, so the link arrives behind the
      "Open in MobiDeck?" prompt (F4c). Then pair once by "Connect by address" (IP + port + code).
      **Expected:** both pair. A link whose code was already used says the code is wrong or expired
      (D28: today it says "Couldn't reach").
      **Report:** F4 / D28.
- [ ] **Reconnect and persistence (both).** Force-quit the app, reopen it, then restart the
      computer's app.
      **Expected:** the phone reconnects without pairing again; on iOS the token survives in the
      Keychain. A half-open connection (Wi-Fi off for 30 s, then back on) recovers within about 30 s
      (pings, D5).
      **Report:** F4 / D16.
- [ ] **Pairing pause (beta).** Enter a wrong code 5 times from a second phone.
      **Expected:** the beta shows the pause banner, **New code** lifts it, and the phone shows the
      pause message. The Electron app has no banner; that is known (D19).
      **Report:** D16.

### B2. Keys, live data and the strip (both, both phones)

- [ ] **Keys.**
      1. Press a hotkey key, a text key, an open-app key, an open-URL key, a multi-step key, and hold
         / double-tap keys.
      2. In Settings, switch on remote input: the trackpad moves the pointer, and scroll and clicks
         work.
      3. Without Accessibility granted, the phone shows the block (D17: today only the computer's
         window shows it).

      **Expected:** each action happens on the Mac (after C1 grants permissions).
      **Report:** D16 / D17.
- [ ] **Live keys.** Clock, CPU, memory, battery, now playing (Music / Spotify), unread mail (Mail),
      meeting state (Zoom / Teams).
      **Expected:** the values update within their interval. The Mute toggle flips both on the phone
      and in the menu-bar volume (D21).
      **Report:** D21.
- [ ] **Strip and follow.** Use the volume / brightness sliders, and switch the frontmost app.
      **Expected:** the sliders follow the system both ways, and the followed page changes with the
      app.
      **Report:** desktop-compose-plan.md.
- [ ] **Immersive deck (F4d).** On the iPhone deck, the status bar and the home indicator are hidden
      (F2), and the iOS back swipe leaves the deck.
      **Report:** F4.
- [ ] **Haptics.** A key press gives a light tap on both phones; a failed press gives the error
      pattern.
      **Report:** F4 (iPhone) / kmp-fixes.md (Android).

### B3. Webcam (F17, D29, D32)

- [ ] **Android camera → beta.** On the phone, open Webcam mode and start the camera. On the Mac,
      open Status › Webcam card › "Open webcam window".
      **Expected:**
      - The 1280×720 "MobiDeck Webcam" window shows the video letterboxed on black.
      - Closing the window stops the phone's camera when nothing else wants video.
      - Pressing "Open" again brings the open window forward.
      - "Copy" puts the stream URL on the clipboard.

      **Report:** D29.
- [ ] **iPhone camera (F17).** Repeat the previous check with the iPhone.
      **Expected:**
      - Frames are upright and unmirrored in all four orientations, on both lenses, at about 30 fps.
      - Frames drop on bad Wi-Fi instead of lagging.
      - The camera is released on Back, on Stop and on disconnect.
      - Interruptions (another app takes the camera, a phone call, Split View) show "camera failed"
        with **Resume**, and backgrounding resumes by itself.
      - Optionally, Instruments (Allocations + dropped-frame reasons) at 30 fps (F25).

      **Report:** kmp-fixes.md F17.
- [ ] **FaceTime / Zoom through the Camera Extension.** Needs A3. Pick "MobiDeck Camera" in
      FaceTime.
      **Expected:** the extension's demand reaches the phone (the phone starts) and the phone's video
      shows in the call.
      **Report:** D29.
- [ ] **OBS (both).**
      1. Add a Browser Source with `http://127.0.0.1:7720/webcam` at 1280×720.
      2. Add a second one with `…/webcam.mjpg`.
      3. Open a web page on another site that embeds `<img src="http://127.0.0.1:7720/webcam.mjpg">`.

      **Expected:**
      - Both Browser Sources show the phone's video. While the phone is off, the placeholder shows
        about once a second.
      - The cross-site page gets nothing, and "Stream viewers" stays 0.
      - With the Electron app still holding 7720, the beta only warns that the port is in use.

      **Report:** D29.
- [ ] **Long call (D32).** Stream 1280×720@30 into the webcam window for 30 minutes.
      **Expected:** the beta's memory in Activity Monitor stays flat, with no torn or flickering
      frames. Pause the phone's camera without leaving Webcam mode (e.g. take a call): within about
      1.5 s the window says "Waiting for the phone…".
      **Report:** D32.

### B4. Relay with two computers (F18, D27)

You need two computers, for example this Mac running the beta and another Mac or PC running Electron
or the beta, both paired with the same phone.

- [ ] **Clipboard A → B.** On the phone, use "Copy from A → paste on B". ⌘V / Ctrl+V on B pastes
      the text. Repeat with a copied picture (PNG).
      **Report:** D27 (desktop) / F18 (iPhone as router).
- [ ] **Files.** Send a 100 MB file and a folder from A's Transfers window ("Send files…" / "Send
      folder…", the native file dialog).
      **Expected:**
      - They land in `~/Downloads/MobiDeck` on B; a second copy gets a ` (2)` name.
      - **Show in Finder** selects the file.
      - Cancelling mid-transfer shows Cancelled on both computers and leaves no `.partial` file.

      **Report:** D27.
- [ ] **iPhone in the background (F18, F24).** Background the iPhone mid-transfer.
      **Expected:** the transfer finishes. If it doesn't, about 10 s before the background time ends
      both computers get `xferCancel CANCELLED`, also on a slow link.
      **Report:** kmp-fixes.md F18.
- [ ] **"Send clipboard"** from the Transfers window.
      **Expected:**
      - Copied text goes as text, even when the app also put a picture on the clipboard (cells in
        Numbers, text in Pages or Word).
      - A copied picture goes as a PNG.
      - Copied Finder files go as their names.

      **Report:** D27.
- [ ] **64 MiB clipboard item (D26).** Send one to the packaged beta while its webcam window shows
      the phone.
      **Expected:** no OutOfMemoryError in the log, and memory settles afterwards.
      **Report:** D26.

### B5. Accessibility on the phones (F4e, F22)

- [ ] **VoiceOver (iPhone).**
      **Expected:**
      - Every key on the deck is announced with its label (an icon-only key gets a readable name).
      - The rail and the strip are announced, and sliders are adjustable.
      - On Connect, the nearby list and the pairing fields can be reached.

      **Report:** F4.
- [ ] **TalkBack (Android).** Same checks as VoiceOver.
      **Report:** kmp-fixes.md (new F).
- [ ] **VoiceOver on the Mac's Webcam card.** "Use in Zoom/Meet with OBS" is announced as Collapsed
      / Expanded and changes when activated.
      **Report:** D29.

---

## C. This Mac's permissions

Run these on the installed, signed beta from A2, with Terminal capturing the log. The agents never
granted or triggered any of them.

- [ ] **C1. Accessibility.** Settings › This computer shows "Grant access…". Press it, and allow
      "MobiDeck Beta" in System Settings › Privacy & Security › Accessibility.
      **Expected:** within about 2 s the row turns granted, the Status banner clears, keys type and
      the trackpad moves the pointer. Revoke it: the row and the phone show the block again.
      **Report:** D35.
- [ ] **C2. Automation (Apple Events).** The first media key, now-playing live key, Mail unread key
      and meeting key each ask once for "MobiDeck Beta" to control Music / Spotify / Mail / System
      Events.
      **Expected:** after **Allow**, the key works. After **Don't Allow**, the key says it is not
      allowed. No prompt repeats on later presses.
      **Report:** D35.
- [ ] **C3. Clipboard (D27).**
      **Expected:**
      - With Clipboard history on, a copy in any app shows on the phone's Clipboard page within
        about a second.
      - A password copied from 1Password (concealed type) never appears.
      - A Clipboard-page key types the text into the frontmost app (`pasteClip`).
      - A snippet with `{clipboard}` types the current clipboard.
      - With the system under load (keep copying), the previews keep updating, because a stalled
        helper is killed after 5 s.

      **Report:** D27.
- [ ] **C4. Files and Downloads.** The "Send files… / Send folder… / Change…" dialogs open. The first
      save into `~/Downloads/MobiDeck` may ask for the Downloads folder permission. Drag and drop onto
      Transfers is not implemented (D22). A received file shows a notification, if notifications are
      implemented as more than log lines (otherwise the Transfers list is the notice).
      **Report:** D27 / D22.
- [ ] **C5. Start at login (D35).**
  - **Toggle on.** Settings › Start at login on. With a Developer ID build on macOS 13+, System
    Settings › General › Login Items lists "MobiDeck Beta" under Allow in the Background, and
    `sfltool dumpbtm | grep -A5 companion.beta.login` shows the agent. If approval is needed, the row
    shows **Allow in System Settings**, and within about 2 s of allowing it the row becomes a plain
    "on" toggle.
  - **No second copy.** Right after switching it on, no second beta appears in the menu bar:
    `ps` shows one `MobiDeck Beta` and no lingering `mobideck-login-helper`.
  - **Tray only at login.** Log out and in: the beta is in the menu bar with no window. "Show window"
    opens it, and phones connect on 7711.
  - **Off keeps it running.** In a copy started at login, switch the toggle off (and also try off in
    System Settings): the app, the server and the phones stay up.
  - **Off unregisters.** Off removes the agent from Login Items and removes any fallback plist; the
    next login starts nothing.
  - **Ad-hoc fallback.** An ad-hoc build's toggle still turns on through
    `~/Library/LaunchAgents/dev.youdroid.mobideck.companion.beta.login.fallback.plist`. After
    installing a Developer ID build, off → on registers through SMAppService and removes the
    fallback plist.

  **Report:** D35.
- [ ] **C6. The real Camera Extension and OBS.** These are B3's FaceTime and OBS checks, run on this
      Mac after A3. The Camera prompt may appear for the extension host.
      **Report:** D29.
- [ ] **C7. First-run note.** With the Electron app's `~/.mobideck` in place and no
      `desktop-app.json`, the beta's first window shows the note with the right counts of paired
      phones and decks.
      **Expected:** "Got it" hides it for good, also after a restart. With an empty data folder, no
      note appears.
      **Report:** D35.
- [ ] **C8. Window screenshot (D8).** Take a screenshot of the beta's window with ⇧⌘4, for the
      README and the release notes. The agents only have headless renders in
      `desktopApp/build/screens/`.
      **Report:** D8.

---

## D. Windows PC (or VM)

You need Windows 10 and 11, a standard user account plus an administrator's password for the UAC
checks, and a phone on the same Wi-Fi. None of this was run on Windows by the agents. Every piece is
unit-tested on macOS with `Platform.Windows` and fakes. The PowerShell scripts were never parsed by
PowerShell, so the first Windows CI run is their syntax check. Do D3 on a test PC or VM whose firewall
rules you can reset (`netsh advfirewall reset`), not on a machine an administrator manages.

### D1. CI on a real pull request (do this first)

- [ ] **First run.** Open the pull request for this branch.
      **Expected:**
      - `.github/workflows/mobideck-desktop.yml` (see [ci.md](ci.md)) runs `companion-node` and
        `desktop (macos-latest / windows-latest)`, all green.
      - The artifacts `MobiDeck-Beta-1.0.<run>-macos-dmg` and `…-windows-msi` download.
      - After the branch is merged, a push run on `feat/mobideck` writes the Gradle cache ("Gradle
        User Home cache saved" in setup-gradle's post step); the next pull request run says it
        restored it and is several minutes faster.

      **Report:** a comment on the pull request.
- [ ] **Windows test steps.** This is the first time `:desktop:server:test` and `:desktopApp:test`
      run on Windows. Tests that assume POSIX beyond the guarded list in `ci.md` will show up here,
      for example `/`-separated paths compared as strings in `PngAndCommandsTest`. Guard the test
      (guard line only), or fix the production path if it is a real Windows bug.
      **Expected:** in `WindowsRunnersTest`, the real `powershell.exe` round-trip runs (it is
      skipped on macOS) and passes.
      **Report:** pull request.
- [ ] **Windows packaging and smoke.**
      **Expected:**
      - `scripts/package-windows.ps1 -Channel beta` builds the MSI.
      - "Extract the MSI" (`msiexec /a`, no install) finds one `MobiDeck Beta.exe` in it.
      - `scripts/ci/smoke-windows.ps1 -RequirePairing` runs that launcher and sees "Pairing code:" in
        the redirected stdout, so pair → welcome → layout passes. If it fails with no code in the
        log, the GUI launcher's stdout is not reaching the file: open a D to write the code to a
        file under `MOBIDECK_HOME` instead.
      - `Stop-Process` stops the app, and "ok: no PowerShell child process" (watched every 0.2 s).
      - AppCDS on Windows: compare the packaged start time in the log. Add a Windows archive only if
        it gains about 13 %, as on macOS.

      **Report:** pull request.
- [ ] **Signing paths** (only once the secrets exist):
      - macOS: the throwaway-keychain import, then `CSC_NAME`.
      - Windows: `WINDOWS_CERT_PFX_BASE64` / `WINDOWS_CERT_PASSWORD`, used by `package-windows.ps1`
        to sign the launcher and then the MSI.

      **Expected:** `Get-AuthenticodeSignature` says Valid with a timestamp, the imported certificate
      is gone from `Cert:\CurrentUser\My` afterwards, and no password appears in the log.
      **Report:** pull request.

### D2. MSI install, upgrade, uninstall

- [ ] **Build.** Run `powershell -File scripts\package-windows.ps1 -Channel beta -Version 1.0.0 -Plan`.
      **Expected:**
      - It prints the four steps.
      - Without `-Plan`, it writes `desktopApp\build\packaging\main\msi\MobiDeck Beta-1.0.0.msi` and
        `…\app\MobiDeck Beta\MobiDeck Beta.exe`.
      - `-Channel stable` without `-AllowStable` exits 2.

      **Report:** desktop-compose-plan.md (new D).
- [ ] **Per-user install without UAC.** As a standard user, double-click the MSI.
      **Expected:**
      - No UAC prompt and no folder chooser.
      - The app lands in `%LOCALAPPDATA%\MobiDeck Beta`.
      - Start menu › MobiDeck › MobiDeck Beta and a desktop shortcut exist, both with the icon.
      - Apps & features lists "MobiDeck Beta".
      - Launching shows no console window.

      **Report:** new D.
- [ ] **Upgrade.** Install 1.0.1 over 1.0.0.
      **Expected:** one entry in Apps & features (same upgrade code), version 1.0.1, and settings and
      paired phones kept. A stable MSI installs next to the beta.
      **Report:** new D.
- [ ] **Uninstall.** First run it with Start at login on and the firewall rule in place (D3).
      **Expected:**
      - `%LOCALAPPDATA%\MobiDeck Beta` is gone, and `%USERPROFILE%\.mobideck` stays.
      - `%LOCALAPPDATA%\dev.youdroid.mobideck` (the one-copy lock files of both channels) may stay; it
        is never an install folder.
      - Known leftovers, because the MSI did not create them: the `HKCU\…\Run` value and the
        firewall rules (`Get-NetFirewallRule | Where-Object DisplayName -like 'MobiDeck*'`). Then
        reinstall, switch Start at login off and press Settings › Phones on this network ›
        "Remove…" (one UAC prompt) before uninstalling: nothing is left. The release notes must say
        so.
      - **Stable** (`-Channel stable -AllowStable`): install, start, quit, uninstall.
        `%LOCALAPPDATA%\MobiDeck` is gone completely (the lock files live elsewhere).

      **Report:** new D.
- [ ] **One copy.** With the app in the tray and its window closed, start it again from the Start
      menu.
      **Expected:**
      - No second tray icon and no "port in use".
      - The running copy's window comes to the front within about ½ s.
      - A login launch while the app runs exits silently.
      - `%LOCALAPPDATA%\dev.youdroid.mobideck\dev.youdroid.mobideck.companion.beta.lock` / `.show` exist.

      **Report:** new D.

### D3. Firewall and discovery

- [ ] **First-run prompt, clean machine.** Reset the firewall (`netsh advfirewall reset`, as
      administrator), set the Wi-Fi to *Private* and start the beta. If Windows' own "Windows Defender
      Firewall has blocked some features" dialog appears, tick only **Private** and press **Allow
      access** (it needs an administrator).
      **Expected:**
      - Allowed in Windows' dialog: MobiDeck shows no prompt (Settings says Allowed), and
        `Get-NetFirewallApplicationFilter -Program '<…\MobiDeck Beta.exe>' | Get-NetFirewallRule |
        Select DisplayName, Action, Profile` lists Allow on Private and Block on Public. MobiDeck did
        not change them.
      - No Windows dialog: MobiDeck shows "Let phones on this network connect"
        (`desktopApp/build/screens/firewall-prompt.png`).

      **Report:** new D.
- [ ] **UAC, clean machine.** After another reset, with no Windows dialog answered, press "Allow
      phones on this network". Exactly one UAC prompt appears, for netsh.exe.
      **Expected:**
      - **No** → the banner says Windows did not change the firewall, and Settings › Phones on this
        network still offers "Allow…".
      - **Yes** → the banner says "Phones on this network can now reach MobiDeck Beta", and Settings
        says Allowed.
      - `Get-NetFirewallRule -DisplayName "MobiDeck Beta (TCP 7711)" | Select Action, Profile`
        shows one inbound Allow rule on `Domain, Private` for `…\MobiDeck Beta.exe`.
      - The prompt never shows again.

      **Report:** new D.
- [ ] **After Cancel in Windows' dialog (the blocked path).** Reset again and start the beta; in
      Windows' own dialog press **Cancel**. Then press MobiDeck's "Allow…" and say Yes.
      **Expected:**
      - Before: Settings offers "Allow…" (Windows left Block rules).
      - netsh accepts `set rule name=all dir=in program=… new action=allow profile=private,domain`
        (one UAC prompt), and Settings says Allowed. No rule named "MobiDeck Beta (TCP 7711)" is
        made on this path.
      - **No Allow rule covers Public:** `Get-NetFirewallApplicationFilter -Program '<…\MobiDeck
        Beta.exe>' | Get-NetFirewallRule | Select DisplayName, Action, Profile` shows only Allow
        rules on `Domain, Private`.
      - Reset again, set the network to *Public*, start the beta and answer Windows' dialog with
        **Private only** ticked (Windows adds a Block rule for Public). Switch the network to
        Private: MobiDeck does **not** say blocked (a Public block rule does not count on a Private
        network), Settings says Allowed, and the Public Block rule is unchanged.

      **Report:** new D.
- [ ] **Remove the rule.** With Settings › Phones on this network saying Allowed, press "Remove…"
      (`desktopApp/build/screens/firewall-settings-allowed.png`). One UAC prompt.
      **Expected:** **No** → "Windows did not change the firewall." and still Allowed. **Yes** → the
      removed banner (`firewall-settings-removed.png`), "Allow…" is offered again, and the
      application filter query above lists no rule for the program.
      **Report:** new D.
- [ ] **Non-English Windows and error texts.** On a German or French Windows (or with the display
      language switched), press "Allow…" and answer UAC **No**.
      **Expected:** the "did not change the firewall" banner, not a "Could not add…" error with
      localized or garbled text. Then make a check fail (e.g. stop the "Windows Defender Firewall"
      service as administrator and press "Check again"), and press an openApp key for an app that
      does not exist: Settings and the phone show the real PowerShell error text, never
      `#< CLIXML` (D38).
      **Report:** D38.
- [ ] **Public network / firewall off.**
      **Expected:**
      - With the Wi-Fi set to Public, Settings shows the "set to Public" text with "Check again",
        and nothing elevates.
      - With the firewall off for every profile, there is no prompt and no Settings row.

      **Report:** new D.
- [ ] **Phone over Wi-Fi.** Without the rule, the phone cannot connect, and Status says Windows is
      blocking MobiDeck from the local network.
      **Expected:** with the rule, the phone pairs on 7711 and lists the PC under Nearby computers.
      With WSL / Hyper-V / VirtualBox / Tailscale / WireGuard running, only the Wi-Fi or Ethernet
      addresses are advertised (Status lists them). It still works with Bonjour (iTunes) installed.
      **Report:** new D.

### D4. Start at login on Windows

- [ ] **Run key.** Switch Settings › Start at login on, then run
      `reg query HKCU\Software\Microsoft\Windows\CurrentVersion\Run /v "MobiDeck Beta"`.
      **Expected:**
      - It shows `"C:\Users\…\AppData\Local\MobiDeck Beta\MobiDeck Beta.exe" --at-login` with the
        quotes intact.
      - After signing out and in, the beta is in the tray with no window.
      - Disabling it in Task Manager › Startup apps turns the toggle off; turning the toggle on
        re-enables it there.
      - Off removes the value.
      - The toggle's subtitle reads "Start MobiDeck in the background when you log in."

      **Report:** new D.
- [ ] **Stable takes over Electron's login item** (switch-over only). Turn on the Electron app's
      Start at login and **leave it on**: its Run value is `electron.app.MobiDeck` or
      `dev.youdroid.mobideck.companion`. Quit Electron (do not uninstall yet), then install and start
      the stable MSI.
      **Expected:** the first start of the stable MSI replaces that value with `MobiDeck`
      (`--at-login`). The beta never touches it. With no Electron value present (the clean switch in
      E6), nothing is adopted and Start at login stays as the user sets it.
      **Report:** new D.

### D5. Every feature on Windows

Run the beta from the MSI on Windows 10 and 11 with a phone paired. None of this needs admin rights.

- [ ] **Keys.**
      **Expected:**
      - `ctrl+shift+escape` opens Task Manager; `alt+f4`, `ctrl+/` and `ctrl+]` work in an editor.
      - `win+d` and `f20` answer "Not available on this computer".
      - Play / pause, next and previous work with Spotify and the Media Player app.
      - Volume up / down / mute change the system volume, and the volume overlay shows.

      **Report:** new D.
- [ ] **Typed text** into Notepad: `say "hi" — 'ok'`, `+^%~(){}[]`, a line break and a tab, `é ü ß`,
      `👍🏽` and CJK text.
      **Expected:** each arrives exactly as typed, through text keys (SendKeys) and through the
      remote keyboard (SendInput).
      **Report:** new D.
- [ ] **openApp / openUrl / shell.**
      **Expected:**
      - `notepad` opens, and so does a Start menu `.lnk` picked in the editor (a path with spaces
        and `&`).
      - openUrl opens the default browser.
      - A shell key (`Get-Date | Out-File …`) runs as PowerShell.
      - The catalog's Lock screen key locks the PC.

      **Report:** new D.
- [ ] **Trackpad / remote input.**
      **Expected:**
      - Move, scroll both ways, left / right / middle click and drag all work.
      - `ctrl+c`, `alt+tab` and the Windows key work.
      - Switching remote input off releases a held button.
      - Task Manager shows one `powershell.exe` helper. It is gone after quitting the app, and also
        after killing it.

      **Report:** new D.
- [ ] **Dry run.** Quit the beta from the tray first (else the launch hands over to it and exits).
      Then, in PowerShell: `$env:MOBIDECK_DRY_RUN='1'; & "$env:LOCALAPPDATA\MobiDeck Beta\MobiDeck
      Beta.exe"` (the windowed app ignores a `--dry-run` argument; `"…\MobiDeck Beta.exe" --headless
      start --dry-run` is the no-window alternative).
      **Expected:** presses and slider moves are only logged ("dry run: …"), nothing happens on the
      PC (try Lock screen), and the input helper answers `ok dry`.
      **Report:** new D.
- [ ] **Clipboard history.**
      **Expected:**
      - Copies from Notepad and a browser show within about 2 s, with Unicode intact.
      - A password from Bitwarden / KeePassXC / 1Password is never listed, and `{clipboard}` stays
        empty for it.
      - A 3,000-character copy is skipped.

      **Report:** new D.
- [ ] **Foreground app follow.** Switch between Notepad, a browser and Teams.
      **Expected:** the strip's app region and the followed page change. Switching to the MobiDeck
      window keeps the previous app.
      **Report:** new D.
- [ ] **Volume / brightness sliders.**
      **Expected:**
      - The volume slider follows the system volume both ways.
      - On a laptop panel, brightness moves both ways (WMI).
      - On a desktop monitor without WMI brightness, the brightness slider is unavailable.

      **Report:** new D.
- [ ] **App list and icons.**
      **Expected:**
      - The app picker lists Start menu apps of all users and of this user, without uninstallers or
        readmes.
      - App keys show their icons.
      - A `.jpg` with spaces in its path becomes a key image.

      **Report:** new D.
- [ ] **Outlook and meetings.**
      **Expected:**
      - With classic Outlook running, the unread key shows the inbox count.
      - With Outlook closed, it shows "Not running" and does not start Outlook.
      - Meeting keys bring Zoom / Teams forward (only when running) and send the shortcut.

      **Report:** new D.
- [ ] **Relay and clipboard on Windows.** B4's relay checks, with this PC as computer B.
      **Expected:** as in B4. Webcam mode is not offered for this PC on the phone, and nothing
      listens on 7720 (the same as the Electron app: the camera is macOS only).
      **Report:** new D.
- [ ] **Screen readers (D39).** With **NVDA** running (Narrator does not read Java apps), open the
      beta's window, the tray menu, Settings and the firewall prompt.
      **Expected:** NVDA reads the section rail, headings, buttons ("Allow…", "Remove…"), toggles
      with their state, and the banners. If it reads nothing, check that
      `runtime\bin\windowsaccessbridge-64.dll` is in the install folder.
      **Report:** D39.

### D6. What the first Windows CI runs could not prove

The CI runner is an administrator on a fresh VM. These depend on a standard user account, real NTFS
permissions or a real phone on Wi-Fi.

- [ ] **Unreadable file in a relay send (NTFS DENY ACL).** As a standard (non-admin) user, make a
      folder with two files, and on one of them add a Deny "Read data" entry for yourself
      (Properties → Security → Advanced, or `icacls file.txt /deny "%USERNAME%:(RD)"`). Send the
      folder to the other computer.
      **Expected:** the readable file arrives; the other is skipped with "Skipped "…": cannot read
      it (…)" in the window, and the transfer does not fail half-way. `CollectFilesTest` checks this
      with a DENY READ_DATA entry, but only as the runner's administrator. Remove the entry after
      (`icacls file.txt /remove:d "%USERNAME%"`).
      **Report:** new D.
- [ ] **The data folder is private without POSIX modes.** After the first run, run
      `icacls "%USERPROFILE%\.mobideck"` and `icacls "%USERPROFILE%\.mobideck\devices.json"`.
      **Expected:** only you, SYSTEM and Administrators have access (inherited from the user
      profile). On Windows MobiDeck sets no permissions of its own (`PrivateFiles` skips the
      0700/0600 modes), so a different result means the profile folder itself is shared.
      **Report:** new D.
- [ ] **A typing burst arrives whole.** With remote input on, use autocorrect or delete-word on
      the phone so that it sends 30 or more keys at once (or type a long word fast and delete it).
      **Expected:** every Backspace and letter arrives. The window shows no "Too many click/typing
      messages" error. The phone now sends a backlog at one message per 40 ms instead of a second
      burst (`InputPacer`). Do it over Wi-Fi, not only on the same machine.
      **Report:** new D.
- [ ] **Key images with Windows paths.** In `profile.json`, set images to `"~\\icons\\a.png"`,
      `"D:/art/b.ico"` and a relative `"icons\\c.png"` (next to the profile).
      **Expected:** all three show on the phone. `ImageSourceTest` covers the path resolution on the
      runner; this checks the real conversion with PowerShell.
      **Report:** new D.

---

## E. Switch-over and retiring Electron

Runbook: [switch-over.md](switch-over.md). Only after A, B and C pass on macOS, and D on Windows.

- [ ] **E1. Stage 1: beta side by side** (switch-over.md stage 1, steps 1-7). You have done most of
      this in A-C. Install from the signed DMG **on a clean user account**: open it, drag MobiDeck Beta
      to Applications, eject, launch from /Applications.
      **Expected:**
      - The DMG shows "MobiDeck Beta", an Applications link and the MobiDeck icon.
      - No Dock icon (LSUIElement); the tray icon appears, and "Show window" opens the window.
      - Electron keeps working on 7710 next to the beta on 7711, and decks and paired phones are
        shared.
      **Report:** D35.
- [ ] **E2. Stage 1 rollback rehearsal.** Switch the beta's Start at login off, quit it and trash it.
      **Expected:** Login Items lists nothing for it, `~/Library/LaunchAgents` has no
      `dev.youdroid.mobideck.companion*.plist`, and Electron is unaffected.
      **Report:** D35.
- [ ] **E3. Stable dry run.**
      1. Build: `./gradlew :desktopApp:createDistributable -Pmobideck.channel=stable …` through
         `scripts/package-mac.sh`, then sign and notarize as in A2.
      2. Check: the Info.plist has `dev.youdroid.mobideck.companion` / "MobiDeck", and
         `scripts/check-mac-bundle.sh` passes.
      3. **With Electron quit**, run
         `MOBIDECK_HOME=$(mktemp -d) "<stable>.app/Contents/MacOS/MobiDeck" --headless start --no-os`.

      **Expected:** it listens on 7710. Use `--no-os`, not `--dry-run`, so no prompt is recorded
      against Electron's identity.
      **Report:** D35.
- [ ] **E4. Stage 2: the stable switch** (switch-over.md stage 2, steps 1-8).
      1. Switch Electron's Start at login off.
      2. Quit Electron and the beta.
      3. Replace `/Applications/MobiDeck.app` with the stable build and open it.

      **Expected:**
      - The stable note appears, or does not appear for beta users.
      - Accessibility may need to be granted again.
      - Start at login turns on.
      - Phones keep working on 7710 without pairing again.
      - **Takeover check:** if Electron's Start at login was left on, Login Items no longer lists
        the Electron-style item, and `mobideck-login-helper legacy-status` prints `notRegistered`.

      **Report:** D35.
- [ ] **E5. Stage 2 rollback rehearsal.** Switch the stable app's Start at login off, quit it, put
      the last Electron `MobiDeck.app` back and switch its Start at login on again.
      **Expected:** no Compose login item is left, and Electron starts at login.
      **Report:** D35.
- [ ] **E6. Windows switch.**
      1. Switch the Electron Windows build's Start at login off, then uninstall it.
      2. Install the stable MSI (`-Channel stable -AllowStable`).

      **Expected:** phones keep working on 7710 without pairing again, and the stable app's own
      Start at login works as in D4 (there is no Electron value left to take over: the takeover
      itself is checked in D4, with Electron's value still present).
      **Report:** new D.
- [ ] **E7. Stage 3: stop shipping Electron.**
      - **First, Intel Macs (D36).** Electron ships an `x64` DMG next to `arm64`; the Compose
        pipeline builds arm64 only. Build an x86_64 (or universal) DMG with an x86_64 JDK
        (`MOBIDECK_JDK`) on an Intel Mac or a `macos-13` runner, run `check-mac-bundle.sh` and the
        smoke test (`scripts/ci/smoke-unix.sh --require-pairing`) on it, and publish it. Without it,
        do not stop `dist:mac`.
      - Stop publishing `npm run dist:mac` / `dist:win`; the stable Compose DMGs and MSI are the
        downloads.
      - Release notes: same data, same port, same name; Accessibility may need granting once more;
        Start at login carries over (tray only); on Windows, switch Start at login off and press
        Settings › Phones on this network › "Remove…" before uninstalling.

      **Report:** release-plan.md.
- [ ] **E8. Delete `desktop-companion/`.** Do this only after A-D and E1-E7 are ticked, no item is
      `FAILED`, and the follow-ups that block the switch (D16, D17, D19, D22, D27, D29, D32, D34,
      D35, D36, D38, D39) are closed or accepted.
      1. Remove the folder, the `companion-node` CI job, and the `helper-scripts-sync.test.ts`
         dependency. The Kotlin resources become the source of the scripts.
      2. Run `./gradlew :desktop:server:test :desktopApp:test` and the phone suites, all green.

      `desktop-companion/release` and `dist` are deleted with it, only at this step.
      **Report:** desktop-compose-plan.md › "Remaining to retire Electron".

---

## Already covered by agents (no action needed)

All of these ran with temp `MOBIDECK_HOME` folders, dev ports, `--dry-run` / `--no-os`, and fakes for
every OS edge. No osascript or helper process was spawned (checked with `ps` / `pgrep`).

- **Phase 1-3.**
  - The Kotlin server's protocol, pairing, stores, keys, live keys, strip and follow are unit-tested.
  - The Android emulator and the iOS simulator paired and ran keys against dry-run harnesses on
    7711 / 7712.
- **Phase 4.**
  - Two headless harnesses were paired with the Android emulator: clipboard A → B, 2 MB files
    (sha256 equal, ` (2)` names), cancel of a 300 MB transfer, history previews, and a dry-run
    `pasteClip`.
  - The iOS simulator was checked for clipboard only (`build/desktop-p4-final-*.png`).
- **Phase 5.**
  - The fake Camera Extension and the MJPEG server ran on dev ports, fed by the emulator's virtual
    camera. Checked: frames, demand, the placeholder, 403 / 503, the head deadline, the connection
    cap, and the window's staleness logic.
  - The iOS simulator reached Webcam mode.
- **Phase 6.**
  - `package-mac.sh` was run ad hoc end to end, with the login helper and the Camera Extension
    embedded, the DMG mounted read-only, and `check-mac-bundle.sh --run`.
  - The packaged launcher, run with `--headless start --no-os`, was paired with the Android
    emulator by deep link, and its presses were logged as dry runs.
  - The SMAppService / LaunchAgent logic was tested over fakes.
- **Phase 7.**
  - Every Windows edge was tested over `ScriptedWindowsProcess` / `FakeHelperSpawner` /
    `FakeLineSpawner`, with scripts compared after decoding `-EncodedCommand`.
  - The resources were checked against the TS constants (`helper-scripts-sync.test.ts`).
  - Also tested: the firewall over a fake PowerShell, `HKCU\…\Run` over `FakeRegistry`, the
    Windows command-line quoting decoder, mDNS adapter filtering, the one-copy handover, and the MSI
    settings (`WindowsPackagingTest`).
  - The workflow passed `actionlint`.
  - `smoke-unix.sh --require-pairing` passed against the installDist server and the packaged
    `MobiDeck Beta.app` launcher.
  - Phase-7 integration: see the "Phase 7 status" note in desktop-compose-plan.md.
  - Phase-7 review fixes: the firewall scripts' Public handling, UAC detection and "Remove…" (text
    checks over the constant scripts, `WindowsFirewall` over a fake PowerShell, the view model and
    renders), CLIXML decoding (`PowerShellErrorsTest`), the Access Bridge choice, the lock folder.
    See "Phase 7 review fixes" in desktop-compose-plan.md.
