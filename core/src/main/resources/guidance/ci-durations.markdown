### What Anubis reads

- `scripts/timings/budgets.json` on the default branch, through the GitHub API.
- The newest 20 successful runs of each of `.github/workflows/ci.yml`, `e2e.yml` and `quality.yml` on the default branch (a workflow the repo lacks is skipped), and the start and end time of each of their jobs. Only successful jobs count, and queue time does not. A job name's samples are pooled across the workflows.

### How to keep each measurement within its bar

Declare a budget for every CI job whose time matters:

```json
{
  "trend": { "window": 5 },
  "budgets": {
    "ci": {
      "build": { "target": 240, "alarm": 420 }
    }
  }
}
```

- `budgets.ci` is required. Each key is a job name as GitHub names it; `alarm` is required and `target` is optional, both in seconds and positive. A key that starts with `_` is ignored, so it can hold a comment.
- `trend.window` (a whole number from 1 to 20, default 5) is how many of a job's newest samples its median is taken over.
- `budget_declared` is 0 without the file. `jobs_over_alarm` counts the jobs whose median is over their `alarm`: make the job faster, or, when the new time is the right one, raise `alarm` in the same change and say why in the commit.
- `budgets_unmeasured` counts budget rows that no successful job matched. Fix a name that differs from the job's name in the Actions UI, and delete the rows of jobs that are gone. A step inside a job is not measured.

### When it cannot measure

The check is an ERROR when the repo is not on github.com, when none of the three workflow files exists on the default branch, or when `budgets.json` is not valid JSON, has no `budgets.ci` object, has a row without a usable `alarm`, or has a `trend.window` that is not a whole number from 1 to 20. Fix the file, or add the workflow.
