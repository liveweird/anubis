### Testing

Tests live flat in `<module>/src/test/kotlin/` and use `kotlin.test` on JUnit 4 (the family's runner, `kotlin-test-junit`).
Test classes are named `*Test`; test names are sentences in backticks that state the behaviour.

- **Deterministic and offline.** A unit test never touches the network, the user's running stacks (Toadie `:8081`, Hammurabi
  `:8090`), the GitHub API or an LLM. Those are reached through interfaces in `core` with an in-process fake behind them; the
  Toadie fake answers from the contract fixtures copied **verbatim** from `conformance-contract/v1` (DESIGN.md M1-5).
- **The store's tests** (`PostgresStoreTest`, from M3-1) run against a throwaway Postgres that Testcontainers starts (one container
  per test JVM, the image of `ops/postgres/compose.yaml` by digest), so they need Docker (`scripts/gates.sh` sets `DOCKER_HOST`
  for OrbStack); a scratch database per test, never the real store on `:5441` and never another stack's container
  (`.claude/docs/persistence.md`).
- **The report app's tests** (`server`, from M3-2b): `testApplication` over an in-process fake `History`, never the store. The API is
  spec-first (`server/src/main/resources/openapi/documentation.yaml`) and `jsonClient()` carries the `OpenApiConformance` plugin, which
  fails a test whose `/api/` request or answer the spec does not declare (`-Dopenapi.conformance=warn|off` is for drift triage only);
  a probe of what the spec rightly does not declare (a 404, a 413) uses the plain `client`.
- **The browser suite** (`e2e/`, from M3-2b): Playwright against the report app over https, on a store seeded by `./gradlew :core:seedStore`
  (`core/src/test/kotlin/SeedStore.kt`: four runs, two repos; the fourth a partial due run; four known pairs, for the catalogue pages' "adopted by"). Its global setup starts a throwaway stack of its own through
  `scripts/store.sh` and `scripts/app.sh` (projects `anubis-e2e` and `anubis-app-e2e`, ports 25441 and 28091; the keystore is the volume
  `anubis-app-e2e_tls`) and removes it again; it needs Docker, so `npm --prefix e2e test` is run by hand and by the nightly `e2e.yml`, and
  `scripts/gates.sh e2e` runs only its statics. A spec lands with its `e2e/scenarios/<name>.md` (`check:scenarios`); never against
  the real store or app (`.claude/docs/ci.md`, `e2e/README.md`). **`runner.spec.ts`** runs the REAL runner container (`scripts/schedule.sh up`,
  project `anubis-runner-e2e`) against a stub Toadie (`e2e/stub-toadie/`, answers from the contract fixtures) on a throwaway network, with
  throwaway 0600 key and token files under `build/e2e-runner/`; it runs last (its own Playwright project) because it adds a run to the seeded store.
- **No test reaches a real stack**: every `Test` task sets the store and Toadie URLs to `127.0.0.1:9` and the key, token and workspace to missing paths (`GuardedEnvironmentTest`); a test of the production environment passes its own map.
- **Repo files** are read through the `repo.root` system property (set by both modules' `Test` tasks), never relative to the
  test's working directory. A test that reads a file declares it as a task input so an edit alone re-runs it.
- **Error paths are tested, not excluded.** A defensive branch gets a test (pass the failing input in); a Kover exclusion is
  only for code no in-JVM test can run (today: `MainKt`, which calls `exitProcess`), with its reason in `build.gradle.kts`.
- **Sample repos** (from M2-1): small repos under `fixtures/repos/` with known facts (`FactDetectorTest`, `anubis facts`), a
  `Test` input of both modules; tests that need git history build it in a temp dir through `TestGit` (hermetic).
- **Goldens** (from M2-10, `GoldensTest`): `fixtures/expected/<check>/<repo>.json` is what that check measures on that fixture
  repo (measurements, findings, provenance or the error), compared byte for byte; GitHub's and the registries' answers are the
  canned ones of `fixtures/answers/` (data files, read by `AnswerFiles.kt`). Every check has a golden, every fixture repo is used, and every check a
  pack puts a bar on has a repo that keeps its bars and one that breaks one. After a change that is meant, run
  `./gradlew :core:updateGoldens` and review the diff (`--args="<check>/<repo>"` adds one); never edit a golden by hand. What the
  released packs decide about the fixture repos is pinned by hand in `GoldensTest` and never regenerated: if a line moves, the
  change is material (DESIGN.md §5.3) and belongs in the pack's next version (`anubis new pack`). Adding a fixture repo:
  `fixtures/README.md`.

- **The SPA's tests** (`web/`, vitest on happy-dom, from M3-2b S9): flat beside their sources, `isolate: false` and run in a shuffled
  order by the gates (a test that leaks state across files fails there: reset it in `afterEach`), `fetch` stubbed per test (never
  the network), the strings asserted in English (the setup pins the language) and the Polish side by `locales/parity.test.ts`. The
  floors are in `web/vite.config.ts` (raise, never lower). The two-tab session tests (`api/twoTabs.test.ts`) pin the refresh protocol
  against a fake of the server's one-live-pair rule.

### Coverage

Kover measures `core`, `cli` and `server` together (the root `build.gradle.kts`), and `koverVerify` rides `check`. The floors are
**100% lines and 100% branches** (measured 2026-12-06 on the scaffold). Floors only go up: re-measure with
`./gradlew koverXmlReport` and RAISE, never lower; if new code cannot reach a floor, the change argues for it in its PR and the
user decides.
