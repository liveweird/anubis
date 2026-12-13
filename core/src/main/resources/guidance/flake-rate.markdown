### What Anubis reads

Only GitHub's API: the newest 100 completed runs of each of `ci.yml`, `e2e.yml` and `quality.yml` on the default branch (a workflow the repo lacks is skipped), of the last 30 days. A run counts when the branch itself triggered it (a push, a schedule or a manual run, never a pull request) and it ended in `success`, `failure` or `timed_out`.

A counted run is flaky when:

- it passed on a re-run: it ended in `success` on a later attempt, and a job of an earlier attempt had failed; or
- it failed, and a later run of the same workflow passed on the same commit (the nightly nobody re-runs).

`flake_pct` is the flaky runs as a share of the counted ones. A pass followed by a failure on one commit is not counted.

### How to keep each measurement within its bar

- Each finding names the run and its commit. A run that passed on a re-run names the job and first failed step of the failed attempt; a run that failed while a later run passed names the failed run and the run that passed. Fix that test or step; a re-run that goes green is what makes the run flaky, so do not hide the failure behind one.
- GitHub does not say why a job failed, so a registry or network outage counts like a flaky test: pin or cache what the job downloads where you can.
- A job cut by its time-out (GitHub concludes it `cancelled`), a test retried inside one run and pull requests are not seen.

### When it cannot measure

`flake_pct` is left out, with a finding, when fewer than 20 runs were counted in the last 30 days: nothing measured is never a pass, and a bar on it is then an ERROR. The check is an ERROR when the repo is not on github.com, when none of the three workflows exists on the default branch, or when more than 40 runs passed on a re-run in the 30 days (each costs one request).
