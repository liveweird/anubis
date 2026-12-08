# Build times

Anubis measures the siblings' build times (`buildtime.v0`, DESIGN.md M1-4), so its own must stay bounded too (§11: the
assessor's cost and time are themselves measured).

- **Status, 2026-12-06 (the scaffold):** `scripts/gates.sh` from a warm Gradle daemon takes seconds; a cold CI `build` job is
  dominated by dependency resolution. No budget yet.
- **When to add budgets:** once ten green `ci` runs on master exist, set `scripts/timings/budgets.json` by the family's rule
  (Astrolabe's: target = the median of at least ten green master runs rounded up to 30 s; alarm = the larger of 1.5 × target and
  1.2 × the slowest run, rounded up to a minute), and port `ci-times.mjs` for the report. A breach or a rising trend is an
  investigation entry here, never a reason to raise a number silently.
- **The store's tests (M3-1, 2026-12-07):** one Testcontainers Postgres per test JVM (a few seconds to start with the image cached;
  CI pre-pulls it), a scratch database per test (about 0.2 s each with its migration), and two lock tests that wait out a 2 s call
  time-out. Watch this line first when the suite's time rises.
- **The browser suite (M3-2b S12, 2026-12-08):** `npm --prefix e2e test` takes about 15 seconds for the 12 specs once the stack is up, and
  the whole run (store, seed, image build, app start, teardown) about 35 seconds with the image layers cached (2 minutes the first time
  here); a cold CI run builds the image from nothing, so the nightly's 30-minute timeout is headroom. It runs nightly, never on push; only `e2e-static` (about a minute) is on the push path.
