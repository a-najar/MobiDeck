# MobiDeck — instructions for Claude

Read and follow **[AGENTS.md](AGENTS.md)**: it is the single source of the rules for AI agents in this
repository (git flow, checks to run before finishing, architecture, protocol fixtures, tests, secrets).

The short version: never push to `main` or `develop` (branch from `origin/develop`, open a PR into
`develop`); run `./gradlew detekt architectureCheck` and the tests you touched before finishing; no
Material; `commonMain` stays platform-free; fakes, not mocks; never trigger macOS permission prompts.

Skills for this code base: `.claude/skills/clean-architecture`, `.claude/skills/clean-code`,
`.claude/skills/deck-design-system`.
