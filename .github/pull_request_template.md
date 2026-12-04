## What and why

<!-- What changes, and why. Link the issue or plan section if there is one. -->

## How it was tested

<!-- Tests added or changed; commands run; anything checked by hand (and on which OS / device). -->

## Checklist

- [ ] The branch targets `develop` (or is a release PR `develop` → `main`); nothing was pushed to `main` / `develop` directly
- [ ] Commits follow Conventional Commits (`feat(scope): …`, `fix: …`, …)
- [ ] Tests cover the change (fakes, not mocks); no test touches the real machine (no permission prompts, no `~/.mobideck`, no port 7710)
- [ ] `./gradlew detekt architectureCheck` passes locally, with no new baseline or allow-list entries
- [ ] The tests of every touched module pass (`:shared:core:allTests`, `:shared:app:testAndroidHostTest`, `:desktop:server:test`, `:desktopApp:test`, `:androidApp:assembleDebug`, as relevant)
- [ ] No Material; UI uses Deck design-system components and tokens
- [ ] Protocol change? `protocol/PROTOCOL.md`, the golden fixtures in `protocol/fixtures/` and both implementations (Kotlin + TypeScript) are updated
- [ ] No secrets, keystores, `keystore/` or `local.properties` in the diff
- [ ] Docs updated where behaviour or structure changed (`docs/`, skills' "what goes where" table)
