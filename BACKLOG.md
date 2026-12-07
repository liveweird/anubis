# Backlog

Tags: `[next]`, `[todo]`, `[new]`, `[parked]`, `[blocked]`. An item an agent adds is `[new]`; only the user promotes it. A done
item is removed. The full work-item list with dependencies and acceptance is `DESIGN.md` §13; this file tracks what is open.

## M1 Walking skeleton

- [new] **M1 accept** Hammurabi's ADR-0017 Conformance panel shows the eight verdicts with their `message` (2 COMPLIANT,
  6 NON_COMPLIANT after the first report, 2026-12-06), checked by the user. The evidence link waits for the published report
  (Q5, M3-2).

## Next

- [new] **The schedule off macOS** A systemd timer around `ops/launchd/anubis-due` for a Linux host (today launchd only).
- [new] **M2-9b: the catalogue** a generated page per pack version (the page an ADR links) and "adopted" derived from 6.8;
  then the scheduled advisory sweep once the store exists (M3).
- [new] **Memoised GitHub answers** `buildtime.v0` and `buildtime.v1` ask GitHub the same questions in one run (up to ~720
  requests a sweep); one memo per run, like the registries'.
- [new] **The commit in the report** a run's report could name each repo's assessed commit (the snapshot's sha).
- [new] **docs.v1 thresholds** The user sets the bars (provisional: no broken reference, always-loaded docs <= 36,000 bytes,
  no missing import; Covenant PASS, the other seven FAIL on 2026-12-07) and confirms the defaults (DESIGN §12).
- [new] **Not measured by docs.v1 yet** anchors, bare file names, directories, `AGENTS.md`; a doc naming another repo's file
  under a directory this repo also has reads as broken (6 in Anubis's own DESIGN.md, 1 in `.claude/docs/build-times.md`: Anubis
  fails its own pack); OpenAPI paths == routes (Q11).
- [new] **A batch blob reader** `GitTree.head` starts a git process per file; reading every source file (M2-7's suppression
  count) needs one `git cat-file --batch`.
- [new] **buildtime.v1 thresholds** The user sets the bars (provisional: a budgets file, no job p90 over its alarm, p90 <= 50%
  of `timeout-minutes`, no unreadable time-out; Hammurabi PASS, the other seven FAIL on 2026-12-07) and confirms the defaults (DESIGN §12).
- [new] **M2-4b: test times** Ask the sibling sessions (through the user) to upload `**/build/test-results/` (JUnit XML) with
  their CI reports, as Toadie does; then a bounded artifact download (the redirect host only, no token on it, size and digest
  checks), a bounded in-memory zip and StAX reader, and `test-times` in `buildtime.v1`. The token may need `Actions: read`.
- [new] **deps.v1 thresholds** The user sets the bars (provisional: libyears 3 Gradle / 6 npm, majors behind 2 / 5, oldest
  Dependabot bump 30 days; 6 PASS, Covenant and Lettuce FAIL on 2026-12-07) and confirms the overnight defaults (DESIGN §12);
  then `deps.v1` can become `available` and an ADR can adopt it.
- [new] **Bounded GitHub and Toadie bodies** `KtorGitHub` and `KtorToadie` read whole bodies (`bodyAsText()`); bound them as
  the registry clients do.
- [new] **A persisted packument cache** npm packuments are large (vite 39 MB); keep them between runs (ETag, 304) once the
  store exists.
- [new] **Not measured by deps.v1 yet** the Gradle wrapper, build-script constraints, GitHub Actions versions, Docker base
  images; yarn, pnpm and bun lockfiles (their packages count as `unresolved`, and a repo with no `package-lock.json` at all is
  `ERROR`); whether a lockfile still satisfies its `package.json` range (the lockfile's version is measured as installed).
- [new] **Rounded values in reports** fractional measurements print at full precision (`libyears 10.17320987654321`); round
  them for display (text report, Toadie message), keep them exact in JSON.
- [new] **git on the schedule's PATH** `scripts/schedule.sh install` should check for git once a file-reading pack ships.
- [new] **Private repos** are not supported by the workspace: the GitHub token is never handed to git.
