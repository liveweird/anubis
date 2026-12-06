# Repository Guidelines

This file is the Codex entry point and deliberately a pointer: the conventions live in one place (`CLAUDE.md`, `DESIGN.md`,
`.claude/docs/`) so they cannot drift here. Do not copy command or architecture summaries into this file.

## Read first

1. `CLAUDE.md` (repo root): the product, commands, architecture, the rules for working with the Hammurabi and Toadie sessions,
   and the "Cross-cutting conventions" table of topic docs in `.claude/docs/`. Read the row for the area you touch **in full**
   before editing it.
2. `DESIGN.md`: the design, its decisions and open questions, and the milestones with their work items.

If a document and the executable configuration (code, Gradle, CI, detekt config) disagree, the configuration wins; fix the
document in the same change.

## Codex-specific notes

- `CLAUDE.md` uses Claude's `@...` import syntax for the always-loaded doc (`.claude/docs/testing.md`). Codex does not expand
  it: open that file directly, along with the rest of the docs table.
- Commit subjects are Conventional Commits (`feat:`, `fix:`, `docs:`, `chore:`, `ci:`, `build:`, `test:`). A PR explains
  behaviour and risk and lists the verification commands run.
- Indentation is four spaces in Kotlin; test classes are named `*Test`; detekt's line-length gate is 140.
- Never commit a key or token. Keys reach Anubis as file paths; never print a key file.
- Toolchain: run `mise install` once (JDK 21).
