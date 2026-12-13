# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Product

Anubis is the family's **quality assessor**: a batch job that measures project quality (docs, conventions, complexity,
dependency gap, API, design, tests, build times) across the sibling repos, and reports verdicts to Toadie as a **conformance
runner** (`conformance/v1` 6.8–6.9). Hammurabi holds the decisions (one ADR per pack), Toadie the assets and statuses, Anubis
the checks, measurements, history and detailed report. The design, its decisions (D*, H*), open questions (Q*) and the
milestones with work items (M*-*): **`DESIGN.md`** — read it before any change of scope or architecture. Open items: `BACKLOG.md`.

**Current release: 0.38.0** = `tests.v1` (incubating): coverage from each repo's CI artifact `anubis-reports`. 0.37.0 was
`compose-image-gap` and `YamlGuard`. 0.36.0 was `base-image-gap` (Docker Hub, 300 requests a run). 0.35.0 was `docs.v2` `available` (the user's bars), the brand teal at AA (shade 9 in both schemes), the release in
the images' `org.opencontainers.image.version`. 0.34.0 was `deps.v2` (incubating): `deps.v1` plus `gradle-wrapper-gap`, `actions-update-gap`
(GitHub releases, 3000 requests a run) and `npm-lock-sync`. 0.33.0 was `docs.v2` (`doc-targets`, `agents-md`). 0.32.0 was a faster overview read. 0.29.0 was store care:
`scripts/store.sh backup|backups|verify|restore` and `anubis store prune`. 0.28.0 was runner hardening: a
guarded lock takeover, a git floor, image labels, a 1 GiB fsize, a workspace that sweeps only a root marked as its own. 0.27.0 was
M2-6b, `complexity.v1` (incubating): function length and decision points in Kotlin and TS main code. 0.26.0 was runner health (store V5/V6 `run_attempts`, the overview's Runner line, `schedule.sh status`). 0.25.0 was the account menu, theme
and `/changelog`. 0.24.0 was M2-9b, the catalogue pages (`/packs`, `/packs/<id>`; "adopted by" from the known pairs). 0.23.0 was the daily advisory sweep (`anubis run --all --since-last 24` after each hourly `--due`;
`ANUBIS_SWEEP_HOURS`). 0.22.0 was M2-8 + M5-2, the known pairs (store V4 `known_pairs`): the hourly run adds the pairs last tried
7 or more days ago (`--known-older-than 7`, at most 16 repos a run); a pair is forgotten when 6.9 says it is gone.
0.21.0 was the user's bars (2026-12-08): `deps.v1`, `buildtime.v1`, `docs.v1` and `conventions.v1` are
`available` (an ADR may adopt them; their fixture verdicts pinned in `GoldensTest`); a ratchet's baseline is re-accepted with a reason by
`anubis baseline accept` (Q15; store V3 `baseline_acceptances`; `scripts/schedule.sh baseline …` runs it in a one-off container); a doc
names another repo's file as `~/Sources/<repo>/path`; the overview dims a pair kept over 30 days ago.
0.20.0 was every process of a running environment in a container, nothing of Anubis on the host: the hourly
`anubis run --due` is the `anubis-runner` container (`scripts/schedule.sh up|status|run-now|down`, on the store's network and
Toadie's `toadie_default`; the launchd agent is gone); the store, the report role and the app's sign-in are fixed local values like
the siblings' (`admin@anubis.local` / `changeme`); the keystore is a Docker volume; the CLI reads `ANUBIS_*` places.
0.19.0 was M2-10: `anubis new pack <name>.v<N>` writes a pack's skeleton (incubating, from the newest version
when the name has one, never overwrites), the fixture repos `slow-ci` and `neglected`, and the goldens: `fixtures/expected/<check>/<repo>.json`
for all eight checks, compared in `check` (`GoldensTest`), with what the released packs decide about the fixtures pinned by hand.
Every release from 0.1.0, in EN and PL: `web/src/changelog/entries.ts` (the app's `/changelog`) and the GitHub releases.

## Donors

Hammurabi is the primary donor for the build, gates, CI and docs shape (`~/Sources/hammurabi`, 2026-12-06); the versions
follow the family's newest line (Astrolabe: Gradle 9.9.3, Kotlin 2.5.0). **Port, don't reinvent**: when Anubis needs a
capability a sibling already has (the Toadie client transport, `ci-times.mjs`'s logic), port it.

## Commands

Gradle wrapper: `./gradlew`. JDK 21 toolchain (the dev JDK is pinned in `mise.toml`: `temurin-21.0.13.1+2.0.LTS`). Run
`mise install`, then `mise exec -- <command>`, or point Gradle at it: `JAVA_HOME=$(mise where java) ./gradlew build`.

- All local gates, the way CI's `build` and `web` jobs run them: `scripts/gates.sh [jvm|web|all]` (default all; stops at the first
  failure; the CI-only steps: `.claude/docs/ci.md`). Node is the pin in `mise.toml` (`.nvmrc` mirrors it).
- The report app's SPA (`web/`, Vite + React + Mantine): `cd web && npm ci --legacy-peer-deps`, then `npm run lint | knip |
  test:coverage | build | check:api`; after a spec change `npm run gen:api` (same commit, `check:api` fails on drift). Dev server on
  `:5182`, proxying `/api` to the app's plain port. No `eslint-disable`, `@ts-ignore` or `istanbul ignore`: conventions.v1 counts them.
- A release: bump `version` in `build.gradle.kts` and the spec's `info.version`, add its entry to `web/src/changelog/entries.ts` and bump
  `APP_VERSION` (`web/src/changelog/version.ts`); a web test pins all four (`.claude/docs/app.md`, "The theme and the changelog").
- Build and test: `./gradlew check`; a single test: `./gradlew :core:test --tests "ch.nokillswit.anubis.ModelTest"`.
- Static analysis: `./gradlew detekt` — rides `check`, zero findings, no baseline; rule tuning lives in
  `config/detekt/detekt.yml` ONLY; never add an uncommented `@Suppress`.
- Coverage: `./gradlew koverXmlReport` (actuals), `koverVerify` rides `check` (the floors in `build.gradle.kts`).
- Package and run the CLI: `./gradlew :cli:installDist`, then `cli/build/install/anubis/bin/anubis --help`.
- Author a pack: `anubis new pack <name>.v<N> [--packs DIR]` writes the manifest's skeleton (incubating, never overwrites), then
  `anubis validate` and `anubis try <id> --repo <path> --packs packs`.
- The hourly runner, a container (`anubis run --due` against Toadie's network): `scripts/schedule.sh up [--evidence]|status|run-now|down`
  (`.claude/docs/schedule.md`); `up` starts real reports to the user's Toadie, so only with the user's OK. Nothing of Anubis runs on the host.
  `scripts/schedule.sh baseline list|accept ARGS…` re-accepts a ratchet's baseline in a one-off container on the store's network (Q15).
- The store's care (`.claude/docs/persistence.md` "Backup and restore", "Retention"): `scripts/store.sh backup|backups|verify NAME|restore NAME [--yes]` (dumps in the Docker volume `<project>_backups`, all in containers; `restore` is the dangerous one: `--yes`, no other container on the store's network, only a dump of the store's own Flyway version); `anubis store prune --older-than DAYS [--yes]` (DAYS at least 30, a dry run without `--yes`; never automatic), run as `scripts/schedule.sh store-prune ARGS…`.
- The report app's container (https on `127.0.0.1:8491`): `scripts/app.sh cert|certificate|up|status|down`, after
  `scripts/store.sh up` (`.claude/docs/app.md`; `cert` and `up` make a self-signed anubis.localhost keystore in the Docker volume `<project>_tls` with keytool in the app's own image, no CA,
  and write no file on the host, so a check uses a project of its own).
- CI: `.github/workflows/ci.yml` re-runs the gates on push/PR, scans the lockfiles and, on master, builds and scans the app image
  (`.claude/docs/ci.md`); Dependabot checks Gradle, npm, Actions and the Dockerfile weekly.

## Architecture

Three Gradle modules (Kotlin/JVM, group `ch.nokillswit`, one version in the root `build.gradle.kts`) and two npm projects, `web/` and `e2e/`:

- **`core`** — the engine as a library (DESIGN.md §4.2), by area: `model/` (C1–C9: `Bound.Ratchet` and `Baselines`, which the evaluator judges a ratchet against), `engine/` (`Catalog`, `PackCatalogue`: the catalogue pages' source,
  `Planner`, `CheckRuntime`: time-out and exceptions become `ERROR`; `Evaluator`; `Assessor`, which turns a plan into a `Run`),
  `report/` (`TextReport`, `JsonReport`), `github/` (the read-only `GitHub` API, `KtorGitHub` over OkHttp, `MemoGitHub`: one
  memo per run, the token file; `GitHubArtifacts`), `ci/` (`CiArtifacts`: the seam to a CI's artifacts; `CiReports`: each artifact read once a run; `ArtifactZip`, the Kover, vitest and JUnit readers), `toadie/` (the `Toadie` client of 6.8/6.9, `KtorToadie`, `DueWork`: due items to a plan,
  `ToadieReport`: a run to rows, `ReportUrl`, `EvidenceLinks`: the evidence links), `secrets/` (`SecretFile`: a `0600` one-token file), `checks/` (the built-in checks:
  `CiDurations`, `Budgets`, `CiSamples`; `CiJobTimes` and `WorkflowJobs` (job time-outs); `DocReferences`, `AlwaysLoadedDocs`
  (with `Markdown`, `Inline`, `Unfenced`, `PathText`: linear scanners; `RepoPaths`, `Symlinks`, `ElidedPath`); `AgentsMd`; `DocTargets` (with `DocAnchors`, `DocLinks`, `DocNames`); `Suppressions`
  (with `SourceFiles`, `KotlinLexer`, `KotlinSuppressions`, `ScriptSuppressions`: linear scanners); `FunctionSizes` (`KotlinFunctions`,
  `ScriptFunctions`: function length and decision points, with `FunctionScanner`, `KotlinFunctionScan`, `ScriptFunctionScan`, `ScriptTypes`, `TypeArguments`, `ScriptCode`, `MainSources`; the read bounds are `ReadBounds`'s, as for `Suppressions`); `GradleUpdateGap`,
  `NpmUpdateGap`, `DependabotBumps`, `GradleWrapperGap`, `ActionsUpdateGap` (`WorkflowUses`, `ReleaseGap`), `NpmLockSync`, `YamlGuard`, `YamlWalk` (the guard before kaml: the events of its own parser, counted), `BaseImageGap` (`Dockerfiles`: `DockerfileText`, `BuildArgs`, `ShellWords`; `ImageReferences`, `ImageGap`, `ImageDependencies`), `ComposeImageGap` (`ComposeFiles`), `CiCoverage`, `CiTestTimes`, and the hand-read manifests they use: `VersionCatalog`, `SettingsLockfile`, `NpmLock`,
  `ManifestFiles`; each check declares its `measures`), `manifest/` (`PackManifests`: the pack YAML; `Targets`: `targets.yaml`;
  `PackValidator`: `anubis validate`'s rules; `PackSkeleton`: the text `anubis new pack` writes; `GitPacks`: a release's packs read from git), `git/` (`Git`: the one git runner,
  hermetic, bounded, input on stdin), `workspace/` (`GitWorkspace`, `GitTree`, `DirectoryTree`: a repo's files without a
  checkout), `facts/` (`FactDetector`: `RepoFacts`; the own-files rule is `model/OwnFiles`), `http/` (`BoundedBody`: every HTTP
  answer is read within a bound), `registry/` (Maven Central, the npm registry, Docker Hub: fixed hosts, bounded, memoised, a request
  budget; Maven, semver and image-tag ordering), `store/` (the history store on Postgres: `Store`, `PostgresStore` (Exposed on R2DBC,
  Flyway), `History`, `PostgresHistory`: the SELECT-only read side the app uses, `StoreUrl`; `AcceptanceReads`: the baseline acceptances the app shows; `PairStatements`: the known pairs; `Attempts`, `AttemptStatements`: every run's attempt (V5, V6); `PruneStatements`: retention of old runs; the migrations are `resources/db/migration`,
  the read role's SQL `ops/postgres/report-role.sql`). It knows nothing about the command line.
- **`cli`** — the thin shell over `core` (clikt): `Main.kt` hands `run(args)`'s exit code to the OS; `Cli.kt` is the root
  command and the error-to-exit-code mapping, `RunCommand.kt` is `anubis run` (`--repo`, `--due`, `--known-older-than`, `--all`, `--report-url`), `Places.kt` the places (flag, else `ANUBIS_*`, else built-in), `TryCommand.kt`,
  `BaselineCommand.kt` (`anubis baseline list|accept`: re-accepting a ratchet's baseline with a reason, Q15), `StoreCommand.kt` (`anubis store prune`), `NewCommand.kt` (`anubis new pack`), `ValidateCommand.kt` and `FactsCommand.kt` the authoring commands, `Commands.kt` what they share, `ExitCode.kt` the codes (0
  PASS, 1 FAIL, 2 usage, 3 ERROR), and `Environment.kt` what a command runs with (tests swap the catalog, clock, run ids, the
  `Stacks`: Toadie and the store, and the workspace), `StoreSession.kt` how a run reads baselines and keeps itself,
  `LibraryLogs.kt` the store libraries' loggers turned off).
- **`server`** — the report app (M3-2b): Ktor on Netty over `core`'s `History` read side. `Main.kt` reads the environment into
  `AppConfig` (typed; a refusal names the variables, never a value) and serves; `Server.kt` builds the unstarted server
  (`create(config, history)`, the plain connector on 127.0.0.1) and opens the SELECT-only history; `App.kt` installs the body
  limit, `no-store`, `SecurityHeaders.kt` (the CSP), JSON and StatusPages (every error an RFC 9457 `ProblemDetail`) and the routes:
  `GET /api/v1/health`, `/ready` (open) and the read API of `RunRoutes.kt` (`/runs`, `/runs/{runId}`, `/results/{id}`,
  `/results/{id}/history`), of `OverviewRoutes.kt` (`/overview`, `/trend?repo=&pack=`) and `RunnerRoutes.kt` (`/runner`: the runner's health) and of `PackRoutes.kt` (`/packs`, `/packs/{id}`: core's `PackCatalogue` + `History.adoptions()`) inside `protectedRoutes` (the bearer provider), with
  `RunDtos.kt`/`ResultDtos.kt`/`OverviewDtos.kt` and `Paging.kt`; every
  store read goes through `HistoryReads` (IO dispatcher, at most 4 at once). The sign-in (D2): ONE account from `ANUBIS_APP_EMAIL`
  and `ANUBIS_APP_PASSWORD` (at least 8 characters; the store role's password is `ANUBIS_REPORT_PASSWORD`; both are the committed local values
  of `ops/app/compose.yaml`, `admin@anubis.local` / `changeme` and `anubis_report`, the family's way, with a warning at start while the default
  stands; `Account`: digests, constant-time), opaque tokens in
  memory (`Sessions`: access 900 s, refresh 3600 s rotating, a session ends 12 h after its sign-in, 60 s replay grace, a reuse after
  it ends the session, 20 sessions, 10,000 retired tokens), `LoginThrottle` (5 failures, 15 min), per-address buckets
  (`RateLimits.kt`: login 10, refresh 30, ready 60 a minute, keyed by the TCP peer, one rejection line per bucket per minute),
  `CrossSiteGuard.kt` (a request, any path, with a `Sec-Fetch-Site` other than `same-origin`/`none` is a 403 before any bucket, a
  top-level navigation GET excepted; no CORS), `PlainConnectorGuard.kt` (with https on, the plain connector serves `GET /api/v1/health`
  only), `AuthRoutes.kt`: `POST /api/v1/login`, `/refresh` (open), `/logout`; no users table, no JWT, no bcrypt, no dev bypass.
  The API is spec-first: `src/main/resources/openapi/documentation.yaml`, and the tests' `OpenApiConformance` client plugin
  validates every `/api/` interaction against it. `./gradlew :server:installDist` builds `server/build/install/server/bin/server`.
  With `WEB_STATIC_DIR` set, `Spa.kt` serves the built `web/dist` (an unknown `/api/` path stays a 404 problem, any other path falls
  back to `index.html`; hashed `/assets/` immutable, the rest `no-cache`); without it there is no web app.
- **`web/`** — the report app's SPA (React 19, Mantine 9, TanStack Query, react-router, i18next EN + PL, Vite): `pages/` (`Login`,
  `Overview` at `/`, `Trend`, `Runs`, `RunReport`, `Packs`, `Pack`: the catalogue pages, `Changelog`), `components/` (a result's card, thresholds, measurements with `Sparkline`, checks,
  `TrendArrow`, `ScoreTrendChart`, `AccountMenu`: language, light/dark/system theme, changelog, sign-out), `api/` (`schema.ts` generated from
  the server's spec, the fetch client, the session), `locales/{en,pl}/` (a parity test holds the keys). **`e2e/`** — Playwright against the
  real container on a throwaway stack: `tests/*.spec.ts`, one `scenarios/*.md` per spec (`check:scenarios`; `e2e/README.md`).

Source files sit flat under `<module>/src/main/kotlin/<area>/` and declare `package ch.nokillswit.anubis.<area>` (the family's
no-prefix-directories idiom, the `InvalidPackageDeclaration` detekt override); `cli` and `server` are one area each, so their files sit
directly in `<module>/src/main/kotlin/` (packages `ch.nokillswit.anubis.cli` and `.server`). Tests live flat in `<module>/src/test/kotlin/`.
Dependency versions are centralised in `gradle/libs.versions.toml`, each pin with its reason. Resolved Gradle dependencies use
strict locking and SHA-256 verification (`.claude/docs/dependency-reproducibility.md`).

## Working with the other agents

Hammurabi and Toadie have their own Claude Code sessions (DESIGN.md §15). **Ask, don't edit** their repos; contract changes go
through the user. **The running stacks are the user's data**: Toadie `:8081` and Hammurabi `:8090` are never wiped or used for
tests, and any change to them (entities, keys, rules, flags) is made by the user or with the user's explicit OK. Toadie's
`toadie-sandbox` (`:18081`) is disposable and its session's own: use it only with the user's OK. **Keys travel by file path**,
never in a message body; never echo or print a key file.

## Cross-cutting conventions

One doc applies to nearly every change and is always loaded:

@.claude/docs/testing.md

Every other convention doc is **read on demand, not imported**, but binding: before touching an area, read its doc in full.
When a doc and this file disagree, the doc wins; when a doc and the executable configuration disagree, the configuration wins
and the doc is fixed in the same change. The always-loaded set (this file plus the import) stays under 24,000 bytes
(`AlwaysLoadedDocsBudgetTest`).

| Doc | Read before you touch |
|---|---|
| `DESIGN.md` | scope, architecture, a pack or check, the Toadie client, the report, the schedule |
| `.claude/docs/ci.md` | a CI job, Dependabot or the static-analysis config |
| `.claude/docs/dependencies.md` | any dependency or toolchain pin (adding one needs the user's OK) |
| `.claude/docs/dependency-reproducibility.md` | lockfiles or `gradle/verification-metadata.xml` (the empty-`GRADLE_USER_HOME` rule) |
| `.claude/docs/build-times.md` | any build/test-time change |
| `.claude/docs/persistence.md` | the store, a migration, a baseline, anything that talks to Postgres |
| `.claude/docs/app.md` | the report app's image, compose file or `scripts/app.sh`, its files and certificate, the evidence links |
| `.claude/docs/schedule.md` | the hourly runner: `scripts/schedule.sh`, `ops/schedule/`, the runner stage of the Dockerfile, a throwaway check of it |

A new doc under `.claude/docs/` gets a row here, not an `@` import.

## Commits

Conventional Commits (`feat:`, `fix:`, `docs:`, `chore:`, `ci:`, `build:`, `test:`). Work on a branch and open a PR to
`master`; CI must be green before merge.
