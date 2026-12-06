# Build times

Anubis measures the siblings' build times (`buildtime.v0`, DESIGN.md M1-4), so its own must stay bounded too (§11: the
assessor's cost and time are themselves measured).

- **Status, 2026-12-06 (the scaffold):** `scripts/gates.sh` from a warm Gradle daemon takes seconds; a cold CI `build` job is
  dominated by dependency resolution. No budget yet.
- **When to add budgets:** once ten green `ci` runs on master exist, set `scripts/timings/budgets.json` by the family's rule
  (Astrolabe's: target = the median of at least ten green master runs rounded up to 30 s; alarm = the larger of 1.5 × target and
  1.2 × the slowest run, rounded up to a minute), and port `ci-times.mjs` for the report. A breach or a rising trend is an
  investigation entry here, never a reason to raise a number silently.
