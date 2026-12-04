# MobiDeck CI

Two workflows run on every pull request (any base, so every PR into `main` and `develop`), on pushes
to `main` and `develop`, and by hand:

| Workflow | Jobs (check names) | What |
|---|---|---|
| `checks` (`.github/workflows/checks.yml`, ubuntu, a few minutes) | `lint`, `architecture` | the guardrails: detekt + actionlint; module dependency rules, Konsist layer rules, golden protocol fixtures (Kotlin + TypeScript). See CONTRIBUTING.md |
| `mobideck-desktop` (below) | `companion-node`, `desktop (macos-latest)`, `desktop (windows-latest)` | tests, packaging and smoke tests of the desktop companion |

All five are meant to be required status checks on `main` and `develop`.

## Desktop workflow

Workflow: `.github/workflows/mobideck-desktop.yml`. It runs on every pull request, on pushes to
`main` and `develop`, and by hand (`workflow_dispatch`). A newer push to the same
ref cancels the older run.

Gradle cache: `setup-gradle` writes it only on pushes and manual runs (`cache-read-only` is true for
pull requests); pull requests read what the base branch wrote. Without the push trigger no run would
ever write one (phase 7 review).

## Jobs

| Job | Runner | What |
|---|---|---|
| `companion-node` | macos-latest, Node 24 | `desktop-companion`: `npm ci && npm test` (the Electron companion keeps shipping). Then `node --test "scripts/ci/*.test.mjs"`: the smoke scripts' own tests, against `scripts/ci/fake-companion.mjs` |
| `desktop (macos-latest)` | Temurin 17, Gradle cache, Node 24 | tests → `scripts/package-mac.sh --channel beta` (ad hoc unless signing secrets exist) → `scripts/check-mac-bundle.sh` → smoke test → DMG artifact |
| `desktop (windows-latest)` | same | tests → `scripts/package-windows.ps1` (app image, launcher signed, MSI, MSI signed; signing only with secrets) → `msiexec /a` (administrative extract: no install, no elevation) → smoke test of the launcher **from the extracted MSI** with `-RequirePairing` → MSI artifact |

Tests, in this order (one step each, so the failing one is named): `:shared:protocol:desktopTest
:shared:core:desktopTest`, `:desktop:server:test`, `:desktopApp:test` (headless; `java.awt.headless`
comes from the build file). `:shared:protocol` has an Android target, so the runner's preinstalled
Android SDK (`ANDROID_HOME`) must be there; the step "Android SDK is visible" fails early with a clear
message if it is not. iOS targets are skipped on Windows by the Kotlin plugin.

The run's version is `1.0.<run number mod 65536>` (MSI: BUILD < 65536). It is set after the tests.

## The smoke test

Both OSes start the **packaged** app, not a Gradle run, with
`--headless start --port 7799 --no-os` (every OS edge off: no mDNS, osascript, PowerShell, input
helper, clipboard or camera link), a temp `MOBIDECK_HOME` and free `MOBIDECK_CAMERA_PORT` /
`MOBIDECK_WEBCAM_HTTP_PORT`, then run `scripts/ci/smoke-client.mjs` (Node's built-in WebSocket, no
npm install):

| Check | Expected (protocol/PROTOCOL.md) |
|---|---|
| port | TCP accepts within 120 s (polled: the Windows launcher is a GUI exe, its stdout may not be attached) |
| `hello` v:2 | `error UNSUPPORTED_VERSION`, close 4002 |
| `hello` with an unknown token | `error PAIRING_REQUIRED`, close 4003 |
| `pair` with a wrong code | `error BAD_CODE`, close 4004 |
| `pair` with the code | `welcome` v:1 with `serverId` (UUID), `serverName`, `token`; then `layout` with pages |
| `hello` with that token | `welcome` v:1, same `serverId`, no `token`; then `layout` |

The code comes from the app's stdout ("Pairing code: 123 456"). Both OSes run with
`--require-pairing` / `-RequirePairing`: the code must be there, so a green Windows job means pair →
welcome → layout really ran (if the GUI launcher's redirected stdout ever stays empty, that is a
failure to fix, not a skip). Both wrappers watch the app's children every 0.2 s while the client runs,
then stop the app (SIGTERM on macOS, fails if it needs SIGKILL; `Stop-Process` on Windows) and fail if
the app ever spawned `osascript` (macOS) or `powershell.exe` / `pwsh.exe` (Windows) despite `--no-os`.

Run it locally (never port 7710, never the real `~/.mobideck`; the wrapper makes a temp home):

```sh
./gradlew :desktop:server:installDist
scripts/ci/smoke-unix.sh --port 7799 --require-pairing -- \
  desktop/server/build/install/mobideck-server/bin/mobideck-server start --port 7799 --no-os
# or the packaged app after scripts/package-mac.sh (or :desktopApp:createDistributable):
scripts/ci/smoke-unix.sh --port 7799 --require-pairing -- \
  "desktopApp/build/packaging/main/app/MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta" --headless start --port 7799 --no-os
```

## Reading a failure

- **A test step failed**: download the `test-reports-<OS>` artifact (HTML reports of every module,
  plus `desktopApp/build/screens` for the headless screenshots). Windows-only failures are often a
  test that assumes POSIX: `/bin/sh`, `Files.getPosixFilePermissions`, a `/`-separated path compared
  as a string. The fix for such a test is an OS guard,
  `Assume.assumeTrue("<why>", Platform.current() != Platform.Windows)`, never weakening the macOS
  assertion; a production path that breaks on Windows is a bug for the owner of that code.
- **"Android SDK is visible" failed**: the runner image changed; install the SDK
  (`android-actions/setup-android`) or point `ANDROID_HOME` at it.
- **Package (macOS DMG)**: `package-mac.sh` prints the step that failed (`==> n.`); the bundle check
  prints `FAIL:` lines. The login helper and the Camera Extension need Xcode (preinstalled).
- **Extract the MSI (Windows)**: `msiexec /a` failed (the last 80 lines of its verbose log are
  printed) or the MSI holds no `MobiDeck Beta.exe`: the MSI itself is broken.
- **Package (Windows MSI)**: jpackage + WiX. Compose downloads WiX 3 itself; an MSI version error means
  `msiPackageVersion` got a component above 255 / 255 / 65535.
- **Smoke test**: the `ok:` / `skip:` / `FAIL:` lines say which handshake step broke; on failure the
  app's own output (the last 60 lines) is printed below. "exited before … accepted connections" means
  the app died at start: its output says why. "did not accept connections within 120000 ms" with a
  live app usually means it listened on another port (the channel default instead of `--port`).
- **companion-node**: the Electron companion's own tests, or `scripts/ci/*.test.mjs` (the smoke
  client against `fake-companion.mjs`).

## Signing

Only when the secrets exist (never on pull requests from forks, which get no secrets); otherwise the
DMG is ad hoc and the MSI unsigned.

| Secret | Used by |
|---|---|
| `MAC_CSC_NAME`, `MAC_CERT_P12_BASE64`, `MAC_CERT_PASSWORD` | a throwaway keychain on the runner (GitHub's documented pattern; deleted at the end of the job), then `CSC_NAME` for `package-mac.sh` / `sign-app.sh` |
| `WINDOWS_CERT_PFX_BASE64`, `WINDOWS_CERT_PASSWORD` | `scripts/sign-windows.ps1`, called by `package-windows.ps1` for the launcher and the MSI (reads them from the environment; unsigned without them) |

The secrets are given only to the step that uses them (the keychain step on macOS, the package step on
Windows); job-wide there is only the flag `HAS_MAC_SIGNING`, so Gradle, the tests and the other OS's
job never see a certificate or password. Values never reach a log (GitHub masks them, and no step
echoes them). One known exception to
"no secret on argv": `security import` takes the p12 password with `-P`, as in GitHub's guide; it is
visible only inside the single-use runner VM. Notarization is not part of PR CI.

## Guards added for Windows (phase 7, CI agent)

Existing tests that run POSIX tools or read POSIX permissions are skipped on Windows (guard line only,
`Assume.assumeTrue(…, Platform.current() != Platform.Windows)`; macOS behaviour unchanged), in
`desktop/server/src/test/kotlin/dev/youdroid/mobideck/desktop/server/`:

| File | Tests | Why |
|---|---|---|
| `pairing/PairingServiceTest.kt` | pairs with the right code, stores only the hash privately, and rotates | POSIX permissions |
| `images/ImageResolverTest.kt` | the default work dir is private | POSIX permissions |
| `settings/LoginItemsTest.kt` | the factory picks SMAppService only for a bundle with the helper on macOS 13 or later | POSIX permissions |
| `settings/LoginItemsTest.kt` | the process helper passes arguments and reads output, error and exit code; a hung helper is killed | `#!/bin/sh` scripts |
| `storage/FileStoresTest.kt` | devices json - same shape as the reference, private, atomic; server json - created once …; json documents - missing, invalid, present | POSIX permissions |
| `storage/MachineSettingsTest.kt` | saves privately, round-trips, writes the reference shape | POSIX permissions |
| `profiles/DeckLibraryTest.kt` | creates, duplicates, renames and deletes decks next to profile json, privately | POSIX permissions |
| `profiles/DeckManagerTest.kt` | exports a deck with embedded images and no local paths, and imports it back | POSIX permissions |
| `catalog/ReferenceActionCatalogTest.kt` | shellQuote survives a round trip through sh (printf only) | `/bin/sh` |
| `live/LiveSourcesTest.kt` | the output runner captures stdout and reports a missing program as -1 | `/bin/echo`, `/bin/sh`, `/bin/sleep` |
| `clipboard/ProcessCaptureRunnerTest.kt` | all five | `/bin/sh`, `/bin/sleep`, `/usr/bin/false`, `/usr/bin/yes` |

Already guarded before phase 7: `HelperProcessTest`, `ProcessActionRunnerTest`, `Phase7SeamsTest`
(`/bin/sh`), and the `desktopApp` packaging tests (`PackagingFiles.assumeMac()`). The Windows job has
not run yet (it can't run from a Mac): its first run may name more tests to guard (see above).
