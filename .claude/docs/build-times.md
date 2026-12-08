# Build times

Anubis measures the siblings' build times (`buildtime.v0`, DESIGN.md M1-4), so its own must stay bounded too (§11: the
assessor's cost and time are themselves measured).

- **Status, 2026-12-06 (the scaffold):** `scripts/gates.sh` from a warm Gradle daemon takes seconds; a cold CI `build` job is
  dominated by dependency resolution.
- **The budgets (0.21.0, 2026-12-08):** `scripts/timings/budgets.json`, by the family's rule (Astrolabe's: target = the median of
  at least ten green master runs rounded up to 30 s; alarm = the larger of 1.5 × target and 1.2 × the slowest run, rounded up to a
  minute), measured from the 20 newest green master runs of `ci.yml`: `build` 150 / 300 s (median 138 s, slowest 250 s) and
  `gradle-vulnerability-scan` 60 / 120 s (median 56 s, slowest 80 s). `web`, `e2e-static` and `images` had nine green master
  runs and get their rows at ten. Not yet: a port of the siblings' `<repo>/scripts/timings/ci-times.mjs` for the report. A breach
  or a rising trend is an investigation entry here, never a reason to raise a number silently.
- **The store's tests (M3-1, 2026-12-07):** one Testcontainers Postgres per test JVM (a few seconds to start with the image cached;
  CI pre-pulls it), a scratch database per test (about 0.2 s each with its migration), and two lock tests that wait out a 2 s call
  time-out. Watch this line first when the suite's time rises.
- **The browser suite (M3-2b S12, 2026-12-08):** `npm --prefix e2e test` takes about 15 seconds for the 12 specs once the stack is up, and
  the whole run (store, seed, image build, app start, teardown) about 35 seconds with the image layers cached (2 minutes the first time
  here); a cold CI run builds the image from nothing, so the nightly's 30-minute timeout is headroom. It runs nightly, never on push; only `e2e-static` (about a minute) is on the push path.
- **The jobs M3-2b added (first measurements, 2026-12-08, this branch's local `scripts/gates.sh` runs, warm caches; CI will be
  slower, its installs cold):** `jvm` (`check :cli:installDist :server:installDist`, the store's and the server's tests included)
  about 55 s, `web` (`npm ci`, `check:api`, eslint, knip, vitest with coverage, the production build, `npm audit`) about 12 s,
  `e2e-static` about 4 s, the full browser suite (`npm --prefix e2e test`) 35 s to 1.3 min depending on the image layers. **No budget
  yet** for `web`, `e2e-static` or `images`: they wait for ten green master runs, by the rule above, and the `images` job (an image
  build and a scan) has no local figure because the scan is CI-only.
