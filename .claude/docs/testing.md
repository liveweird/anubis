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
  (`core/src/test/kotlin/SeedStore.kt`: four runs, two repos; the fourth a partial due run). Its global setup starts a throwaway stack of its own through
  `scripts/store.sh` and `scripts/app.sh` (projects `anubis-e2e` and `anubis-app-e2e`, ports 25441 and 28091, every file under
  `e2e/.stack/`) and removes it again; it needs Docker, so `npm --prefix e2e test` is run by hand and by the nightly `e2e.yml`, and
  `scripts/gates.sh e2e` runs only its statics. A spec lands with its `e2e/scenarios/<name>.md` (`check:scenarios`); never against
  the real store or app (`.claude/docs/ci.md`, `e2e/README.md`).
- **Repo files** are read through the `repo.root` system property (set by both modules' `Test` tasks), never relative to the
  test's working directory. A test that reads a file declares it as a task input so an edit alone re-runs it.
- **Error paths are tested, not excluded.** A defensive branch gets a test (pass the failing input in); a Kover exclusion is
  only for code no in-JVM test can run (today: `MainKt`, which calls `exitProcess`), with its reason in `build.gradle.kts`.
- **Sample repos** (from M2-1): small repos under `fixtures/repos/` with known facts (`FactDetectorTest`, `anubis facts`), a
  `Test` input of both modules; tests that need git history build it in a temp dir through `TestGit` (hermetic).
- **Golden fixtures** (from M2-10; `docs-drift` pinned by `DocsPackTest`, `suppressed` by `ConventionsPackTest`): sample repos
  with known flaws, and the expected measurements under `fixtures/expected/`; a changed golden verdict for a released pack
  version is a material change (DESIGN.md §5.3).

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
