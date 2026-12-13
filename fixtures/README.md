# Fixtures

Small repos with flaws that are known, and what Anubis's checks measure on them. They are test data: nothing here is built, run or
updated.

- `repos/` holds the sample repos, one directory each. A check, a pack or the fact detector runs over a directory as over a repo.
- `artifacts/` holds, per fixture repo, the files its CI's artifact `anubis-reports` would hold (a Kover XML with JaCoCo's DOCTYPE, a
  JUnit files, a vitest summary); the canned CI of `GoldenAnswers` zips a repo's directory into the artifact of a successful push run, and a
  repo with no directory has no artifact; `<repo>.older-1` and `<repo>.older-2` are the artifacts of the two runs before it (only
  `kotlin-service` has them), for the median of `test-times`.
- `expected/` holds the golden measurements: one JSON file per check and fixture repo, `expected/<check>/<repo>.json`, with what that
  check measured (its measurements, findings, provenance, or the error that kept it from measuring). `GoldensTest` measures again and
  compares byte for byte, so a check that changes what it measures on a repo fails there until the golden is rewritten and the diff
  is reviewed.

GitHub's answers (the budgets file, the CI runs, the successful ones and the completed ones with their attempts, the open Dependabot pull requests, the releases of Gradle and of the actions, the
artifact of the newest successful run) and the
registries' (Maven Central, npm, Docker Hub) are not fetched: they are the canned ones of `core/src/test/kotlin/GoldenAnswers.kt`, the one place they
live, with a fixed clock.

## The repos

| Repo | What is wrong with it, on purpose |
|---|---|
| `docs-drift` | its docs point at 13 things, 4 of them broken (a link, two paths, a line past the end of a file); a `CLAUDE.md` imports a file that is not there |
| `docs-only` | docs and no source, no `CLAUDE.md`, no CI: the checks that need a CI file or source answer with a finding or an error |
| `docs-stale` | docs that went stale where `doc-references` cannot see it: six anchors, two of them broken (a heading that was renamed, `#usage-2` past the two `Usage` headings), a file name and a directory nothing has, and an `AGENTS.md` of 36,135 bytes; every reference `docs.v1` reads is true, so it passes |
| `kotlin-cli` | a Gradle repo with no suppression, no npm and no Dependabot; one dependency (clikt) the canned Maven Central does not know, so it counts as unresolved |
| `kotlin-service` | the repo that mostly keeps its bars: docs that are true, a budgets file, runs within it, dependencies a little behind, one Dependabot bump waiting 12 days, a Gradle wrapper and its actions a little behind (a SHA-pinned action with its version comment), a lockfile that records its ranges, a Dockerfile whose base images are all pinned by digest and a little behind (an `ARG` default, `--platform`, a stage reference), a compose file whose images are pinned by digest and a little behind (a `${VAR:-default}` tag, a `v`-prefixed tag, a service that builds its own); its job has no time-out; a workflow that uploads the artifact `anubis-reports`, whose files hold both halves (the JVM and the web coverage) and the JUnit XML of two test tasks, every test fast; forty default-branch runs in twenty days, one of which passed only on a re-run (a flake rate of 2.5%); eight tests in a pyramid: five unit tests (two in Kotlin, three in vitest), two Kotlin tests against a database and one Playwright spec |
| `slow-ci` | a build job over its alarm (700, 650 and 720 s against 600), a time-out it uses 60% of, and a job whose time-out is an expression nobody can read; a workflow that uploads the artifact `anubis-reports`, whose files hold the web coverage only (no Kover report) and the JUnit XML of a slow suite: three tests over 10 s, the slowest 42.5 s; twenty-five daily runs, three of them flaky (two passed only on a re-run, one failed and passed when run again on the same commit: 12%) |
| `neglected` | Gradle and npm pins years behind the registries, a Dependabot bump waiting 45 days, no budgets file and no time-out; a Kotlin function of 108 lines and 36 decision points and a TypeScript one of 56 decision points; a Gradle wrapper at 7.6, a SHA-pinned action years old, a floating `actions/cache@v3`, an action pinned by a SHA with no version comment, and a `typescript` range in its package manifest that its lockfile does not record; a Dockerfile whose base images are years behind or have no digest (an old exact tag, a floating one, `latest`), one of another registry and one from an `ARG` with no default; a compose file whose images are years behind or have no digest (an old tag, `latest`, another registry, a `${VAR}` with no default); no artifact of its CI at all; one run a week, four of them in the last 30 days, too few for a flake rate; four Kotlin tests on their head: one unit test under three against a database |
| `suppressed` | twelve suppressions in Kotlin and TypeScript, half of them without a comment that says why; its one test file declares no test |

## What each check has

Every check has a golden for at least one repo, and every check a pack puts a bar on has a repo that keeps its bars and one that
breaks one: `GoldensTest` asks for both. A repo has goldens only for the checks that say something about it (`docs-only` has none for
the checks of build files and of CI job times).

## Adding a repo or a golden

1. Add the repo's directory under `repos/`. Give it only what the flaw needs, and say in its own README what is wrong with it.
2. If a check reads GitHub or a registry for it, add its answers to `GoldenAnswers.kt`: the runs (the successful ones, and the completed ones the flake rate reads) and bumps by repo name, the
   releases of each version it pins.
3. Add the goldens: `./gradlew :core:updateGoldens --args="<check>/<repo> ..."` adds those pairs; with no arguments it rewrites
   every golden there is. Read the diff it leaves and commit it with the change that caused it; never edit a golden by hand.
4. Add a row to the table above.

## The verdicts of released packs

What the released packs decide about these repos is pinned by hand in `GoldensTest` and the updater never writes it. A pinned line
changes only when its fixture or its canned answers change in the same commit, or when the user accepts in the pull request that a
check's bug fix moved it. Otherwise the change is a material one (DESIGN.md §5.3): the pack gets its next version
(`anubis new pack`).

## Pitfalls

- A name git ignores (`build/`, `out/`, `bin/`, `logs/`, `*.log`, `.env`, `*.local`) exists on your disk and not in CI's checkout:
  a fixture must not contain one.
- The directory reader skips `.git`, `node_modules`, `build` and `.gradle`.
- A code span in a fixture's README that looks like a path is a reference `doc-references` checks: write it only when it is meant.
- A lockfile's `resolved` must start with `https://registry.npmjs.org/`, or the check does not read the package.
- The versions the fixtures pin are data. Never "update" them: the gap to the canned registries is what the goldens measure.
