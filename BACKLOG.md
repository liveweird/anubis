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
- [new] **Not measured by docs yet** OpenAPI paths == routes (Q11). A sibling that names another repo's file bare (Astrid's
  `docs/knowledge/flow-reuse-manifest.md`) reads as broken until it writes `~/Sources/<repo>/path`.
- [new] **docs.v2: other file extensions** `doc-targets` reads bare names with a source extension an own file has; `.sh`, `.yaml`,
  `.json`, `.sql` and the like (`gates.sh`, `compose.yaml`) are not read yet.
- [new] **docs.v2: directories against `.gitignore`** a doc names `web/dist`, `web/.eslintcache` or `e2e/stack-logs/`, which the
  build or a run makes and git ignores: each is a LOW `missing_dirs` finding and no bar. Reading `.gitignore` would drop them.
- [new] **Tell Toadie's session the runner joined `toadie_default`** Since 2026-12-08 the container `anubis-schedule-anubis-runner-1`
  is attached to Toadie's network and calls `http://toadie-app:8081`, as Hammurabi's app does (through the user).
- [new] **Watch the first real due run** The runner went up on 2026-12-08 (store and runner started, a dry and a real `run-now`:
  nothing was due for `buildtime.v0`); the first run with results is the real store's first Flyway migration and the first eight-repo
  run in the container: check `scripts/schedule.sh status` and the memory peak against the 1 GiB limit.
- [new] **The store, next** a tolerance for noisy ratchets.
- [new] **Not counted by `suppressions` yet** per-file overrides in `detekt.yml`, `eslint.config.js` and `knip.json`,
  grandfathered ceilings, coverage exclusions; Python (`# noqa`) and shell (`# shellcheck disable`); the scanners' known misses
  (a `// eslint-disable` inside a string counts, a directive on a later line of its block comment is missed, `@[A Suppress]`).
  The own-files rule leaves out any directory named `build`, `samples`, `examples`, `testdata` (…) wherever it sits, so a Kotlin
  package of that name is not read (shared with docs.v1 and the fact detector).
- [new] **One git process per file, still** `doc-references` and the fact detector read file by file through `GitTree.head`;
  they could use `RepoTree.read` (one `git cat-file --batch`) once their bound-reporting order is kept.
- [new] **`buildtime.v2` to available** The user confirms the bars (no test over 10 s, the artifact at most 14 days old) once more
  repos publish JUnit XML. Toadie cut its tests over 10 s from 12 to 3 (its PR #282, 2026-12-13; the slowest 20.6 s), and two of
  the three are slow only because they run first in their JVM (next item).
- [new] **`test-times`: a JVM's cold start and the runners' noise** (Toadie's session, 2026-12-13) Each test JVM's cold start (a
  Postgres container, migrations, the app's boot and first login: 12 to 20 s on a CI runner) is charged to whichever test runs first
  in it; Toadie's two AnnotationKey tests take 20.6 and 19.6 s that way and about 0.4 s on their own. And one commit varies a lot
  between runners: four master runs gave 815 to 1026 test-seconds and 12 to 18 tests over 10 s. Options: hold each test's MEDIAN
  over the (at most three) artifacts `CiReports` already downloads, steadier at no extra request; and for the cold start, either
  report it apart or leave each JVM's first test out (Gradle's `TEST-*.xml` names no fork, so "first in its JVM" is a guess from
  the timestamps when forks run in parallel). The pack is incubating, so either may change v2 itself; the user decides.
- [new] **Test times of the web suites, and a repo with one half** `test-times` reads Gradle's `TEST-*.xml` only; vitest's JUnit reporter
  writes another file name and JavaScript numbers, so it needs a line in the contract and a rule in the reader. Until then a repo
  that publishes reports with no JUnit XML is an `ERROR` in `buildtime.v2`, as a missing half is in `tests.v1`: decide both together
  (`appliesTo: [ci-reports, gradle]` is the other option).
- [new] **Flakes on pull requests** `flake-rate` reads the default branch only. Of the family's 62 runs that passed on a re-run after a failure (30 days to 2026-12-13), 25 were on a pull request (Anubis: 7 of its 8). Reading them needs a listing without the branch filter (up to three pages a workflow), a fork guard and a higher cap on the looks, and a measurement of its own: a pull request's plain failures are the code's, and adding them LOWERS the rate of six repos.
- [new] **Infrastructure against tests in the flake rate** GitHub does not say why a job failed: of the 34 jobs that failed before a re-run passed, 28 failed at an image build, a dependency download or a scan and 6 at a step that runs tests. The finding names the step, so a table of step names could split `flake_pct`; until then both count.
- [new] **Re-runs that are not retries fill `flake-rate`'s 40 looks** Every run that passed on attempt 2 or later costs one look at its attempts, including a re-run of a run a newer push cancelled (Flow had 16 in October), and a repo with more than 40 in 30 days is an `ERROR`, flaky or not. Either look at the newest 40 and say how many were left, or raise the cap against the request budget (43 a repo today).
- [new] **A job's time-out reads as cancelled** GitHub concludes a job cut by `timeout-minutes` as `cancelled`, like a run a newer push cancelled, so a time-out that passes on a re-run is not counted as flaky (Astrolabe's `images`, run 41228792457). Telling them apart needs the job's duration against its time-out, which `WorkflowJobs` reads.
- [new] **Flaky tests inside a run** A test that passes on a retry inside one run (Playwright's `retries`, `scripts/gradle-retry.sh`, a "bounded retry" step) never shows in GitHub's attempts. Playwright's report and the JUnit XML could give a `flaky_tests` count from `anubis-reports`; that needs a line in the contract (Q11).
- [new] **`tests.v1`'s layer rule (Q18)** `pyramid-shape` measures and decides nothing (no bar: the user, 2026-12-13): the user confirms what an integration test is (a harness named in the test file, as built; with the family's helper names; or without Ktor's in-process host). `tests.v1` is available, so a new rule ships as `tests.v2`. The numbers of 2026-12-13 and the rule's known errors (a database reached through a helper of another file reads as unit, a file that only names a database type as integration): DESIGN.md M2-5c.
- [new] **Test time per layer** `pyramid-shape` counts tests, not seconds. The JUnit XML of `anubis-reports` gives the JVM tests' time by class; joined to the test files by class name it put 96% (Toadie) and 97% (Hammurabi) of the JVM test time in the integration layer (2026-12-12). It needs a bounded map of class to seconds in `TestTimesTally`, the `package` and classes of each test file, and a count of the classes that match no file; the web and Playwright times need a line in the contract (Q11).
- [new] **Tests the pyramid's scanners do not see** Java tests (`src/test/java`), a Playwright config's `testDir` (every `.spec.` file under the config's directory is end-to-end), `it.skip`, `it.only`, `it.todo`, `it.concurrent` and `test.fixme` calls, a test made in a loop, kotest specs, Cypress's `*.cy.*`, a Playwright `testMatch` of another name (Lettuce's `e2e/perf/*.perf.ts`), `__tests__` files without `.test.` in the name, a Kotlin test outside `src`, a test file under a sample directory (`sample-data` in Flow and Astrolabe: 57 `node:test` tests). The script counts were checked against Anubis's own suites only: compare them with a runner's count (vitest's JSON reporter, `playwright test --list`) when a repo publishes one.
- [new] **A script test is never an integration test** By the layer rule every `.test.` file is a unit test, so a vitest test that renders a whole page over a stubbed `fetch` counts like a pure one, and a repo of script tests only reads any Playwright test as an inversion. Decide with Q18 whether the web tests get a layer of their own.
- [new] **A persisted packument cache** npm packuments are large (vite 39 MB); keep them between runs (ETag, 304) once the
  store exists.
- [new] **`ci-job-times` reads workflows with the old limits** kaml's own 100 aliases and 3 Mi code points (so its 4 MiB read bound is
  about 3 MiB); since the YamlGuard rewrite (events of kaml's own
  parser) it also refuses a directive, an explicit tag, more than 200 anchors and aliases together, more than 32 levels of nesting, a tree
  estimated over 64 MiB (every anchor, alias and merged map counted as a copy), a map of over 1,000 entries, maps that cost over
  100,000,000 units to build and a line over 64 KiB, none of which a real workflow comes near (the family's 145 workflows are under 0.2
  MB estimated, their largest map has 36 entries); it also builds at most 2,000 jobs in a run, the jobs of a reusable workflow counted at
  every job that calls it. `actions-update-gap` reads them with 512 KiB and 20
  anchors and aliases. Tightening the rest changes a released check (buildtime.v0, v1), so it belongs in the next buildtime version (DESIGN §5.3).
- [new] **Not measured by deps.v2 yet** Build-script constraints are dropped: a floor sits below the newest on purpose.
- [new] **compose-image-gap: what it leaves out** `extends`, `include` and `profiles` are not followed, no `.env` or environment is read (a variable
  with a default is measured at its default, one without is `unresolved`), a service that `extends:` another is skipped, an override file's `build:`
  is followed only inside one directory (and a service of the same name that `build:`s in an unrelated compose file of that directory hides this
  file's `image:`), a file of several documents is refused whole (an `ERROR`), more than 20 YAML aliases is an `ERROR` too (kaml's own
  limit is 100), and `${VAR:+x}` is an expression. Its bars (`libyears <= 1`, `unpinned <= 0`) are provisional, with `deps.v2`'s other ones (the item below).
- [new] **base-image-gap: a bar on `unresolved`** `unpinned` counts placed references only: an image behind an `ARG` with no default (Lettuce's
  `e2e/visual/Dockerfile`), over 1 KiB, empty or on another registry is `unresolved`, which `deps.v2` puts no bar on, so it is neither pinned nor
  unpinned. The user's decision (2026-12-11): no bar while `deps.v2` incubates; decided with its other bars (the item below).
- [new] **base-image-gap: other registries** Only Docker Hub is asked (three fixed hosts); `ghcr.io`, `quay.io`, `public.ecr.aws`, a private
  registry are `unresolved` and never fetched. Each is a new outbound host, so each needs the user's OK; none of the family's Dockerfiles uses one.
- [new] **base-image-gap: the digest against its tag** A digest is never resolved: the tag beside it gives the version, and a digest that is
  no longer the tag's (a re-push, a wrong one) passes. Reading the tag's manifest digest from Docker Hub (`hub.docker.com` carries it) would
  verify it, as the SHA of an action could be verified against its comment.
- [new] **base-image-gap: `COPY --from=image` and `# syntax=` images** A `COPY --from=<image>` and a `# syntax=docker/dockerfile:1` parser
  directive name an image too; neither is read. `RUN --mount=from=<image>` likewise.
- [new] **base-image-gap: paging** The tag list is asked whole; a repository whose list has a next page (`Link`) is `unresolved`. No official
  image of the family is near it (`library/node` is 9,433 names in one answer); paging with `n` and `last` would need the `Link` followed, and the
  rule that no URL comes from an answer reconsidered.
- [new] **base-image-gap: lines no longer rebuilt** The highest version of a flavour reads current even when its line is no longer rebuilt
  (a tag nobody pushes to any more), a flavour that names an OS release (`-noble`, `-trixie`) competes only with itself, so a move to the next
  release is not seen, and the gap is of push dates, not release dates. A "line is end of life" signal (Docker Hub's deprecation, or a table) would
  catch the first two.
- [new] **node-update-gap** yarn, pnpm and bun (`bun.lock`, text; `bun.lockb` is binary, never) under a NEW check id: `npm-update-gap` is
  `deps.v1`'s and a change to it is material. Today their packages count as `unresolved`, and a repo with no `package-lock.json` at all is
  `ERROR`. The family has `package-lock.json` only (19 `package.json`), so this waits for a repo that needs it.
- [new] **npm-lock-sync: range satisfaction** `npm ci` accepts a lockfile whose installed version still satisfies the `package.json` range; the check
  compares the text of the ranges and is stricter. Reading the installed version and testing it against the range would match `npm ci`.
- [new] **actions-update-gap: the SHA against its comment, composite and tag-only actions** A SHA takes its version from its trailing comment and
  nothing checks it (a stale comment passes); an action with no GitHub release (tags only) is `unresolved`. Resolving the tag to its commit
  (one request per action) would verify the comment and place tag-only actions. A floating pin whose major has no release at all, below a
  newer one, is an `ERROR` (no tag dates it), not `unresolved`; an action that tags a line without releasing it would need this too.
- [new] **A wider GitHub token would let a repo's text read private repositories** `actions-update-gap` asks GitHub about the repository an
  action's `uses:` names, so a repo's own text picks which repository the token reads. That is safe while the token is public-only (the
  documented requirement). Before the token is widened (for a private repository's artifacts, say), the answers for private repositories must be dropped
  first (a `private` flag on the answer, or a check of the repository's visibility), and the DESIGN M2-3b note updated.
- [new] **deps.v2 to available** The user confirms the bars (wrapper libyears <= 1, actions libyears <= 1 and majors behind <= 1, no lockfile out of
  sync, Docker base image libyears <= 1 and none without a digest, compose image libyears <= 1 and none without a digest; all eight siblings pass
  on 2026-12-09, 2026-12-11 and 2026-12-12, and Anubis itself) and whether `base-image-gap`'s and `compose-image-gap`'s `unresolved` get a bar, then the
  pack is `available` and an ADR may adopt it.
- [new] **Private repos** are not supported by the workspace: the GitHub token is never handed to git.
- [new] **A readable repo for the runner e2e** The runner's git is https-only and hermetic, so the stub Toadie's due repo cannot be a
  fixture and the e2e's one result is an `ERROR`; a seam that points `GitWorkspace.remoteOf` at the fixtures (an `ANUBIS_*` variable the
  runner image never sets, refused outside a throwaway) would give the run real verdicts.
- [new] **`ANUBIS_SCHEDULE_SWEEP_HOURS` is read by compose alone** The nightly e2e's runner needs its daily sweep off (a sweep reads GitHub);
  promote it to a checked setting of `scripts/schedule.sh` (with a test each) or keep it the test seam it is.
- [new] **A waived repo's numbers marked "waived"** (§7.2's last point) The known pairs keep measuring a waived record, but Anubis
  cannot read waivers (a `report` key cannot); the report could mark it from Toadie's 6.9 answer or a future contract field.
- [new] **https to `toadie-app`** (R2, the user's choice 2026-12-08) The runner still sends Toadie's report key over plain http on
  Toadie's Docker network; asked of Toadie's session (through the user): TLS on that network with a self-signed `toadie-app` leaf
  that the runner pins (the user's file, mounted read-only). Then `ToadieUrl` takes https there and refuses plain http.
- [new] **Turn evidence links on** `scripts/schedule.sh up --evidence` (after `scripts/app.sh up`) gives the hourly runner the report app's URL so its rows carry the links; it is given at every `up`.
- [new] **M3-4: Hammurabi's `TOADIE_EVIDENCE_HOSTS` gains `anubis.localhost`** Through the Hammurabi session, with the user's OK, so
  the links are clickable there (until then Hammurabi shows only the host as text).
- [new] **The nightly e2e restores a partial Gradle cache** Its red runs of 2026-12-11 and 2026-12-12 (#53) were Maven Central misses
  in `:core:seedStore`, after a cache HIT: setup-java's `cache: gradle` keys on the build files only, and the first job to finish on a
  new key saves it, often `gradle-vulnerability-scan` (only `:verifySettingsPluginAudit`, 59 MB against `build`'s 340 MB), so the
  nightly downloads nearly every jar again. Let only `build` save (the scan job restores alone: `actions/cache/restore`), and run
  `e2e/stack.ts`'s `./gradlew` through `scripts/gradle-retry.sh` as CI's other Gradle calls are.
- [new] **Build-time budgets for the new jobs** `scripts/timings/budgets.json` exists since 0.21.0 (`build`,
  `gradle-vulnerability-scan`); `web`, `e2e-static` and `images` get their rows at ten green master runs (nine on 2026-12-08).
- [new] **Tell the family about Temurin 21.0.13.1 and Node 26** Anubis took the 21.0.13.1+2 respin (JDK/JRE images and `mise.toml`) and
  Node 26.14.0 LTS (`mise.toml`, `.nvmrc`, the image, `@types/node` 26) on 2026-12-08, ahead of Hammurabi and Astrolabe; through the
  user, so the siblings can move too.
- [new] **A Toadie-side network for the runner alone** `toadie_default` holds Toadie's app, its Postgres and its mailpit, and the runner joins
  all of it to reach `toadie-app:8081` (audit L4). A network that holds only Toadie's app and the runner closes what the runner's DNS
  and `up` checks leave open (a LAN host answering the bare name while Toadie is down). Through the user and Toadie's session.
- [new] **Q11: read each repo's CI artifact `anubis-reports`** The user decided option A (2026-12-11): the Kover XML, the JUnit XML and the web
  `coverage-summary.json` its CI uploads (kept 14 days), read instead of building on a builder of Anubis's (needed by M2-5 (`tests.v1`), the tool
  parts of M2-6 and OpenAPI paths == routes). **The reader is built (M2-5a, 0.38.0)**: the seam `CiArtifacts`, `GitHubArtifacts`, the bounded
  zip, the Kover and vitest readers and the check `coverage`; the existing read token lists and downloads (verified 2026-12-12). `tests.v1` (incubating, the user's bars) is written. `test-times` reads the JUnit XML from 0.39.0 (M2-4b, `buildtime.v2`). Next: ask the other six (through the user); Lettuce last (no coverage
  tool in CI). A GitLab port, if ever, is one class and one host the user approves (DESIGN.md M2-5a).
  **Both pilots publish it (2026-12-12)**: Hammurabi's master ci run 48968558250 (merge 638ec7e; `reports/kover/report.xml`,
  `test-results/test/TEST-*.xml`, `coverage-summary.json`; a docs-only run has the web half only, a failed server build no Kover XML; its
  `.claude/docs/ci.md` "Reports for Anubis"); Toadie's master ci run 48969196933 (head 57a1af42; the same three under
  `anubis-reports-backend/` and `anubis-reports-frontend/`, plus a `planTest` suite; expires 2026-12-26). The contract told to both: the
  artifact name and the three file names, found anywhere in it; each half is read from the newest successful master run that holds it (three downloads at most); a part that is missing is "not measured", and the pack is then an `ERROR`.
- [new] **A per-repo share of the Docker Hub budget** `base-image-gap` and `compose-image-gap` share one 300-request budget a run, and one repo can
  spend 200 of it with both checks (20 distinct references each, a tag list and a token per image), leaving the repos after it `ERROR`. A share per
  repo (or per repo and check) would keep one hostile or large repo from starving the rest.
- [new] **Q6: ADR check parameters** The user said yes (2026-12-08): draft the CR (6.8 carries them, Hammurabi's ADR holds them, a pack
  declares which bars take one and their range, a result records them) when `tests.v1` lands with its coverage bar.
- [new] **Q10: one page for every exception** asked of Hammurabi's session through the user (2026-12-08).
- [new] **Q8 at M4-0** the provider is reached with an API key (the user's file, mounted read-only); the model, budget and transport
  from the prototype's measurements.
- [new] **Bind the report key to the newly available packs** Toadie's `report` key is bound to `buildtime.v0` only, so the hourly
  `--due` skips `deps.v1`, `buildtime.v1`, `docs.v1`, `docs.v2`, `conventions.v1` and `tests.v1` (one `skipped, the report key is not bound`
  line each in `scripts/schedule.sh status`, not an ERROR, since 0.21.0). When an ADR in Hammurabi adopts one, the user binds the key to its check
  id in Toadie (an ADMIN step on the running stack; `.claude/docs/pack-versions.md`), and the next hourly run reports it. The ADRs and the
  binding for five of them are drafted in `ops/adr-requests/M5-1-adopt-five-packs.md` (2026-12-13), for the user.
- [new] **Tell the siblings where to read what they must comply with** A short paragraph for each sibling's always-loaded docs, asked of
  their sessions through the user when the M5-1 ADRs go out: which packs their ADRs hold them to, that each check's "How to comply" is on
  `https://anubis.localhost:8491/packs/<id>`, and that `~/Sources/anubis/scripts/check.sh <pack> .` checks the committed HEAD before a push
  (`README.md`, "Checking a repo against a pack"). Draft: `ops/adr-requests/M5-1-adopt-five-packs.md`.
- [new] **`doc-references` reads a build output or a placeholder as a broken reference** In the sweep of 2026-12-12, two of the
  family's broken references name a file the build writes and git ignores (vitest's coverage summary under web/coverage, Hammurabi and
  Toadie) and one a pattern (an outline fixture named format-N.json, Astrolabe); Lettuce's web README names src/api/client.ts, which may
  be relative to the README's own directory. Each would hold a repo below `docs.v2` once an ADR adopts it (M5-1): a rule for ignored outputs,
  placeholders and paths relative to the doc's own directory, or a reason in the doc, before or with the adoption. A new rule is
  material for an available pack (`docs.v3`).
- [new] **The known pairs assume one Toadie** `known_pairs` is keyed by (rule, pack, entity id), so a run against another Toadie (the
  sandbox) with the same store would mix entity ids; the store could key the pairs by Toadie's URL. Also: a twin repo name is a note
  before the 16-repo cap holds it back, and a repo already due takes a cap slot (review nits, 0.22.0).
- [new] **The account menu holds radiogroups inside `role="menu"`** Ported from the siblings (Adder): the language and theme
  SegmentedControls sit in a Mantine `Menu.Dropdown`, which ARIA does not allow (axe would flag it), and Up/Down cannot move a segment;
  a family-wide fix (a popover instead of a menu) belongs with the siblings (0.25.0 review).
