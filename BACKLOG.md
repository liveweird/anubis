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
- [new] **Not measured by docs.v1 yet** anchors, bare file names, directories, `AGENTS.md`; OpenAPI paths == routes (Q11). A
  sibling that names another repo's file bare (Astrid's `docs/knowledge/flow-reuse-manifest.md`) reads as broken until it writes
  `~/Sources/<repo>/path`.
- [new] **Tell Toadie's session the runner joined `toadie_default`** Since 2026-12-08 the container `anubis-schedule-anubis-runner-1`
  is attached to Toadie's network and calls `http://toadie-app:8081`, as Hammurabi's app does (through the user).
- [new] **Watch the first real due run** The runner went up on 2026-12-08 (store and runner started, a dry and a real `run-now`:
  nothing was due for `buildtime.v0`); the first run with results is the real store's first Flyway migration and the first eight-repo
  run in the container: check `scripts/schedule.sh status` and the memory peak against the 1 GiB limit.
- [new] **The store, next** a tolerance for noisy ratchets; retention and a backup of the volume.
- [new] **Not counted by `suppressions` yet** per-file overrides in `detekt.yml`, `eslint.config.js` and `knip.json`,
  grandfathered ceilings, coverage exclusions; Python (`# noqa`) and shell (`# shellcheck disable`); the scanners' known misses
  (a `// eslint-disable` inside a string counts, a directive on a later line of its block comment is missed, `@[A Suppress]`).
  The own-files rule leaves out any directory named `build`, `samples`, `examples`, `testdata` (…) wherever it sits, so a Kotlin
  package of that name is not read (shared with docs.v1 and the fact detector).
- [new] **One git process per file, still** `doc-references` and the fact detector read file by file through `GitTree.head`;
  they could use `RepoTree.read` (one `git cat-file --batch`) once their bound-reporting order is kept.
- [new] **M2-4b: test times** Ask the sibling sessions (through the user) to upload `**/build/test-results/` (JUnit XML) with
  their CI reports, as Toadie does; then a bounded artifact download (the redirect host only, no token on it, size and digest
  checks), a bounded in-memory zip and StAX reader, and `test-times` in `buildtime.v1`. The token may need `Actions: read`.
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
- [new] **The runner in the nightly e2e** with a committed stub Toadie, so the loop, the networks and the file-mode handling are proven by CI and not only by a manual throwaway check.
- [new] **A waived repo's numbers marked "waived"** (§7.2's last point) The known pairs keep measuring a waived record, but Anubis
  cannot read waivers (a `report` key cannot); the report could mark it from Toadie's 6.9 answer or a future contract field.
- [new] **A failing run is visible only in `status`** The loop logs the exit code; nothing tells the user when runs keep ending in `ERROR` (a notification, or a check Toadie shows).
- [new] **https to `toadie-app`** (R2, the user's choice 2026-12-08) The runner still sends Toadie's report key over plain http on
  Toadie's Docker network; asked of Toadie's session (through the user): TLS on that network with a self-signed `toadie-app` leaf
  that the runner pins (the user's file, mounted read-only). Then `ToadieUrl` takes https there and refuses plain http.
- [new] **Turn evidence links on** `scripts/schedule.sh up --evidence` (after `scripts/app.sh up`) gives the hourly runner the report app's URL so its rows carry the links; it is given at every `up`.
- [new] **M3-4: Hammurabi's `TOADIE_EVIDENCE_HOSTS` gains `anubis.localhost`** Through the Hammurabi session, with the user's OK, so
  the links are clickable there (until then Hammurabi shows only the host as text).
- [new] **Build-time budgets for the new jobs** `scripts/timings/budgets.json` exists since 0.21.0 (`build`,
  `gradle-vulnerability-scan`); `web`, `e2e-static` and `images` get their rows at ten green master runs (nine on 2026-12-08).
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
- [new] **Q11: where a pack that builds a repo runs** The user asked for more options before deciding (2026-12-08); needed by
  M2-5 (`tests.v1`), the tool parts of M2-6 and OpenAPI paths == routes.
- [new] **Q6: ADR check parameters** The user said yes (2026-12-08): draft the CR (6.8 carries them, Hammurabi's ADR holds them, a pack
  declares which bars take one and their range, a result records them) when `tests.v1` lands with its coverage bar.
- [new] **Q10: one page for every exception** asked of Hammurabi's session through the user (2026-12-08).
- [new] **Q8 at M4-0** the provider is reached with an API key (the user's file, mounted read-only); the model, budget and transport
  from the prototype's measurements.
- [new] **The baseline acceptances in the report app** `anubis baseline accept` keeps who-what-why in the store (0.21.0); the app
  could show it beside a ratcheted measurement.
- [new] **Bind the report key to the newly available packs** Toadie's `report` key is bound to `buildtime.v0` only, so the hourly
  `--due` skips `deps.v1`, `buildtime.v1`, `docs.v1` and `conventions.v1` (one `skipped, the report key is not bound` line each in
  `scripts/schedule.sh status`, not an ERROR, since 0.21.0). When an ADR in Hammurabi adopts one, the user binds the key to its check
  id in Toadie (an ADMIN step on the running stack; M5-4's runbook), and the next hourly run reports it.
- [new] **The known pairs assume one Toadie** `known_pairs` is keyed by (rule, pack, entity id), so a run against another Toadie (the
  sandbox) with the same store would mix entity ids; the store could key the pairs by Toadie's URL. Also: a twin repo name is a note
  before the 16-repo cap holds it back, and a repo already due takes a cap slot (review nits, 0.22.0).
- [new] **The e2e teardown leaves its app image** `npm --prefix e2e test` removes its stores, volumes and networks but keeps the image
  `anubis-app-e2e-app` (seen twice, 2026-12-08, removed by hand); the global teardown should remove it too.
- [new] **The account menu holds radiogroups inside `role="menu"`** Ported from the siblings (Adder): the language and theme
  SegmentedControls sit in a Mantine `Menu.Dropdown`, which ARIA does not allow (axe would flag it), and Up/Down cannot move a segment;
  a family-wide fix (a popover instead of a menu) belongs with the siblings (0.25.0 review).
