### What Anubis reads

Every `uses:` of every job and step in the workflow files directly under `.github/workflows/` (`*.yml`, `*.yaml`), as YAML; nothing is run. For each action it asks GitHub for the releases of the action's repository (the newest 100, pre-releases left out) and compares the release dates.

- `uses: actions/checkout@v6` is the newest 6.x; `@v6.0.1` is that release.
- `uses: actions/checkout@<40-hex SHA> # v6.0.1` takes its version from the first word of the comment after it. The comment is never checked against the SHA, so keep it true.
- A local action or workflow (`./.github/actions/x`) is not a dependency.

### How to keep each measurement within its bar

The gap is the time between the release you use and the newest release. `libyears` sums the gaps, `majors_behind` counts the actions a major behind, and `outdated` counts those behind at all.

- Raise the ref of the oldest and the major-behind actions (the findings list the ten largest gaps with file and line); keep the comment of a SHA pin in step.
- A reference counts in `unresolved` when it is a `docker://` image, an expression, a branch or a tag that is no version (`@main`), a SHA with no version comment, or an action whose repository GitHub does not show.

### When it cannot measure

An ERROR when the repo has no workflow file, has more than 100, or one of them is over 512 KiB, is not valid YAML, has no `jobs`, or has more than 20 anchors and aliases; when no workflow uses an action, or none of the actions can be placed; when the actions come from more than 50 repositories; or when a pinned line has a newer release but no release of its line gives a date.
