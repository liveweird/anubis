# CI

`.github/workflows/ci.yml` runs on every push to `master` and every pull request. All actions are pinned by commit SHA (with
the tag in a comment) and bumped by Dependabot weekly (`.github/dependabot.yml`: Gradle, npm for `web/`, GitHub Actions and the Dockerfile's base images). The Trivy image
in `gradle-vulnerability-scan` and `images` is pinned by digest and **not** covered by Dependabot (its docker ecosystem reads Dockerfiles
only): bump it by hand, in step with the siblings' `ci.yml`.

| Job | What it runs |
|---|---|
| `build` | the lockfile presence check; a background pre-pull of the store tests' Postgres image (`PostgresTestSupport.IMAGE`; a cold pull inside the first test costs seconds); `resolveAllDependencies` behind `scripts/gradle-retry.sh` (only a transient Maven Central / plugin-portal miss is retried); `check :cli:installDist :server:installDist` with `--dependency-verification strict`; `anubis validate --since <the nearest v* tag>` over `packs/` (the checkout fetches the whole history for it; a tag from before `packs/` existed, v0.5.0, has no packs to compare); a `git diff --exit-code` over the lockfiles and verification metadata; the reports as an artifact |
| `gradle-vulnerability-scan` | Trivy over every lockfile; fails on any HIGH or CRITICAL advisory |
| `web` | the report app's SPA in `web/` (Node from `.nvmrc`, timeout 15 min): `npm ci --legacy-peer-deps`; `check:api` (the generated `src/api/schema.ts` against the server's spec); eslint (zero findings); knip; vitest in a shuffled order (the seed goes to the job summary before the run) with the coverage floors of `web/vite.config.ts`; the production build; `npm audit --omit=dev --audit-level=high` last, so an overnight advisory hides no real gate |
| `images` | **master pushes only**, timeout 30 min: `docker build` of the report app's image (`Dockerfile`, `.claude/docs/app.md`), then a Trivy scan of it (HIGH/CRITICAL with a published fix fail the job); no layer cache, the one expensive layer depends on the sources |
| `alert` | on a red master run, opens or comments on the one "master CI is failing" issue (`ci-alert.yml`, labelled `ci-failure`); closing it is manual |

## Local gates vs CI

The store's tests need Docker (Testcontainers): the runner has it, and `scripts/gates.sh` exports `DOCKER_HOST` for OrbStack's
socket when the variable is unset and the socket exists.

`scripts/gates.sh` runs the `build` job's gate (`check :cli:installDist :server:installDist`, strict verification) and the `web` job's steps locally (`jvm`, `web` or `all`, the default; the web stage uses the Node of `mise.toml`, and needs the network for `npm ci` and `npm audit`). **CI-only** on purpose:

- the Gradle vulnerability scan and the image scan (`images`): they read a live advisory database, so their result changes overnight
  without a commit; the image build itself can be tried with `scripts/app.sh up` against a throwaway (`.claude/docs/app.md`);
- `resolveAllDependencies`: it resolves every configuration, including ones `check` never touches (for example
  `kotlinKlibCommonizerClasspath`), so it is the early, retried proof that the locks and the verification metadata cover the
  whole graph. Locally, the regeneration commands in `dependencies.md` already resolve the same set.

## Not here (yet)

- **Anubis's own runs** (the weekly sweep and the hourly poll) do not run in GitHub Actions: Toadie and Hammurabi listen on the
  user's Mac only, so the scheduler is a launchd agent there (DESIGN.md §4.2, M1-2a). GitHub-hosted CI may later run the
  report-only advisory sweep (§5.5).
- A fixture-based golden-measurement job arrives with M2-10.
