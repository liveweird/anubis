# Backlog

Tags: `[next]`, `[todo]`, `[new]`, `[parked]`, `[blocked]`. An item an agent adds is `[new]`; only the user promotes it. A done
item is removed. The full work-item list with dependencies and acceptance is `DESIGN.md` §13; this file tracks what is open.

## M1 Walking skeleton

- [new] **M1 accept** Hammurabi's ADR-0017 Conformance panel shows the eight verdicts with their `message` (2 COMPLIANT,
  6 NON_COMPLIANT after the first report, 2026-12-06), checked by the user. The evidence link is the item
  "Turn evidence links on" below.

## Next

- [new] **`anubis new check`** waits for the `checks/` manifests (DESIGN §6.1): today a check is Kotlin in `core`.
- [new] **Bars no fixture breaks** `npm-update-gap.majors_behind <= 5` and `always-loaded-docs.always_loaded_bytes <= 36000` (the
  ratchet on `suppressions.count` only with a baseline, in `ConventionsPackTest`): `GoldensTest` asks for a breaking repo per
  check, not per bar.
- [new] **The goldens' canned answers as files** They are Kotlin (`core/src/test/kotlin/GoldenAnswers.kt`); as data beside each
  fixture repo they could also let `anubis try` run offline.
- [new] **M2-9b: the catalogue** a generated page per pack version (the page an ADR links) and "adopted" derived from 6.8;
  then the scheduled advisory sweep once the store exists (M3).
- [new] **docs.v1 thresholds** The user sets the bars (provisional: no broken reference, always-loaded docs <= 36,000 bytes,
  no missing import; Covenant PASS, the other seven FAIL on 2026-12-07) and confirms the defaults (DESIGN §12).
- [new] **Not measured by docs.v1 yet** anchors, bare file names, directories, `AGENTS.md`; a doc naming another repo's file
  under a directory this repo also has reads as broken (6 in Anubis's own DESIGN.md, 1 in `.claude/docs/build-times.md`: Anubis
  fails its own pack); OpenAPI paths == routes (Q11).
- [new] **conventions.v1 thresholds** The user sets the bars (provisional: no suppression without a comment that says why, and
  the count ratcheted against each repo's baseline; Toadie 4, Astrid 13 and Adder 1 FAIL, the other five PASS on 2026-12-07)
  and confirms the defaults (DESIGN §12).
- [new] **Tell Toadie's session the runner joined `toadie_default`** Since 2026-12-08 the container `anubis-schedule-anubis-runner-1`
  is attached to Toadie's network and calls `http://toadie-app:8081`, as Hammurabi's app does (through the user).
- [new] **Watch the first real due run** The runner went up on 2026-12-08 (store and runner started, a dry and a real `run-now`:
  nothing was due for `buildtime.v0`); the first run with results is the real store's first Flyway migration and the first eight-repo
  run in the container: check `scripts/schedule.sh status` and the memory peak against the 1 GiB limit.
- [new] **Q15: re-accepting a baseline** after a justified regression (a command, a Hammurabi override, or a reviewed file);
  needed before a ratcheted pack becomes `available` (DESIGN §12).
- [new] **The store, next** a tolerance for noisy ratchets; retention and a backup of the volume.
- [new] **Not counted by `suppressions` yet** per-file overrides in `detekt.yml`, `eslint.config.js` and `knip.json`,
  grandfathered ceilings, coverage exclusions; Python (`# noqa`) and shell (`# shellcheck disable`); the scanners' known misses
  (a `// eslint-disable` inside a string counts, a directive on a later line of its block comment is missed, `@[A Suppress]`).
  The own-files rule leaves out any directory named `build`, `samples`, `examples`, `testdata` (…) wherever it sits, so a Kotlin
  package of that name is not read (shared with docs.v1 and the fact detector).
- [new] **One git process per file, still** `doc-references` and the fact detector read file by file through `GitTree.head`;
  they could use `RepoTree.read` (one `git cat-file --batch`) once their bound-reporting order is kept.
- [new] **buildtime.v1 thresholds** The user sets the bars (provisional: a budgets file, no job p90 over its alarm, p90 <= 50%
  of `timeout-minutes`, no unreadable time-out; Hammurabi PASS, the other seven FAIL on 2026-12-07) and confirms the defaults (DESIGN §12).
- [new] **M2-4b: test times** Ask the sibling sessions (through the user) to upload `**/build/test-results/` (JUnit XML) with
  their CI reports, as Toadie does; then a bounded artifact download (the redirect host only, no token on it, size and digest
  checks), a bounded in-memory zip and StAX reader, and `test-times` in `buildtime.v1`. The token may need `Actions: read`.
- [new] **deps.v1 thresholds** The user sets the bars (provisional: libyears 3 Gradle / 6 npm, majors behind 2 / 5, oldest
  Dependabot bump 30 days; 6 PASS, Covenant and Lettuce FAIL on 2026-12-07) and confirms the overnight defaults (DESIGN §12);
  then `deps.v1` can become `available` and an ADR can adopt it.
- [new] **A persisted packument cache** npm packuments are large (vite 39 MB); keep them between runs (ETag, 304) once the
  store exists.
- [new] **Not measured by deps.v1 yet** the Gradle wrapper, build-script constraints, GitHub Actions versions, Docker base
  images; yarn, pnpm and bun lockfiles (their packages count as `unresolved`, and a repo with no `package-lock.json` at all is
  `ERROR`); whether a lockfile still satisfies its `package.json` range (the lockfile's version is measured as installed).
- [new] **Private repos** are not supported by the workspace: the GitHub token is never handed to git.
- [new] **Start the app** After `scripts/store.sh up` and a kept run, the user runs `scripts/app.sh up` (it makes the self-signed
  anubis.localhost certificate in a Docker volume itself, no CA), optionally trusts that one certificate with the `security
  add-trusted-cert` line it prints, and signs in at `https://anubis.localhost:8091` as `admin@anubis.local` / `changeme`
  (`.claude/docs/app.md`).
- [new] **A sign-in password of the user's own that survives `up`** The override `ANUBIS_APP_PASSWORD` is read by compose from the
  environment of each `scripts/app.sh up` and is not remembered (a file would be a file on the host); decide how it should persist.
- [new] **The runner in the nightly e2e** with a committed stub Toadie, so the loop, the networks and the file-mode handling are proven by CI and not only by a manual throwaway check.
- [new] **`anubis run --all` from the runner** The weekly known-pairs sweep (M5-2) as a second loop or a second argument of `anubis-due`; today the runner does `--due` only.
- [new] **A failing run is visible only in `status`** The loop logs the exit code; nothing tells the user when runs keep ending in `ERROR` (a notification, or a check Toadie shows).
- [new] **Plain http to `toadie-app`** (R2) The runner sends Toadie's report key over plain http to a single-label name on a Docker network; weigh https inside the network or a pinned address (`.claude/docs/schedule.md`, "Things to know").
- [new] **Turn evidence links on** `scripts/schedule.sh up --evidence` (after `scripts/app.sh up`) gives the hourly runner the report app's URL so its rows carry the links; it is given at every `up`.
- [new] **M3-4: Hammurabi's `TOADIE_EVIDENCE_HOSTS` gains `anubis.localhost`** Through the Hammurabi session, with the user's OK, so
  the links are clickable there (until then Hammurabi shows only the host as text).
- [new] **Build-time budgets for the new jobs** `web`, `e2e-static` and `images` get budgets in `scripts/timings/budgets.json` after
  ten green master runs (`.claude/docs/build-times.md` has the first local numbers).
- [new] **Stale pairs in the overview** Hide or dim a (repo, pack) nobody kept for N days (a retired pack version stays in the
  matrix today; its age is the only signal); the user picks N.
- [new] **A faster overview read when the store grows** The overview's DISTINCT ON reads the whole `results_repo_pack` index (linear
  in kept results) and probes `lastScore` once per pair: a recursive loose index scan, or a `latest_results` table in a V3.
- [new] **Tell the family about Temurin 21.0.13.1 and Node 26** Anubis took the 21.0.13.1+2 respin (JDK/JRE images and `mise.toml`) and
  Node 26.14.0 LTS (`mise.toml`, `.nvmrc`, the image, `@types/node` 26) on 2026-12-08, ahead of Hammurabi and Astrolabe; through the
  user, so the siblings can move too.
- [new] **A Toadie-side network for the runner alone** `toadie_default` holds Toadie's app, its Postgres and its mailpit, and the runner joins
  all of it to reach `toadie-app:8081` (audit L4). A network that holds only Toadie's app and the runner closes what the runner's DNS
  and `up` checks leave open (a LAN host answering the bare name while Toadie is down). Through the user and Toadie's session.
- [new] **A git floor and a label on the runner image** The runner's git is whatever apt gives (audit L5): refuse a git older than a floor at
  start (`anubis --version` or `status` prints it), and label the image with the commit and whether the tree was dirty, which `status` prints.
- [new] **Bound what a fetch can write, and sweep the workspace safely** An `fsize` ulimit on the runner (a fetch cannot fill the volume
  with one file) and a workspace sweep that only cleans a directory it marked as its own (audit L6), so a wrong `ANUBIS_WORKSPACE` cannot
  make it delete a directory it did not make.
- [new] **A takeover of a stale run lock is not atomic** `ops/schedule/anubis-due` takes a fresh lock atomically with its pid, but two runs that
  find the same dead holder in the same instant could both take it over (a duplicate run, microseconds of window); a `flock` would close it.
