### What Anubis reads

- `scripts/timings/budgets.json` and the workflow files `.github/workflows/ci.yml`, `e2e.yml` and `quality.yml`, from the repo's files. Nothing in them is run.
- From the GitHub API: the newest 20 successful runs of each of those workflows on the default branch, and the start and end time of each job (queue time is not counted). A job name's samples are pooled across the workflows. For each job Anubis takes the median and the p90.

### How to keep each measurement within its bar

1. Declare a budget for each job in `scripts/timings/budgets.json`:

   ```json
   { "budgets": { "ci": { "build": { "target": 240, "alarm": 420 } } } }
   ```

   `budgets.ci` is required; a key is the job's name as GitHub names it; `alarm` is required and `target` optional, in seconds. Keys that start with `_` are ignored. A `trend.window` must be a whole number from 1 to 20. `budget_declared` is 0 without the file.
2. Keep each job's p90 under its `alarm` (`jobs_p90_over_alarm`) and under its `target` (`jobs_over_target`): speed the job up, or raise the number in the same change with a reason. A budget row that no successful job matched counts in `budgets_unmeasured`: fix the name, or delete the row.
3. Give every job a literal `timeout-minutes`, a positive number, in its workflow. A job without one has GitHub's 360 minutes (`jobs_without_timeout`). `timeout_use_pct` is the highest p90 as a share of its job's time-out: choose the time-out so the p90 sits well inside it.
4. Keep `timeout-minutes` readable: an expression (`${{ ... }}`), a value that is not a positive number, a merge key (`<<`) or a call of a reusable workflow that is not in the repo makes the time-out unknown (`jobs_timeout_unknown`). A reusable workflow in the repo (`uses: ./.github/workflows/x.yml`) is read one level deep, and every leg of a matrix job has the job's own time-out.

### When it cannot measure

An ERROR: the repo is not on github.com; none of the three workflows exists on the default branch; none has a successful run there; `budgets.json` is invalid (see 1); or a workflow file is not valid YAML, has no `jobs`, or is refused by the YAML guard (very large, deeply nested, or with many aliases).
