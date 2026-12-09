# End-to-end tests (Playwright)

A real browser against the report app (`server/` and `web/`, DESIGN.md §4.3) over https, on a store seeded with four runs. Ported
from Hammurabi's `e2e/` and trimmed: no Mailpit, no SSO, no accessibility sweep. The suite starts its own stack and removes it again,
so it needs **Docker** and takes minutes (the image is built); it is not part of `scripts/gates.sh all`.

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
2. `./gradlew :core:seedStore` keeps four runs of two repos (the fourth a partial due run: one result) through `PostgresStore.record` (`core/src/test/kotlin/SeedStore.kt`:
   a falling score, a rising one, a result without a score, findings, a ratchet; one repo is called `odd name`);
3. `scripts/app.sh up` with `ANUBIS_APP_PROJECT=anubis-app-e2e` and port `28091`: it builds the image, makes the keystore in the volume
   `anubis-app-e2e_tls` with keytool in a one-off container of that image (CN and SAN `anubis.localhost`), and starts the app (the
   report role's and the sign-in's passwords are fixed local values: no file; the suite makes no file at all);
4. the suite browses `https://127.0.0.1:28091` (`ignoreHTTPSErrors`), signing in as the default account, `admin@anubis.local` with
   `changeme` (`APP_EMAIL` and `APP_PASSWORD` in `stack.ts` mirror the defaults of `ops/app/compose.yaml`; the app logs a warning about
   them at start).

Teardown (and the start of the next run, which clears a crashed one) runs `app.sh down`, `store.sh down` and removes ONLY the volumes
named `anubis-e2e_*` and `anubis-app-e2e_*` (the keystore volume included) and the app image the suite built, `anubis-app-e2e-app`, by
that exact name (the next run rebuilds it from Docker's layer cache). The real store (`anubis`, 5441), the real app (8091),
`~/.config/anubis`, Toadie and every other container, volume, port and image (Postgres's included) are never touched.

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

## Rules for a spec

- **One worker, read-only.** The app has ONE account: its sign-ins are rate-limited (ten a minute for the whole app) and locked out
  after repeated failures. Specs read the seeded data and change nothing; `login()` reuses one API session per worker, and a spec
  that signs out asks for a `fresh` one. Never submit more than a few wrong passwords.
- **Exact values.** The seed is fixed, so a spec asserts exact scores, margins and dates; changing the seed changes the specs and the scenarios.
- **No suppression comments.** The console guard in `tests/helpers.ts` fails a test on any console error but a handled 4xx.
- A flaky test is a failing test: `failOnFlakyTests` turns a pass-on-retry into a red run, so the nightly's alert issue opens.
