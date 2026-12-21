### What Anubis reads

The same runs as `flake-rate`: the newest 100 completed runs of each of `ci.yml`, `e2e.yml` and `quality.yml` on the default branch, of the last 30 days, that the branch itself triggered (a push, a schedule or a manual run, never a pull request) and that ended in `success`, `failure` or `timed_out`.

A run failed and then passed when it went green on a re-run after a job had failed or timed out, or when a later run of the same workflow passed on the same commit. It is flaky, and counts in `flake_pct`, when a step that runs tests is among those that failed. Anubis tells by the step's name: it speaks of tests (test, e2e, coverage, playwright, journeys, smoke, quality gates) or calls Gradle with `check`, `build` or a test task. A name that starts with pull, install, resolve, scan and the like is not one. A run that broke elsewhere only (an image build, a download, a scan) is counted in `flaky_elsewhere`, which has no bar.

A job GitHub concluded `cancelled` is a time-out when it ran for its `timeout-minutes` (360 when it declares none), read from the workflow at the run's commit.

### How to keep each measurement within its bar

- Each finding names the run, its commit, and the job and step that failed. Fix the test, or raise the job's `timeout-minutes` only if the job is truly that slow.
- GitHub does not say why a step failed, so an outage inside a step that runs tests counts: download what the tests need in a step of its own before them.
- Give a step that runs tests a name that says so. The findings name every step left out of the rate.
- Over 40 runs to look into, the rate reads the runs from the oldest of the newest 40 on: `runs_unlooked` and `window_days` say how much was left out. Re-runs of cancelled runs count toward the 40.
- `timeouts_unread` counts cancelled jobs whose limit could not be read (an expression, a missing file): give the job a literal `timeout-minutes`.

### When it cannot measure

`flake_pct` is left out, with a finding, when fewer than 20 runs were counted, or when the newest 40 to look into reach back under 7 days (provisional): a bar on it is then an ERROR. The check is an ERROR when the repo is not on github.com or has none of the three workflows on its default branch. A test retried inside one run is not seen.
