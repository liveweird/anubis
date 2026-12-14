# CI

`.github/workflows/ci.yml` runs on every push to `master` and every pull request. All actions are pinned by commit SHA (with
the tag in a comment) and bumped by Dependabot weekly (`.github/dependabot.yml`: Gradle, npm for `web/` and `e2e/`, GitHub Actions, the Dockerfile's base images and, as `docker-compose`, the store's Postgres image in `ops/postgres/`). The Trivy image
in `gradle-vulnerability-scan` and `images` is pinned by digest and **not** covered by Dependabot (its docker ecosystem reads Dockerfiles
only): bump it by hand, in step with the siblings' `ci.yml`.

| Job | What it runs |
|---|---|
| `build` | the lockfile presence check; a background pre-pull of the store tests' Postgres image (`PostgresTestSupport.IMAGE`; a cold pull inside the first test costs seconds); `resolveAllDependencies` behind `scripts/gradle-retry.sh` (only a transient Maven Central / plugin-portal miss is retried); `check :cli:installDist :server:installDist` with `--dependency-verification strict` (the golden measurements of every check over `fixtures/` are a test in it, `GoldensTest`: no job of their own); `anubis validate --since <the nearest v* tag>` over `packs/` (the checkout fetches the whole history for it; a tag from before `packs/` existed, v0.5.0, has no packs to compare); a `git diff --exit-code` over the lockfiles and verification metadata; the reports as an artifact |
| `gradle-vulnerability-scan` | `:verifySettingsPluginAudit` (behind `scripts/gradle-retry.sh`), then Trivy over every lockfile; fails on any HIGH or CRITICAL advisory. It **restores** the Gradle cache and never saves it (`cache-read-only: true`: see "The Gradle cache" below) |
| `web` | the report app's SPA in `web/` (Node from `.nvmrc`, timeout 15 min): `npm ci --legacy-peer-deps`; `check:api` (the generated `src/api/schema.ts` against the server's spec); eslint (zero findings); knip; vitest in a shuffled order (the seed goes to the job summary before the run) with the coverage floors of `web/vite.config.ts`; the production build; `npm audit --omit=dev --audit-level=high` last, so an overnight advisory hides no real gate |
| `e2e-static` | the browser suite's Docker-free statics in `e2e/` (Node from `.nvmrc`, timeout 10 min): `npm ci`, eslint (zero findings), knip, `tsc --noEmit`, `check:scenarios` (every spec has its scenario file and every `test()` title is a `## Scenario:` heading, verbatim), `npm audit --audit-level=high` last |
| `images` | every master push, and a pull request that changed something the image is made of (the job's first step reads `git diff HEAD^1 HEAD`: the Dockerfile, `.dockerignore`, `.nvmrc`, `mise.toml`, `web/package.json` and its lockfile, the Gradle wrapper, build files and lockfiles of the root and of core, cli and server, `scripts/gradle-retry.sh`, `ops/`), timeout 30 min: `docker build` of the report app's image (the default `runtime` stage, `.claude/docs/app.md`) and of the schedule's runner image (`--target runner`, `.claude/docs/schedule.md`), both with `--build-arg ANUBIS_VERSION=<the release of build.gradle.kts> --build-arg ANUBIS_REVISION=$GITHUB_SHA --build-arg ANUBIS_DIRTY=false` (the labels `org.opencontainers.image.version`, `org.opencontainers.image.revision` and `ch.nokillswit.anubis.dirty`); a smoke of each, one-off containers with no network (`keytool -help` in the app's image, which `scripts/app.sh cert` needs; the CLI's `--version`, `git --version` and `anubis-due once --help` in the runner's, which also proves the git floor holds on the image; and that both images carry the three labels); then a Trivy scan of each image's `docker save` tarball (`trivy image --input`, the same pinned scanner and flags; the scanner container never gets the Docker socket) with HIGH/CRITICAL with a published fix failing the job; no layer cache, the one expensive layer depends on the sources |
| `e2e` (own workflow, `e2e.yml`) | **nightly (03:17 UTC) and on demand**, timeout 30 min, never on push or PR: the full Playwright suite (`e2e/README.md`). The runner's Docker runs the suite's own throwaway stack (store project `anubis-e2e`, app image built by `scripts/app.sh up`, project `anubis-app-e2e`), JDK 21.0.13 for the seed (restoring the Gradle cache only, "The Gradle cache" below; the seed's `./gradlew` runs behind `scripts/gradle-retry.sh` like CI's other Gradle calls; the keystore is made by keytool in the app's image), Chromium cached by Playwright version; its last spec (`runner.spec.ts`) also builds and runs the real runner container (project `anubis-runner-e2e`) against a stub Toadie in a container on a throwaway network (a few more minutes: the Run E2E step took 3 before it, so 30 min stays ample); `failOnFlakyTests` makes a pass-on-retry red; the HTML report and the containers' last log lines (`e2e/stack-logs/`) are an artifact. A red nightly opens or comments on the issue "Nightly e2e is failing" (`ci-alert.yml`); an on-demand run stays quiet |
| `alert` | on a red master run, opens or comments on the one "master CI is failing" issue (`ci-alert.yml`, labelled `ci-failure`); closing it is manual |

## The Gradle cache

setup-java's `cache: gradle` keys on the build files alone (`~/.gradle/caches` and `~/.gradle/wrapper`), and the first job to finish on a new key
saves it. Before 2026-12-14 that was often `gradle-vulnerability-scan` (only `:verifySettingsPluginAudit`: 59 MB against `build`'s 340 MB), so
the nightly e2e restored a partial cache (a hit) and downloaded nearly every jar again, and its red runs of 2026-12-11 and 2026-12-12 were
Maven Central misses in `:core:seedStore`. Now **only `build` saves**: `gradle-vulnerability-scan` and the nightly `e2e.yml` set setup-java's
`cache-read-only: true` (restore without a post-job save; no other action is needed, so the SHA pins stay as they are). A new Gradle job restores
only, unless it resolves the whole graph as `build` does. After a change of the build files the first nightly may still start cold, until a
`build` run on `master` has saved the new key.

**The key** is setup-java's `cache-dependency-path`, one list in both workflows (`GRADLE_CACHE_KEY_FILES`, a workflow-level `env` of
`ci.yml` and of `e2e.yml`, kept equal or they never share a cache): the lockfiles (`*gradle.lockfile`, `*/*gradle.lockfile`),
`gradle/libs.versions.toml`, `gradle/verification-metadata.xml`, the wrapper's properties, `gradle.properties` and `settings.gradle.kts`,
the files that decide which jars and which Gradle are downloaded. Not setup-java's default `**/*.gradle*`: it takes in
`build.gradle.kts`, so a release's `version` bump made a new key and every release's first runs downloaded every jar again (on
2026-12-13/14 four of them met a plugin-portal or Maven Central outage). A change of a dependency still starts cold (setup-java has no
restore key), and so does the first run after a change of the list.

## Local gates vs CI

The store's tests need Docker (Testcontainers): the runner has it, and `scripts/gates.sh` exports `DOCKER_HOST` for OrbStack's
socket when the variable is unset and the socket exists.

`scripts/gates.sh` runs the `build` job's gate (`check :cli:installDist :server:installDist`, strict verification), the `web` job's steps and the `e2e-static` job's steps locally (`jvm`, `web`, `e2e` or `all`, the default; the npm stages use the Node of `mise.toml`, and need the network for `npm ci` and `npm audit`). The **full browser suite** is `JAVA_HOME=$(mise where java) npm --prefix e2e test` (Docker; minutes; builds the app image; leaves nothing running): not part of `all`, run by CI nightly. **CI-only** on purpose:

- the Gradle vulnerability scan and the image scan (`images`): they read a live advisory database, so their result changes overnight
  without a commit; the image builds themselves can be tried with `scripts/app.sh up` and `scripts/schedule.sh up` against a throwaway (`.claude/docs/app.md`, `.claude/docs/schedule.md`);
- `resolveAllDependencies`: it resolves every configuration, including ones `check` never touches (for example
  `kotlinKlibCommonizerClasspath`), so it is the early, retried proof that the locks and the verification metadata cover the
  whole graph. Locally, the regeneration commands in `dependencies.md` already resolve the same set.

## Not here (yet)

- **Anubis's own runs** (the hourly poll, which also re-assesses the known pairs weekly) do not run in GitHub Actions: Toadie and Hammurabi listen on the
  user's Mac only, so the scheduler is a container on the user's machine (`schedule.md`, DESIGN.md §4.2, M1-2b). GitHub-hosted CI may later run the
  report-only advisory sweep (§5.5).
