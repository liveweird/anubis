### What Anubis reads

The same runs as `flake-rate`: the newest 100 completed runs of each of `ci.yml`, `e2e.yml` and `quality.yml` on the default branch (a workflow the repo lacks is skipped), of the last 30 days. A run counts when the branch itself triggered it (a push, a schedule or a manual run, never a pull request) and it ended in `success`, `failure` or `timed_out`.

A counted run failed and then passed when:

- it passed on a re-run: it ended in `success` on a later attempt, and a job of an earlier attempt had failed or been cut by its time-out; or
- it failed, and a later run of the same workflow passed on the same commit (the nightly nobody re-runs).

Such a run is flaky, and counts in `flake_pct`, when a step that runs tests is among those that failed. Anubis tells by the step's name: it speaks of tests (test, e2e, coverage, playwright, vitest, journeys, smoke, quality gates), or it calls `gradlew` with `check`, `build` or a test task. A step that starts with pull, install, resolve, download, scan and the like only prepares for tests. A run that broke elsewhere only, such as an image build, a download or a scan, is counted in `flaky_elsewhere`, which has no bar.

A job GitHub concluded `cancelled` is a time-out when it ran for as long as its `timeout-minutes` (GitHub's 360 minutes when the job declares none), read from the workflow file at the run's commit. A cancellation after a newer push is not, and neither is a job cancelled while it was queued (no step started).

### How to keep each measurement within its bar

- Each finding names the run and its commit, and the job that failed or timed out before the re-run passed (with the first failed step, or the minutes it ran). Fix the test or step, or raise the job's `timeout-minutes` only if the job is truly that slow: a re-run that goes green is what makes the run flaky.
- GitHub does not say why a step failed, so an outage inside a step that runs tests counts like a flaky test: download what the tests need in a step of its own before them.
- Give a step that runs tests a name that says so. The findings name every step that was left out of the rate.
- `flake_pct` reads the last 30 days. When more than 40 runs passed on a re-run or on a later run, only the newest 40 are looked into and the rate reads the runs from the oldest of them on: `runs_unlooked` and `window_days` say how much was left out and how far back it reads. Re-runs of cancelled runs count toward the 40, so cancel less, or re-run less.
- `timeouts_unread` counts cancelled jobs whose time-out could not be read (an expression, a name no job declares, a missing file); they are not counted as time-outs. Give the job a literal `timeout-minutes`.

### When it cannot measure

`flake_pct` is left out, with a finding, when fewer than 20 runs were counted, or when more than 40 runs passed on a re-run or a later run and the newest 40 reach back under 7 days (provisional): nothing measured is never a pass, and a bar on it is then an ERROR. The check is an ERROR when the repo is not on github.com or when none of the three workflows exists on the default branch. A test retried inside one run and pull requests are not seen.
