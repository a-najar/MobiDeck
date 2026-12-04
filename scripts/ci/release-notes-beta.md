**MobiDeck Beta @VERSION@**: the Compose Desktop companion (Mac + Windows) and the Android phone app, for team testing.

It installs alongside the Electron MobiDeck: the beta is named **"MobiDeck Beta"** and uses port **7711**, so the stable app keeps working.

## Downloads
| File | For | How to install |
|---|---|---|
| `MobiDeck-Beta-@VERSION@-arm64.dmg` | Mac (Apple Silicon) | Open the DMG and drag **MobiDeck Beta** to Applications. The first launch is blocked because the app isn't notarized yet: right-click the app → **Open**, or go to System Settings → Privacy & Security → **Open Anyway**. |
| `MobiDeck-Beta-@VERSION@-x64.msi` | Windows 10/11 | Double-click it. It installs for your user only, no admin needed. SmartScreen will warn because the installer isn't signed: click **More info → Run anyway**. Allow the firewall prompt for **Private** networks. |
| `MobiDeck-Android-@VERSION@-beta.apk` | Android phones | Open the file on the phone and allow "Install unknown apps" for your browser or Files app. It updates an earlier beta APK in place. |
| `SHA256SUMS.txt` | Everyone | Checksums for the three files. |

## Pairing
Start MobiDeck Beta on the computer. On the phone, scan the QR code shown in the desktop app, or pick the computer from the list and enter the 6-digit code.

## Known limits of this beta
- The Mac and Windows builds are **not code-signed or notarized** yet.
- The Android APK is signed with the team key. If you installed the 1.0.4 debug APK, uninstall it once first; later betas update in place.
- There is no iPhone build yet. It will come through TestFlight.
- The checklist of what still needs real-device testing is in `MobiDeck/docs/final-test-plan.md`.

Built from @COMMIT@ by [this workflow run](@RUN_URL@).
