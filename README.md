# Anubis

Anubis weighs the quality of a family of projects: docs that match the code, conventions, complexity, the dependency update
gap, API quality, design principles, tests and build times. It runs packs of checks (tools first, an LLM last) over each repo,
keeps the measurements as history, and reports a verdict per pack and repo to [Toadie](https://github.com/liveweird/toadie)
as a conformance runner, so that [Hammurabi](https://github.com/liveweird/hammurabi)'s decisions show whether they are followed.

Status: **0.48.0**: `anubis run` with seven available packs: `buildtime.v0` (CI times against each repo's own budgets), `deps.v1` (the
dependency update gap), `buildtime.v1` (CI job p90 against the alarm and the time-out), `docs.v1` (doc references and the
always-loaded docs), `docs.v2` (`docs.v1` plus the links to a heading, the bare file names and directories the docs name, and the size of
`AGENTS.md`) and `conventions.v1` (suppressions in the repo's own sources, each with a comment that says why, their count
ratcheted; `anubis baseline accept` re-accepts a baseline with a reason), `docs.v3` (`docs.v2`'s bars, where a path under a directory the repo's own `.gitignore` ignores and a number pattern a file fits are no broken references, and the bare names of scripts and configuration files are read) and `tests.v1` (the coverage of the JVM and web code a repo's own CI measured, read from its `anubis-reports` artifact, the flake rate of its default branch's CI runs of the last 30 days, and the tests it declares in each layer of the pyramid (unit, integration, end-to-end), read from its files and measured without a bar), and four incubating ones, `tests.v2` (`tests.v1` with `flake-rate-v2`: only failures in steps that run tests count, a job cut by its time-out is a failure, and over 40 runs the newest 40 are looked into instead of an `ERROR`), `buildtime.v2` (`buildtime.v1` plus how long the JVM tests take, read from the JUnit XML in the same artifact: no test over 10 s), `complexity.v1` (the size and the
decision points of Kotlin and TypeScript functions, the long and complex ones ratcheted) and `deps.v2` (`deps.v1` plus the Gradle wrapper's gap,
the GitHub Actions' gaps, whether each `package-lock.json` records its `package.json`'s ranges and how far behind the Docker base images of the
repo's own Dockerfiles and the images of its compose services are, against Docker Hub). The hourly runner also re-assesses every (rule, repo) pair Toadie
has ever listed once its last attempt is a week old, waived or not, and once a day sweeps every repo of `targets.yaml` with every pack
(nothing goes to Toadie), so the report app's overview fills. Every pack version has a page in the report app
(`/packs/<id>`, the page an ADR links), with its checks, bars, changelog and the rules that adopted it; the app has a light, dark
or system theme and a changelog of every release. `--repo …
--pack …` prints a local report; `--due` runs what Toadie says is due and reports the verdicts back to it. Packs are YAML
manifests under [`packs/`](packs), started with `anubis new pack`, checked by `anubis validate` and tried with `anubis try`; a check in a pack can apply only to
repos with given traits (`appliesTo`), which `anubis facts` shows. `--due` and `--all` runs are kept in a Postgres history store
(`scripts/store.sh up`), which holds the baselines a `ratchet: true` threshold is judged against and, from 0.16.0, the detail of each result (checks,
threshold outcomes, the first findings); Toadie's message carries the score's change since the last kept result. From 0.17.0 the kept history has a report app (below); from 0.18.0 its home is the cross-repo overview.
The design and the plan are in [`DESIGN.md`](DESIGN.md).

## Use

```bash
anubis run --repo https://github.com/liveweird/hammurabi --pack buildtime.v0   # local report only
anubis run --due                                    # what Toadie (localhost:8081) says is due, reported back
anubis run --due --no-report-to-toadie              # the same, without reporting
anubis run --due --known-older-than 7               # plus every known (rule, repo) last tried 7+ days ago (the runner's loop)

anubis new pack docs.v2                             # a pack's next version (or a new pack): an incubating skeleton under packs/
anubis validate --since v0.6.0                      # the pack manifests, and no material change since that tag
anubis try buildtime.v0 --repo ../hammurabi         # one pack (or one check, e.g. ci-durations) on one repo
anubis try buildtime.v0 --repo ../hammurabi --packs packs   # with edited manifests, before they are built in
anubis facts --repo https://github.com/liveweird/hammurabi  # what Anubis detects in a repo (the traits appliesTo uses)
anubis try deps.v1 --repo https://github.com/liveweird/hammurabi  # the dependency update gap
anubis try deps.v2 --repo ../hammurabi --packs packs  # the same plus the wrapper, the actions, the lock sync and the Docker base and compose images (incubating)
anubis try buildtime.v1 --repo https://github.com/liveweird/hammurabi  # CI job p90 vs alarm and time-out
anubis try tests.v1 --repo https://github.com/liveweird/hammurabi --packs packs  # the coverage its CI measured (the artifact anubis-reports) and its CI's flake rate, against the bars
anubis try pyramid-shape --repo ../hammurabi  # the tests it declares in each layer (unit, integration, e2e): the check of tests.v1 that has no bar yet
anubis try buildtime.v2 --repo https://github.com/liveweird/hammurabi --packs packs  # buildtime.v1 plus the test times from the JUnit XML in anubis-reports (incubating)
anubis try docs.v1 --repo https://github.com/liveweird/hammurabi  # broken doc references, always-loaded docs
anubis try docs.v2 --repo https://github.com/liveweird/astrid  # broken anchors, unresolved file names, AGENTS.md bytes
anubis try conventions.v1 --repo https://github.com/liveweird/astrid  # suppressions without a reason
anubis run --all                    # every pack over the repos in targets.yaml; nothing goes to Toadie, the run is kept
anubis run --all --no-store         # the same, reading no baselines and keeping nothing
anubis run --all --since-last 24    # the same, only if the newest kept sweep is 24 h old (the runner's daily sweep)
anubis run --due --store-url jdbc:postgresql://localhost:15441/anubis
```

`scripts/schedule.sh up` starts the hourly run as a container (it joins Toadie's and the store's Docker networks and publishes nothing; the
log is `docker`'s: `scripts/schedule.sh status`; `run-now` and `down` go with it). Nothing of Anubis runs on the host
(`.claude/docs/schedule.md`). `scripts/schedule.sh baseline list` shows the ratchets' baselines, and `scripts/schedule.sh baseline accept
--repo … --pack conventions.v1 --check suppressions --measurement count --value N --reason "…"` re-accepts one after a justified
regression (`--value` is the newest kept value you reviewed: a newer one is refused), in a one-off container on the store's network.

Secrets are read from `0600` files: `~/.config/anubis/github.token` (optional, raises GitHub's rate limit) and
`~/.config/anubis/toadie-report.key` (Toadie's `report` key, for `--due`; `--toadie-key-file` names another). The history
store's password is a fixed local one, the family's way (no file).

`--due` and `--all` runs that have results are kept in the history store (Postgres on `127.0.0.1:5441`, `--store-url` names
another on this machine), which also holds the baselines `ratchet` thresholds are judged against; `--no-store` leaves it alone.
`--repo` runs read baselines but keep nothing. A run that needs the store when none answers is an `ERROR` (one `anubis: store: <why>`
line, exit 3 unless a result is a `FAIL`): `--all` and a ratcheted `--repo` run need `scripts/store.sh up`, or `--no-store`.

The store's container is `scripts/store.sh up` (needs Docker; it writes no file: starts
Postgres 19 on `127.0.0.1:5441` and waits until it is healthy), `status` and `down`. `down` keeps the data volume; no
subcommand removes it.

## Checking a repo against a pack (for the family's repos)

When a Hammurabi ADR holds a repo to a pack, its verdict shows in Toadie (the entity page) and Hammurabi (the ADR's Conformance panel),
with an evidence link to the run in the report app. **What to change** is on the pack's page in the report app,
`https://anubis.localhost:8491/packs/<pack id>`: each check's bars and a "How to comply" text (what Anubis reads, how to keep each
measurement within its bar, when it cannot measure); the run report links every check to it. To check a repo yourself, before or after
pushing, from any directory:

```bash
~/Sources/anubis/scripts/check.sh docs.v2 .                                    # this checkout's committed HEAD (uncommitted changes are not seen)
~/Sources/anubis/scripts/check.sh conventions.v1 ~/Sources/covenant            # another checkout, by path
~/Sources/anubis/scripts/check.sh tests.v1 https://github.com/liveweird/toadie   # the pushed default branch, the checks that read CI included
~/Sources/anubis/scripts/check.sh ci-job-times https://github.com/liveweird/toadie  # one check of a pack
```

It runs `anubis try` in a one-off container of Anubis's runner image (built from that checkout; the first build takes a few minutes),
with the checkout mounted read-only and the GitHub token, if `~/.config/anubis/github.token` exists, mounted read-only by path. It prints
the verdict, each bar, and after a check that breaks or cannot measure, how to comply. Nothing is stored or reported to Toadie. Exit codes:
0 PASS, 1 FAIL, 2 usage, 3 ERROR. A path checks the files only: a check that reads the repo's own GitHub data (its CI runs and artifacts, its Dependabot
pull requests: `ci-durations`, `ci-job-times`, `coverage`, `test-times`, `flake-rate`, `dependabot-bumps`) needs the https URL. Details: `.claude/docs/schedule.md`, "Checking a repo by hand".

## The report app

After signing in, use the help icon next to Account for the guide to the current page. **All tutorials** opens the quick tour and
the guides for Overview, Runs, Packs, and the Changelog. Tutorials are available in English and Polish.

The kept history is read in a report app (`server/` and `web/`): the overview (every repo × pack, the newest kept result of each
with its trend arrow, and a trend page per pair), the runs list, and a run's report with each result's thresholds and
margins, measurements with sparklines, findings and the change since the last run, in English and Polish. It is read-only (a
SELECT-only database role), signs in one account, and serves https at `https://anubis.localhost:8491` from a self-signed certificate for that name only (no CA to install):
`scripts/app.sh cert|up|status|down` after `scripts/store.sh up`. `anubis run --due --report-url https://anubis.localhost:8491` (or
`ANUBIS_REPORT_URL`) makes the reports carry a link to a result in it (off by default). Setup, files and checks: [`.claude/docs/app.md`](.claude/docs/app.md).

## Build

Requires JDK 21 (`mise install` uses the pinned one).

```bash
scripts/gates.sh                                   # the gates CI's jobs run: jvm, web, e2e statics (`scripts/gates.sh jvm|web|e2e`)
./gradlew :cli:installDist                         # the launcher
cli/build/install/anubis/bin/anubis --help
```

## License

MIT, see [`LICENSE`](LICENSE).
