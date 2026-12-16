# End-to-end tests (Playwright)

A real browser against the report app (`server/` and `web/`, DESIGN.md §4.3) over https, on a store seeded with four runs, and then
the real runner container against a stub Toadie (below). Ported from Hammurabi's `e2e/` and trimmed: no Mailpit, no SSO, no
accessibility sweep. The suite starts its own stack and removes it again, so it needs **Docker** and takes minutes (two images are
built); it is not part of `scripts/gates.sh all`.

## Run

```
JAVA_HOME=$(mise where java) npm --prefix e2e ci            # once (Node of mise.toml / .nvmrc)
npm --prefix e2e run install:browsers                       # once: Chromium
JAVA_HOME=$(mise where java) npm --prefix e2e test          # the whole suite; --headed, `npm run test:ui` for a look
```

`DOCKER_HOST` is set to OrbStack's socket when it is unset and the socket exists (what `scripts/gates.sh` does). The statics alone
(lint, knip, typecheck, scenario parity), without Docker: `scripts/gates.sh e2e`.

## The stack (`global-setup.ts`, `stack.ts`)

Every run starts from nothing and ends with nothing running:

1. `scripts/store.sh up` with `ANUBIS_STORE_PROJECT=anubis-e2e` and port `25441` (the store's password is the fixed local one: no file);
2. `./gradlew :core:seedStore` (run through `scripts/gradle-retry.sh` with `--no-daemon`, as CI's other Gradle calls are: on a transient dependency miss it clears `~/.gradle/caches/modules-2/metadata-*` of the machine running it, locally too, and retries) keeps four runs of two repos (the fourth a partial due run: one result) through `PostgresStore.record` (`core/src/test/kotlin/SeedStore.kt`:
   a falling score, a rising one, a result without a score, findings, a ratchet; one repo is called `odd name`);
3. `scripts/app.sh up` with `ANUBIS_APP_PROJECT=anubis-app-e2e` and port `28091`: it builds the image, makes the keystore in the volume
   `anubis-app-e2e_tls` with keytool in a one-off container of that image (CN and SAN `anubis.localhost`), and starts the app (the
   report role's and the sign-in's passwords are fixed local values: no file; the only files the suite makes are the runner's throwaway two, below);
4. the suite browses `https://127.0.0.1:28091` (`ignoreHTTPSErrors`), signing in as the default account, `admin@anubis.local` with
   `changeme` (`APP_EMAIL` and `APP_PASSWORD` in `stack.ts` mirror the defaults of `ops/app/compose.yaml`; the app logs a warning about
   them at start).

Teardown (and the start of the next run, which clears a crashed one) runs `schedule.sh down` (the runner, below), `app.sh down`,
`store.sh down` and removes ONLY the volumes named `anubis-e2e_*`, `anubis-app-e2e_*` and `anubis-runner-e2e_*` (the keystore volume
included) and the images the suite built, `anubis-app-e2e-app` and `anubis-runner-e2e-anubis-runner`, by those exact names (the next run
rebuilds them from Docker's layer cache). The real store (`anubis`, 5441), the real app (8491), the real runner (`anubis-schedule`),
`~/.config/anubis`, Toadie and every other container, volume, network, port and image (Postgres's and the Dockerfile's base images
included) are never touched.

## The runner (`tests/runner.spec.ts`, `stub-toadie/`)

The spec proves the real runner container end to end, the way `.claude/docs/schedule.md` ("A throwaway check") did by hand: its
`beforeAll` calls `startRunner()` (`stack.ts`), which, **after the store and the app and after every other spec**:

1. writes two throwaway files, mode 0600, in `build/e2e-runner/` (git-ignored, removed by the teardown): a random Toadie report key and a
   dummy GitHub token;
2. creates the network `anubis-e2e-toadie` (the stand-in for `toadie_default`) and starts the stub Toadie `anubis-e2e-toadie-stub` on it as
   `toadie-stub`, from the Dockerfile's pinned node image with `stub-toadie/server.mjs` (Node's own `http`, nothing installed) and the contract
   fixtures (`core/src/test/resources/conformance-contract/v1/`) mounted read-only, as the host user, with the key file mounted too: every
   call needs `Authorization: Bearer <that file's content>`, else 401. Its port is published on `127.0.0.1:28081` only, so the spec can read
   `GET /received` (the polls it saw, the reports with the stub's answer to each row, the calls it turned away);
3. runs `scripts/schedule.sh up` with project `anubis-runner-e2e` on the suite's store project, that network and the stub's URL, the two files,
   a first delay of 0 (the loop's first run starts at once) and an interval of an hour. **Every** `schedule.sh` call of the suite, `down`
   included, sets all of the script's variables itself (a missing one would be the user's real `anubis-schedule`); the script's own fuse refuses
   the real networks, store and files for any other project.

What the stub answers (6.8): `conventions.v1` is due for two records, `ADR-9001` and `ADR-9002` (entities 901 and 902), of
`https://e2e-fixture.invalid/acme/e2e-fixture`; `docs.v1` and `deps.v1` get 403 (the key is not bound to them: the seed's known pairs are
theirs, and the runner adds none for a pack it is refused); the other two have nothing due. 6.9 is judged by the contract's bounds and each
row is `ACCEPTED`. The due list and the per-row answer are the fixtures' (`due.json`, `results-response.json`) with only ids and the
repository replaced.

**Why the one result is an `ERROR`.** A due repo is an `https://` address and the runner's git is hermetic (https only, no configuration,
no `file://`), and no test reaches GitHub, so the runner can read no repo: both thresholds are unmeasured. It is still a whole run: the
rows go to the stub, the run is kept, the pairs are remembered and the report app shows it. A readable fixture repo would need a seam in
the production code (BACKLOG.md).

**The daily sweep is off** (`ANUBIS_SCHEDULE_SWEEP_HOURS=off`, a checked setting of `scripts/schedule.sh`): the seed's kept sweep is
days old, so the loop's sweep would run, and it fetches the eight repos of `targets.yaml` from GitHub.

**Order.** The runner adds a run, a known pair and an attempt to the seeded store, which the other specs assert exactly (four runs, three
repo rows, "adopted by", the runner line). So `runner.spec.ts` is its own Playwright project, `runner`, that **depends on** `chromium`
(every other spec, `playwright.config.ts`): it starts the runner only once they have all finished, and not at all when one failed.
`npx playwright test --no-deps --project=runner` runs it alone (on the same fresh stack). Before the teardown the suite keeps the last log lines of every container (the store's, the app's, the runner's and the stub's) in `e2e/stack-logs/` (CI uploads it; no secret is in them).

## Scenarios and the same-commit rule

One markdown file per spec in `scenarios/` (`scenarios/README.md`); `npm run check:scenarios` holds the titles in step. A new or changed
`test()` lands with its scenario file.

| Behaviour | Spec / scenario |
|---|---|
| Sign in, a wrong password, sign out, a missing or expired session | `auth` |
| The overview (latest result of every repo and pack, the arrows, the links to a card and to a pair's trend), a pair's trend page and its accepted baselines, the navigation | `overview` |
| The catalogue: the packs list grouped by name, a pack's page (description, checks, bounds, changelog, "adopted by"), the deep link from a signed-out visitor, the overview's pack header links | `packs` |
| The runs list (newest first), a run's cards, thresholds and margins, sparkline, ratchet and findings, a deep link from a signed-out visitor | `run-report` |
| The language switch (sign-in page, report page; in the account menu once signed in), kept over a reload | `i18n` |
| The theme (light, dark, system following the browser), kept over a reload | `theme` |
| The changelog page, the what's-new dot, the version at the navigation's foot, the release notes in both languages | `changelog` |
| The header's contextual tutorials, the tutorial library, keyboard dismissal and the mobile quick tour in Polish | `tutorials` |
| The runner container: its first run, the networks, the mounted files' modes, a real `--due` run reported to a stub Toadie and kept in the store, then shown by the app (the run, the runner line, the packs' "adopted by") | `runner` |

## Rules for a spec

- **One worker, read-only.** The app has ONE account: its sign-ins are rate-limited (ten a minute for the whole app) and locked out
  after repeated failures. Specs read the seeded data and change nothing (the runner's is the one that changes it, and runs last); `login()` reuses one API session per worker, and a spec
  that signs out asks for a `fresh` one. Never submit more than a few wrong passwords.
- **Exact values.** The seed is fixed, so a spec asserts exact scores, margins and dates; changing the seed changes the specs and the scenarios.
- **No suppression comments.** The console guard in `tests/helpers.ts` fails a test on any console error but a handled 4xx.
- A flaky test is a failing test: `failOnFlakyTests` turns a pass-on-retry into a red run, so the nightly's alert issue opens.
