# Contributing to MobiDeck

## Branches and pull requests

| Branch | What it holds | How code gets there |
|---|---|---|
| `main` | released code | a pull request from `develop` (a release), never a direct push |
| `develop` | integration of finished work | pull requests from `feature/*`, `fix/*`, `chore/*`, `docs/*` branches, never a direct push |
| `feature/<topic>` (or `fix/`, `chore/`, `docs/`) | one change | branched from `develop` |

1. `git switch -c feature/<topic> origin/develop`
2. Commit, push the branch, open a pull request **into `develop`**.
3. It merges when every required check is green and it has been reviewed (`.github/CODEOWNERS`).
4. A release is a pull request **`develop` → `main`**. After it merges, tag `main`:
   `git tag mobideck-beta-X.Y.Z && git push origin mobideck-beta-X.Y.Z`. The tag runs
   `.github/workflows/mobideck-release.yml`, which publishes the DMG, MSI and APK as a pre-release.
   Release tags are only ever made from `main`.

Nobody pushes to `main` or `develop` directly: not people, not bots, not AI agents.

## Commits

[Conventional Commits](https://www.conventionalcommits.org/): `type(scope): summary`, for example
`feat(desktop): pair from the tray`, `fix(core): reconnect after sleep`, `test(protocol): relay fixtures`.
Types: `feat`, `fix`, `refactor`, `perf`, `test`, `docs`, `build`, `ci`, `chore`. The body says why.

## Tests are required

Every behaviour change comes with tests in the module it touches (`commonTest` first; see
`.claude/skills/clean-architecture` §5 for where each layer's tests go). Use **fakes, not mocks**: an
in-memory implementation of the port (`shared/core/src/testFixtures`, `desktop/server/src/testFixtures`).
Tests never touch the real machine: no macOS permission prompts (clipboard, accessibility, camera,
`osascript`), no real `~/.mobideck`, never port 7710. Run the desktop server with `--no-os` and a temp
`MOBIDECK_HOME` when a test needs a running server.

## Run the checks locally

Use the JDK bundled with Android Studio:

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"

# The fast guardrails (the CI workflow `checks`):
./gradlew detekt                       # lint: job `lint`
actionlint                             # workflow files: job `lint` (brew install actionlint)
./gradlew architectureCheck            # module + layer rules: job `architecture`
./gradlew :shared:protocol:desktopTest # golden protocol fixtures, Kotlin: job `architecture`
(cd desktop-companion && node --test src/protocol-fixtures.test.ts src/camera/relay-framing-fixtures.test.ts)

# The test suites:
./gradlew :shared:core:allTests :shared:app:testAndroidHostTest :desktop:server:test :desktopApp:test
./gradlew :androidApp:assembleDebug
```

## Required checks

| Check | Workflow | Enforces |
|---|---|---|
| `lint` | `checks` | detekt (code smells, ktlint formatting, Compose rules) with no new findings; actionlint on `.github/workflows` |
| `architecture` | `checks` | module dependency rules, Konsist import / layer rules, golden protocol fixtures (Kotlin + TypeScript) |
| `companion-node`, `desktop (macos-latest)`, `desktop (windows-latest)` | `mobideck-desktop` | Electron companion tests; desktop tests, packaging and smoke test per OS (docs/ci.md) |

### Lint baseline

Findings that existed when lint was introduced are frozen in `config/detekt/baseline/<module>.xml`.
New code must not add findings. Fix them (`./gradlew detekt` prints file and line). For a deliberate
exception, `@Suppress("RuleName")` with a comment saying why. Regenerate a baseline
(`./gradlew detektBaseline`) only in a change that *removes* findings, never to hide new ones.

## Architecture rules (short)

Full text: `.claude/skills/clean-architecture`, `docs/kmp-architecture.md`, `docs/desktop-compose-plan.md`.

Modules (`gradle/module-rules.gradle.kts`, checked by `checkModuleDependencies`):

| Module | May depend on |
|---|---|
| `:shared:protocol` | no project module |
| `:shared:core` | `:shared:protocol` (tests also: `:shared:designsystem`) |
| `:shared:designsystem` | no project module |
| `:shared:app` | `:shared:core`, `:shared:designsystem`, `:shared:protocol` |
| `:desktop:server` | `:shared:protocol` (tests also: `:shared:core`); never Compose or any UI library |
| `:desktopApp` | `:desktop:server`, `:shared:designsystem`, `:shared:protocol`, `:shared:core` |
| `:androidApp` | `:shared:app` |

A new module fails the check until it is added to that file.

Sources (`architecture/src/test`, Konsist, checked by `:architecture:test`):

- **No Material**, anywhere. The UI is the Deck design system (`.claude/skills/deck-design-system`).
- **`commonMain` / `commonTest` are platform-free**: no `android.*`, `java.*`, `javax.*`, `okhttp3.*`,
  `platform.*`. `androidx.*` only for the multiplatform artifacts (Compose runtime / foundation / ui /
  animation, lifecycle, navigationevent).
- **Layers**: `ui → domain ← data`, `ui → designsystem`. Domain imports no data, ui, di, platform ports,
  Compose or platform APIs, and no wire types (they are mapped in data). Data never imports ui / di /
  Compose. Phone `ui` reaches data only through `di`. The design system and the protocol are leaves.
- **View models** hold state over ports: no platform APIs, no Compose UI, no design system, no data
  implementations (desktop: no Swing / AWT / Compose UI).
- **Desktop server is headless**: no Compose, Skia, Swing or desktop-app code. The desktop app never
  imports phone app code.
- **Protocol changes**: `protocol/PROTOCOL.md` first, then the golden fixtures in `protocol/fixtures/`,
  then both implementations (Kotlin `:shared:protocol`, TypeScript `desktop-companion`).

Known, temporary exceptions live in `architecture/src/test/.../AllowList.kt`, each with its reason. Do
not add entries to make a change pass: fix the code.
