### What Anubis reads

The coverage your own CI measured, from one artifact named `anubis-reports` that the repo's workflow uploads with `actions/upload-artifact`. Anubis lists the 20 newest successful runs on the default branch that a push triggered (never a pull request's), asks the newest 5 of them for the artifact, and downloads at most 3. Upload `anubis-reports` from a workflow that runs on every push to the default branch. Anubis builds and runs nothing.

- JVM: Kover's XML report (JaCoCo format, at most 4 MiB), the zip entry named `kover/report.xml` or ending in `/kover/report.xml`. The `LINE` and `BRANCH` counters of the whole report give `jvm_line_pct` and `jvm_branch_pct`.
- Web: vitest's `json-summary` file, an entry named `coverage-summary.json` in any directory. `total.lines` and `total.branches` give `web_line_pct` and `web_branch_pct`.

### How to keep each measurement within its bar

```yaml
- uses: actions/upload-artifact@<pinned version>
  with:
    name: anubis-reports
    path: <the files, so that the zip entries are named as above>
    retention-days: <days>
```

- Raise the coverage the bars name by testing the code that is uncovered; the percentages are the share of the whole project, computed from the counts.
- A repo that publishes only one half (JVM or web) gets an ERROR for the bars of the missing half, until it publishes both.
- Each half comes from the newest artifact that holds its file, so a docs-only run that uploads only the web half is fine. Keep uploading both halves from the runs on the default branch.
- `artifact_age_days` is the age of the artifact used. A repo that does not push to the default branch for a while, or an artifact that expired (set `retention-days`), makes it grow.
- The zip holds one Kover report and one summary, never an aggregate beside its parts.

### When it cannot measure

The check applies (else NOT_APPLICABLE) only when a workflow names `anubis-reports` and has an `actions/upload-artifact` (or `/merge`) step. A half with no file in the newest artifacts, or with no lines or branches to count (0 of 0), is not measured: its numbers are left out, never 0, and a finding says which. A bar on a number that is left out is an ERROR, never a pass. It is an ERROR too when the repo is not on github.com, when no successful default-branch push run has the artifact, or every one has expired, when the zip is over its bounds (32 MiB, 5,000 entries, 16 MiB an entry, 128 MiB inflated), when a report is not valid, or when a zip holds two Kover reports or two summaries.
