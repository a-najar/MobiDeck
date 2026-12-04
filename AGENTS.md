# Instructions for AI coding agents

These rules apply to every AI agent working in this repository (Claude Code, Codex, Copilot, …).
Human contributors follow `CONTRIBUTING.md`; this file is the short, strict version of it.

## Git

- **Never push to `main` or `develop`. Never merge, force-push or delete them.** Always work on a branch
  (`feature/*`, `fix/*`, `chore/*`, `docs/*`) from `origin/develop` and open a pull request into
  `develop`. Releases are pull requests `develop` → `main`; release tags `mobideck-beta-X.Y.Z` are made
  from `main` by the owner.
- Conventional Commits (`feat(scope): …`, `fix: …`, `test: …`, `chore: …`).
- Never commit secrets: no keystores, `keystore/`, `*.jks`, `*.p12`, `.env`, `local.properties`,
  certificates or passwords. Don't read or modify `keystore/` or `local.properties`.

## Before you finish

Run the checks and make them pass; don't hand back red work:

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew detekt architectureCheck :shared:protocol:desktopTest
actionlint
# plus the tests of every module you touched, e.g.
./gradlew :shared:core:allTests :shared:app:testAndroidHostTest :desktop:server:test :desktopApp:test :androidApp:assembleDebug
```

Never "fix" a failing check by weakening it: no new detekt baseline entries for new code, no new
entries in `architecture/.../AllowList.kt`, no edits to `gradle/module-rules.gradle.kts`, no
`@Suppress` without a stated reason. If a rule seems wrong, stop and say so in your report.

## Architecture (enforced by `architectureCheck`)

- Modules: `:shared:protocol` → nothing; `:shared:core` → protocol; `:shared:designsystem` → nothing;
  `:shared:app` → core, designsystem, protocol; `:desktop:server` → protocol only (never `:shared:app`,
  Compose or any UI); `:desktopApp` → server, designsystem, protocol, core; `:androidApp` → `:shared:app`.
- Layers: `ui → domain ← data`, `ui → designsystem`. Domain is plain Kotlin (no data, ui, Compose,
  platform APIs, wire types). Data never imports ui. View models import no platform API and no Compose UI.
- `commonMain` is platform-free: no `android.*`, `java.*`, `javax.*`, `okhttp3.*`, `platform.*`. A
  platform need is a port (interface) in `commonMain` with platform implementations wired in `di/`.
- **No Material / Material3, ever.** Use the Deck design system (`DeckTheme`, Deck components).
- The phone never sends commands, URLs or scripts: it sends "key X pressed"; the desktop decides.

## Protocol changes

Change `protocol/PROTOCOL.md` first, then update the golden fixtures in `protocol/fixtures/`, then
**both** implementations: Kotlin (`:shared:protocol`, `GoldenFixturesTest`) and TypeScript
(`desktop-companion/src/protocol-fixtures.test.ts`). Both fixture suites must pass. Never hand-copy
fixtures; the Gradle task `generateGoldenFixtures` embeds them.

## Tests

- Fakes, not mocks: in-memory implementations of ports (`shared/core/src/testFixtures`,
  `desktop/server/src/testFixtures`). No mocking frameworks.
- **Never trigger macOS permission prompts** in tests or while working: no `osascript`, no real
  clipboard, accessibility, camera or screen recording, no launching the desktop app window. Use the
  fakes; run the server headless with `--no-os` and a temp `MOBIDECK_HOME`.
- Never use port 7710 or the real `~/.mobideck`; never touch `/Applications/MobiDeck.app`.

## Where the rules live

- Skills: `.claude/skills/clean-architecture`, `.claude/skills/clean-code`, `.claude/skills/deck-design-system`, `.claude/skills/senior-kmp-developer` (shared code, source sets, iOS interop, multiplatform tests); agents in `.claude/agents/` (`senior-kmp-developer`, `senior-android-developer`, `senior-ui-ux-designer`, `code-reviewer`)
- Docs: `docs/kmp-architecture.md`, `docs/desktop-compose-plan.md`, `docs/ci.md`, `protocol/PROTOCOL.md`
- Checks: `gradle/module-rules.gradle.kts`, `architecture/src/test` (Konsist), `config/detekt/`,
  `.github/workflows/checks.yml`
