# The hourly runner: running it

The hourly `anubis run --due` (DESIGN.md §4.2, M1-2b) is **one container**, the `anubis-runner` service of `ops/schedule/compose.yaml`
(compose project `anubis-schedule`). Everything is started by `scripts/schedule.sh`; the compose file is never run by hand. **Nothing of
Anubis runs on the host and nothing of its making is kept there** (no launchd agent, no log, no password or key file of its own): the
only host files are the user's own `~/.config/anubis/toadie-report.key` and `github.token`, mounted read-only into the container.
Starting it starts real reports to the user's Toadie, so only with the user's OK.

## What runs when

The image is the Dockerfile's `runner` stage (the `:cli` distribution, git, and the loop `ops/schedule/anubis-due` as PID 1; `app.md`
"What the container is"). The loop waits `ANUBIS_DUE_FIRST_DELAY` seconds after the container starts (300), then runs `anubis run --due
--known-older-than $ANUBIS_DUE_KNOWN_DAYS` every `ANUBIS_DUE_INTERVAL` seconds (3600). It prints a header and the exit code of every run to stdout: **Docker's json-file log is the
only log** (three files of 10 MB), read with `scripts/schedule.sh status`. A run takes the lock `/tmp/anubis-due.lock`, so a second one
(`run-now` during a scheduled run) is skipped, exit 75 (a stale lock is taken over under a guard: below); a run is stopped after 3000 s (TERM, KILL 30 s later, exit 124) and the loop goes
on. A stopped container (`docker stop`, a restart of the engine) ends a run in progress, releases the lock and logs `stopped`.

**A stale lock is taken over under a guard (0.28.0).** The lock is a file holding its owner's pid, made whole and then hard-linked to its name (`ln` fails
when the name exists), so it never exists without an owner. A lock whose process is gone (a SIGKILLed run) or that holds no pid is *stale*, and
is taken over only under a second file, `<lock>.takeover`, taken the same atomic way (a hard link of the taker's own pid file): under it the taker
reads the lock again and judges its holder again, and only a lock that is still the same dead holder's is removed and made again as the taker's own;
a live holder, or a lock somebody made in between, is left alone and the run is skipped (75). A taker that cannot get the guard **does not wait**: a guard
whose pid is alive is a takeover in progress (skipped, 75, `skipped: run N is taking over a stale lock`); a guard that is **gone or reads empty is no dead
holder**, so `ln` is tried again (three times) and nothing is removed (an empty guard that stays gives `skipped: another run is taking over a stale lock`);
only a guard that holds something and no live process (a taker SIGKILLed in the middle of a takeover) is removed, after being read once more, and taken.
Under the guard a lock that **is no longer there is never removed**, only made with `ln` (a fresh run may have made it since the look; removing it would
give two runs at once); only a lock that exists, is still the judged holder's and is no live process is removed. So two takers that find the same stale
lock are told apart, and exactly one runs (no `flock`: the tests run the script on the Mac, which has none, so one portable implementation is what is
tested). **What is left**, honestly: a stale *guard* that two other takers find in the same instant. Removing a guard is not atomic with the look at it
nor with taking a new one, so the second taker can remove the first one's fresh guard, both take over under a guard each, and the second can remove the
lock the first has just made: a duplicate run, the worst of it. It needs a SIGKILL in the middle of a takeover first, which needs a stale lock first. `ANUBIS_DUE_TAKEOVER_HOOK`
is the tests' seam (a command run while the guard is held, at the stages `held` and `checked`); no shipped file sets it (`ComposeScheduleTest` pins that).
A pid file that cannot be written is a skip (75) with `skipped: cannot write …`.

**A git floor (0.28.0).** The loop (at its start) and `once` ask `git --version` before anything runs and **refuse a git older than 2.43.0**: one stderr line,
`anubis-due: git 2.42.9 is older than the floor 2.43.0; refusing to run`, and **exit 78** (EX_CONFIG; 64 stays the bad setting). A git whose version is not
read (none on the PATH, a failing one, a line that is not `git version X.Y[.Z]`) is refused too, with `anubis-due: cannot read git's version (git --version said: …)`.
`git version 2.43.0` and Apple's `git version 2.39.5 (Apple Git-154)` are both read. 2.43.0 is Ubuntu noble's git, the oldest one the runner's commands
were checked with. The floor is about **features, not CVEs**: Ubuntu backports security fixes without changing the upstream number, so the version says
nothing about whether a fix is there. With `restart: unless-stopped` a refused container restarts and refuses again, in the log, until the image is
rebuilt; `status` shows the git of the image (below).

| Exit code of a run (`=== exit N`) | Meaning |
|---|---|
| 0 | every result passed (or nothing was due, or the sweep was not yet due: below) |
| 1 | at least one result is `FAIL` |
| 3 | no `FAIL`, at least one `ERROR`: something could not be measured, or the store did not answer (`anubis: store: <why>`) |
| 75 | skipped: another run holds the lock, or another is taking over a stale one |
| 124 | the run took longer than 3000 s and was stopped |

**The known pairs (the weekly sweep, M2-8, M5-2).** 6.8 skips a record that is fresh or waived, so its numbers would stop and it would go `STALE`
between polls. So every run remembers the pairs 6.8 returned (`persistence.md` "The known pairs"), and the loop's runs also **add every known pair
Toadie has given no row-level answer for in `ANUBIS_DUE_KNOWN_DAYS` days** (7; a whole number, 0 is every known pair at every run) to what they assess and
report, waived or not: so every pair is tried at least weekly, with no separate weekly job, and the state lives per pair in the store. A try is any answer
about the row, so a pair Toadie skips (`MODE_MISMATCH`) or refuses (`INVALID`) waits its days too and is not re-run every hour; a request that failed
as a whole is no try. A pair whose row says it no longer exists (`NOT_IN_SCOPE`, `RULE_NOT_ACTIVE`, `UNKNOWN_ENTITY`, `UNKNOWN_RULE`) is forgotten; a
rule that does not use the check id is a `MODE_MISMATCH` to a bound key, so that pair stays (T-CR-13, DESIGN.md §7.2). **One run adds
the pairs of at most 16 repos** (the longest-waiting first; a store full of never-tried pairs takes several hourly runs to catch up, which keeps a run inside
its 3000 s). Each run says what it did in one stderr line, `anubis: known pairs: N remembered, A added (last tried over 7 days ago), F forgotten`, and
`A added (last tried over 7 days ago; H held back for the next run)` when the cap held some back; a run whose store failed prints only the `store:` note. `ANUBIS_DUE_KNOWN_DAYS`, like the loop's tick and time limit, is read by the loop only, not set
by `scripts/schedule.sh`; a value that is no whole number is refused with exit 64 before anything runs. **`run-now` passes only its own ARGS**: add
`--known-older-than DAYS` to it to add known pairs by hand. Because the loop's runs read the store every time, **a store that is down is an `ERROR`
(exit 3) at every hourly run, even one with nothing due** (before 0.22.0 a run with nothing due never opened the store).

**The daily sweep (0.23.0).** Toadie seldom has anything due, so the history store, and with it the report app's overview and trends, would stay
nearly empty. So right after each hourly `--due` run, **under the same lock** and with its own header, 3000 s limit and `=== exit N`, the loop runs
`anubis run --all --since-last $ANUBIS_SWEEP_HOURS` (24): the advisory sweep of `targets.yaml` (DESIGN.md §5.5; the eight repos, every pack that is not
deprecated), which never contacts Toadie, kept as a `SWEEP` run. `--since-last HOURS` asks the store first (`Store.newestRunStart`) and **sweeps
only when the newest kept sweep started HOURS or more ago**, or none was kept; otherwise it fetches nothing, prints `anubis: sweep: the last kept
sweep started <instant>, under 24 hours ago; skipped` and exits 0 (so the usual hourly log is a header, that line and `=== exit 0`), and a store
that cannot answer is the `store:` note and exit 3, never a sweep that could not be kept. The sweep is therefore tried every hour and made once a
day: its start is the due run's start plus the due run's duration, so the next day's try can fall a little under 24 h after it, and that hour skips
(a sweep every 24 to 25 hours). Two accepted costs (review, 0.23.0): a sweep that is not kept (stopped at 3000 s, or a store that
refuses the keep) leaves the old sweep newest, so the next hour sweeps again, with no backoff; and a sweep kept while GitHub or a registry
was down holds its `ERROR` results for a day before the next one. The 3000 s limit is per run, so a worst-case round (due run and sweep
both at the limit) is longer than the interval and the loop runs back to back. The due run's code does not stop the sweep and the sweep's code (1 is normal: some result `FAIL`s; 124: stopped)
does not stop the loop; a TERM during the sweep stops it cleanly like a due run. A `run-now` that holds the lock when the sweep's turn comes makes
it `skipped: run N is still going` (75): it is tried again the next hour. **`ANUBIS_SWEEP_HOURS`** (`off` or a whole number of hours, at least 1,
nine digits at most; else exit 64 before anything runs) is read by the loop only, like `ANUBIS_DUE_KNOWN_DAYS`: `once` (so `run-now`) never
sweeps. **`scripts/schedule.sh` checks and forwards it** as `ANUBIS_SCHEDULE_SWEEP_HOURS` (24 by default; `ops/schedule/compose.yaml`
takes it from the script alone, with no default of its own): the loop's own rule is applied before docker is asked anything, and a value that is
neither `off` nor a whole number of hours of at least 1 (nine digits at most) is refused with **exit 1** and one line, like the script's other settings, `schedule:
ANUBIS_SCHEDULE_SWEEP_HOURS must be off or a whole number of hours, at least 1 (nine digits at most)`: otherwise the container would restart and refuse again. To switch it off, run `ANUBIS_SCHEDULE_SWEEP_HOURS=off scripts/schedule.sh up`
(a prefix of that one command, never an `export`: an exported variable would switch the sweep off at every later `up` of that shell; the browser suite's
throwaway runner sets it; `ScheduleScriptTest` and `ComposeScheduleTest` pin it). `status` prints the setting the running container has (`schedule: sweep every 24 h` or `schedule: sweep off`, `unknown` when it cannot be read); the loop refuses a value that is neither (exit 64; the script has already refused it with 1), and with `restart: unless-stopped` the container then restarts and refuses again: `status` says `the runner is restarting` and shows the end of its log. **Measured on 2026-12-08, in the
real runner:** a full sweep (8 repos × 5 packs, 40 results) took 305 s and peaked at 486 MiB of the container's 1 GiB, so it fits the 3000 s limit
and the memory bound with room, and runs after the due run, never beside it. A sweep also sets and advances ratchet baselines like any kept run
(`persistence.md` "The baseline rule").

A pack the report key is not bound to (Toadie answers 403 to its poll) is skipped by the hourly run, which names no `--pack`: one stderr line
`anubis: toadie: <pack>: skipped, the report key is not bound to it (bind it in Toadie to report it)`, and the run's code is by the verdicts.
When every pack is refused the key is wrong or revoked and the run is an `ERROR`, as is an explicit `--pack` that is refused.

A run that needs the store when none answers is an `ERROR`, but Toadie still gets its rows (DESIGN.md §10.2). The runner reaches the store
as `anubis-store:5432` (the alias of `ops/postgres/compose.yaml`; the store's password is the family's fixed local one, built into the
CLI) and Toadie as `http://toadie-app:8081`, plain http inside the host's Docker networks: the runner joins the store's network
(`anubis_default`) and Toadie's (`toadie_default`), both **external**, and publishes no port.

**Every attempt is recorded (0.26.0, V5 and V6).** At its end each `--due` run and each sweep, a skipped one and a nothing-due one included, writes one
row to the store's `run_attempts` (`persistence.md` "Every attempt of the runner"), which the report app turns into the runner's health line. Two
outcomes of the loop have no row, because the CLI never finished: 75 (skipped by the lock) and 124 (stopped by `timeout`); they are in the log
and in the `status` summary only (repeated time-outs make the app's runner STALE). The due run of the loop is told the sweep setting
(`--sweep-hours "$ANUBIS_SWEEP_HOURS"`) and the interval (`--interval-seconds`, at least 1), which the attempt records so the app does not call a switched-off or less frequent sweep, or a slower loop, late; `run-now` (`once`) passes both too and refuses a wrong setting with exit 64. A run that never opens the store (`--no-store`, a local `--repo` run) writes none either.

## The commands

```
scripts/schedule.sh up [--evidence]   build the image, (re)create the runner, wait until it runs
scripts/schedule.sh status            a summary line first, then state, CLI version, the image's commit and git, evidence setting, the last 40 log lines, the two files present or missing
scripts/schedule.sh run-now [ARGS…]   one run now inside the runner: anubis run --due ARGS…; the exit code is the run's
scripts/schedule.sh baseline list|accept ARGS…   anubis baseline … in a one-off container (below); the exit code is the command's
scripts/schedule.sh store-prune ARGS…            anubis store prune … in the same kind of container ("Pruning old runs")
scripts/schedule.sh down              remove the runner, its image and the workspace volume
```

`up` needs the store (`scripts/store.sh up`) and Toadie's stack up. It **always recreates** the runner, so run it again after a replaced
key or token file (a file bind sees the new file only then), a changed setting, `--evidence` given or dropped, or a re-created Toadie or
store stack (the runner holds the old network until then; a runner that cannot restart says so in `docker ps`). `--evidence` puts
`ANUBIS_REPORT_URL` (`https://anubis.localhost:8491`, the app's port) in the runner's environment, so the rows reported to Toadie carry
links to the report app (`app.md` "Evidence links"); the setting lives in the container, so it is given at every `up`. `status` says
whether it is on, and **leads with one line** worked out from the `=== exit N` lines of the end of the log (its last 2000 lines, streamed through `tail`; the runner must be running):
`schedule: the last K runs ended in an error (exit 3, 3, 124)` when the newest K (three or more, as the app's "failing", due or sweep, newest first) all
exited with something other than 0 and 1, otherwise `schedule: the last run exited N at <the run's start>` (a lock skip, 75, has no `=== exit` line
and is no run; a log with none says `schedule: no run has finished in the log yet`; a log that cannot be read, `schedule: the log could not be read`; a
stopped runner, `schedule: the runner is not running`). **It sees exit codes only**: a run with a FAIL result and a refused report exits 1, which the
app counts as an error (the attempt's `trouble`) and this line cannot. The same failure is in the report app's overview (`app.md` "The runner's
health"). **The image line (0.28.0)**, one line after the CLI's version: `schedule: image [<release> ]<first 12 digits of the commit>[ (dirty)], git <version>` (the release is the image's version label, shown only when it is one). **The sweep line (after the image line)**: `schedule: sweep every 24 h` or `schedule: sweep off`, from `ANUBIS_SWEEP_HOURS` in the container's environment (`docker inspect`); `schedule: sweep unknown` for no value, a value the loop would refuse or no answer, and it never fails `status`.
`up` (and `baseline`, which builds too) passes the release (`version = "x.y.z"` of the root `build.gradle.kts`, `ANUBIS_VERSION`), the commit (`git rev-parse HEAD`) and whether the tree has changes (`git status --porcelain --untracked-files=normal`, with `GIT_OPTIONAL_LOCKS=0`, prints
anything, an untracked file included) to the build as `ANUBIS_VERSION`, `ANUBIS_REVISION` and `ANUBIS_DIRTY`, which the Dockerfile's `runner` and `runtime` stages set
as the labels `org.opencontainers.image.version` (which replaces the Ubuntu base image's own, `24.04`), `org.opencontainers.image.revision` and `ch.nokillswit.anubis.dirty` (`true`, `false` or `unknown`; CI passes the release it reads from `build.gradle.kts`, `$GITHUB_SHA` and `false`).
`status` reads them with `docker image inspect` of the image the running container uses, and the git inside it with `git --version` there; **what it
cannot read is `unknown`** (no git on the host at build time, a failing docker call, a label that is no hash), a revision with no known dirty flag
prints `(dirty unknown)`, and none of it fails `status`. `scripts/app.sh status` prints `app: image [<release> ]<revision>` the same way for the app's image. `run-now --no-store --no-report-to-toadie` is the dry run (the key, the network and the token are used; nothing is
kept or reported). `down` removes only this project's runner, image and workspace volume; the store, its data, the report app and
Toadie are never touched.

## Re-accepting a baseline

`scripts/schedule.sh baseline list|accept ARGS…` is how the user re-accepts a ratchet's baseline (DESIGN.md Q15, `persistence.md`
"Re-accepting a baseline"): `anubis baseline list|accept ARGS…` in a **one-off container of the runner's image**, because nothing of Anubis runs
on the host. It builds the runner's image first (`compose build`, the layer cache makes that quick, so the CLI is this checkout's), then
`docker run --rm` on **the store's network only** (`<store project>_default`, the store's alias `anubis-store` through `ANUBIS_STORE_URL`),
with a read-only root and a 128 MB `/tmp`, `cap_drop ALL`, `no-new-privileges`, 1 GB and 256 processes, and the runner's DNS bounds.
It mounts nothing and publishes nothing: **no Toadie network, no report key, no GitHub token**, so none of them need exist, and the runner
need not be up (the store must). The image's own user (10001) runs it; stdout and the exit code are the command's (2 usage, 3 refused or the
store did not answer), the build output goes to stderr. The arguments reach the CLI untouched (a reason with spaces or quotes is one argument).

```
scripts/schedule.sh baseline list [--repo URL] [--pack ID]
scripts/schedule.sh baseline accept --repo URL --pack ID --check ID --measurement NAME --value N --reason TEXT
```

The fuse's store half holds here: a project other than `anubis-schedule` is refused the real store project (`anubis`) and Toadie's network
as its store's (`check_store_fuse`, before any docker call), so a throwaway can never accept a baseline in the user's history. The tests
(`ScheduleBaselineScriptTest`) run it against the stub `docker`, like the other subcommands. **`list` migrates too**: every store call opens
the store with Flyway's `migrate`, and the image is this checkout's, so run `baseline` (like `up`) from master: a branch with a migration
that has not merged would apply it to the user's real store, which cannot be undone.

## Pruning old runs

`scripts/schedule.sh store-prune ARGS…` runs `anubis store prune ARGS…` (`persistence.md` "Retention of old runs") in the **same one-off container as
`baseline`** (the function `one_off`: the runner's image rebuilt first, the store's network only, read-only root, no capability, no key, no token, no
Toadie), under the same fuse (`check_store_fuse`): a project other than `anubis-schedule` is refused the real store and Toadie's network as its store's,
before any docker call. At least one argument is needed (`--older-than DAYS`); without `--yes` it is a dry run. **Nothing calls it automatically**:
the runner's loop never prunes, and the user decides when. `ScheduleBaselineScriptTest` holds it over the stub `docker`, and like `baseline` it
needs the store running, not the runner, and migrates the store (run it from master).

```
scripts/schedule.sh store-prune --older-than 60          # what would go
scripts/schedule.sh store-prune --older-than 60 --yes    # delete it, in one transaction
```

## Settings

All environment variables of the script; none is remembered.

| Variable | Default |
|---|---|
| `ANUBIS_SCHEDULE_PROJECT` | `anubis-schedule` |
| `ANUBIS_SCHEDULE_TOADIE_NETWORK` | `toadie_default` |
| `ANUBIS_SCHEDULE_TOADIE_URL` | `http://toadie-app:8081` |
| `ANUBIS_SCHEDULE_TOADIE_KEY_FILE` | `~/.config/anubis/toadie-report.key` (absolute) |
| `ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE` | `~/.config/anubis/github.token` (absolute) |
| `ANUBIS_SCHEDULE_ALLOW_CUSTOM` | unset; `1` lifts the fuse's second rule only (below) |
| `ANUBIS_SCHEDULE_FIRST_DELAY`, `ANUBIS_SCHEDULE_INTERVAL` | `300`, `3600` seconds (digits; the interval at least 60) |
| `ANUBIS_SCHEDULE_SWEEP_HOURS` | `24` hours of the daily sweep, or `off` (digits, at least 1, nine at most; anything else is refused with exit 1): the browser suite's runner sets `off` |
| `ANUBIS_SCHEDULE_REPORT_URL` (with `--evidence` only) | `https://anubis.localhost:${ANUBIS_APP_PORT:-8491}`; the CLI's rule (`ReportUrl.parse`): https, a DNS name with a dot (no address), an optional port, no credentials, path, query or fragment |
| `ANUBIS_STORE_PROJECT` | `anubis` |

`baseline` checks the settings' shape like every subcommand, but reads no file and no setting but the two project names matter to it.

`up` refuses, before any compose call: root (the container runs as your uid:gid, to read two `0600` files; the CLI refuses a secret that
group or others can read, and so does the script), a project equal to the store's, a relative or missing, empty or group/other-readable
key or token (their content is never read or shown by the script), a report URL (`--evidence`) the CLI would refuse (checked before any
docker call; the value is never shown), a missing store container or Toadie network, and **no running container on Toadie's network
that answers to the host of `ANUBIS_SCHEDULE_TOADIE_URL`** (its name, or an alias on that network: a compose service name is one): without
one the name would go to whatever else the DNS answers. The compose file's variables are all set by the script, so the file cannot be
started by hand by mistake.

**The fuse**, in both directions (`check_fuse`, before any docker call):

1. Only the project `anubis-schedule` may use Toadie's real network (`toadie_default`), the store's real one (`anubis_default`), the real
   store project (`anubis`) or the real key and token files. Any other project is refused when **either** network setting names one of
   the two real networks (the Toadie network, or `<store project>_default`, so a store project `toadie` or `anubis` is caught too), or
   when either file slot (key or token) is a real file: compared by resolved path **and by device and inode** (`-ef`), so a symlink or a
   hard link does not hide it, and a real file in the other slot does not either (the key as the "token" would go to GitHub). So a
   throwaway can never report to the user's Toadie or write the real history, and needs files of its own, a dummy token included.
2. The real key file (by the same comparison) goes only with the real Toadie network, `http://toadie-app:8081` and the store project
   `anubis`, for **any** project, `anubis-schedule` too. `ANUBIS_SCHEDULE_ALLOW_CUSTOM=1` lifts this second rule only (a deliberate
   use of the real key somewhere else, say Toadie on another network); it never lifts the first.

## Checking a repo by hand (`scripts/check.sh`)

`scripts/check.sh <pack|check> <path|https URL>` runs `anubis try <id> --repo <…>` in a **one-off container** of the runner's image, so a
sibling repo can check itself with nothing of Anubis on the host (`~/Sources/anubis/scripts/check.sh docs.v2 .` from the sibling's
checkout). Its stdout and exit code are `try`'s (0 PASS, 1 FAIL, 2 usage, 3 ERROR); the script's own refusals (a bad id, an unsupported
target, no docker) are 2 and an image that does not build is 3. Nothing is stored or reported.

- **The image** is the Dockerfile's `runner` stage built directly (`docker build --target runner --tag anubis-check-runner:latest`, with
  the three build arguments `schedule.sh` passes, so the labels stay), not through the compose file: that file needs ten settings and
  two files for a runner this container is not, and the tag is the script's own, so a branch's CLI never lands in the hourly runner's
  `anubis-schedule` image. Build output goes to stderr; the layer cache makes a second run quick. Remove it with `docker image rm
  anubis-check-runner:latest`; nothing else is left (`--rm`, no volume, no file on the host).
- **The container** runs as the host user (`--user uid:gid`, as the runner: the mounted checkout and token are theirs), a read-only root,
  `/tmp` a 256 MB tmpfs (a URL's shallow snapshot lands in `ANUBIS_WORKSPACE=/tmp/workspace`; the family's eight repos took 52 MB; its
  pages count against the memory, beside the JVM's half), no file over 1 GiB (the runner's `fsize`), no capability, no new privilege, 1 GB, 256 processes, the runner's DNS bounds, and **the default network only**: GitHub's API and the
  registries the checks reach, but no store, no Toadie network, no Toadie key.
- **A path** (a directory inside a git work tree; its top level is used) is mounted read-only at `/repos/<name>` and the check reads the
  **committed HEAD** (`GitWorkspace`: a repo with a `.git` is read in place at `HEAD`, uncommitted changes are not seen), so commit first.
  The checks that read the CI from GitHub (coverage, flake-rate, test-times) need the repo's GitHub address (`GitHubRepo.of`), which a path does not give: use
  its https URL for them. A linked worktree or a submodule (its `.git` is a file pointing outside the mount) is refused: check its main
  checkout or its URL.
- **An https URL** is shallow-fetched like the runner does (the pushed default branch), CI-based checks included; the container has no
  git credentials, so only what git can read without them.
- **The GitHub token** is the file `ANUBIS_GITHUB_TOKEN_FILE`, else `~/.config/anubis/github.token`, mounted read-only at
  `/run/secrets/github.token` when it exists (never read, printed or copied by the script); one its group or others can read is refused
  (exit 2, `chmod 600 it`), as the CLI would refuse it. Without it a note on stderr says GitHub-based
  checks run unauthenticated (60 requests an hour) and may not measure. `CheckScriptTest` runs the script over a stub `docker`.

## A throwaway check

**The nightly e2e does this check automatically** (`e2e/README.md` "The runner", `e2e/tests/runner.spec.ts`): a stub Toadie
(`e2e/stub-toadie/`), a network, two 0600 files and the runner's project `anubis-runner-e2e` on the suite's own store, all removed again;
it proves the loop's first run, the networks, the mounted files' modes, a real `anubis run --due` reported to the stub and kept in the
store, and the report app showing it. It sets `ANUBIS_SCHEDULE_SWEEP_HOURS=off` (checked and forwarded by `scripts/schedule.sh` to the loop's `ANUBIS_SWEEP_HOURS`), because the daily sweep reads
GitHub. What a stub cannot give it: a repo the runner can read (a due repo is an https address and the runner's git is https-only and
hermetic), so its one due result is an `ERROR`. The recipe below is for a look by hand, from the repo root:

A live check of the runner uses names of its own for everything, a stand-in for Toadie and dummy files, and removes all of it
afterwards. It never uses `anubis-schedule`, `toadie_default`, `anubis_default`, the real key, the real token or the real store, and it
starts no app. The recipe, from the repo root:

```
# 1. dummy 0600 files in a 0700 directory under build/ (ignored by git): the CLI refuses a secret others can read
mkdir -p -m 700 build/runner-check
for f in toadie.key github.token; do printf 'dummy' > build/runner-check/$f; chmod 600 build/runner-check/$f; done
# 2. the stand-in for Toadie: a node container (the image of the Dockerfile's web stage) on a network of its own, answering the name
#    toadie-stub; 6.8 with no work due, anything else with an empty result list
docker network create anubis-check-toadie
docker run -d --name anubis-check-stub --network anubis-check-toadie --network-alias toadie-stub \
  "$(sed -n 's/^FROM \(node[^ ]*\) .*/\1/p' Dockerfile | head -1)" node -e \
  'require("http").createServer((q,r)=>{r.setHeader("content-type","application/json");r.end(q.url.includes("/due")?"{\"items\":[]}":"{\"results\":[]}")}).listen(8081)'
# 3. the settings: a project, a store project and a port of their own, the stub's network and name, the dummy files, short times
export ANUBIS_STORE_PROJECT=anubis-check ANUBIS_STORE_PORT=25443
export ANUBIS_SCHEDULE_PROJECT=anubis-check-schedule ANUBIS_SCHEDULE_TOADIE_NETWORK=anubis-check-toadie
export ANUBIS_SCHEDULE_TOADIE_URL=http://toadie-stub:8081 ANUBIS_SCHEDULE_FIRST_DELAY=20 ANUBIS_SCHEDULE_INTERVAL=180
export ANUBIS_SCHEDULE_TOADIE_KEY_FILE=$PWD/build/runner-check/toadie.key ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE=$PWD/build/runner-check/github.token
# the daily sweep would fetch the eight repos of targets.yaml from GitHub: off, as a prefix of `up` alone (never an export)
scripts/store.sh up && ANUBIS_SCHEDULE_SWEEP_HOURS=off scripts/schedule.sh up && scripts/schedule.sh status
scripts/schedule.sh run-now --no-report-to-toadie
```

Clean up, all of it, and list what is left: `scripts/schedule.sh down` (the runner, its image, its workspace volume),
`docker rm -f anubis-check-stub`, `docker network rm anubis-check-toadie`, `scripts/store.sh down` and `docker volume rm
anubis-check_store-data`, `rm -rf build/runner-check`; never `docker system prune`.

## What bounds the path to Toadie

Plain http carries the report key in clear to whatever answers the name `toadie-app`, so the path is bounded in layers, none of which
trusts the LAN (the sibling Hammurabi takes the same route; the boundary is the user's machine and its Docker networks):

1. **Docker's own DNS** answers a container's name or alias on a network the runner is on before anything is asked outside; only a name it
   does not know is forwarded to the host's resolvers.
2. **`dns_search: .`** leaves the runner **no search list**, so a name is never retried as `<name>.<a domain of the host's network>`, which
   a resolver outside could answer. Measured on 2026-12-08 on a throwaway network against the LAN's resolver: with `search box` a lookup
   of the single label `fritz` was answered as `fritz.box`, **whatever `ndots` was (0, 1 or 5)**; with `dns_search: .` it was not
   answered; a container's alias resolved in every case.
3. **`ndots:0` does not stop that retry** (the measurement above): it only makes the name be tried as typed first. It stays, pinned by
   `ComposeScheduleTest`, for that order: should a search list ever appear (an edited compose file, another engine's default), Docker's
   own answer for a container comes before any suffix. This engine (OrbStack) writes `ndots:0` by itself; a stock Docker Engine does not.
4. **The client's DNS** (`PrivateNetworkDns`, in `KtorToadie` for a plain-http URL only; https is held by its certificate): a name
   other than `localhost` keeps only addresses of a private network (IPv4 10/8, 172.16/12, 192.168/16; IPv6 `fc00::/7`) and is refused,
   with the reason, when none is left. A network of a Docker address pool outside these ranges is refused too.
5. **`up`** refuses when no running container on Toadie's network answers to the host at that moment.

What stays open: a host of the LAN with a private address that answers the bare name while Toadie's container is down, until the next
`up`. It is accepted for the machine's own Docker networks; the user's Toadie-side network that holds only Toadie's app and the runner
would close it (BACKLOG.md).

## Things to know

- **`run-now` and Ctrl-C.** `run-now` runs the loop's `once` through `docker compose exec`; Ctrl-C stops the client, **not the run**,
  which goes on in the container and holds the lock, so the next `run-now` ends with 75 (skipped) until it ends (`status` shows the
  log). Stopping the container (`docker stop`, `down`) ends a run cleanly.
- **A store started before 0.20.0** has no `anubis-store` alias on its network: run `scripts/store.sh up` again (it recreates the
  container with the alias; the data volume stays) before the first `scripts/schedule.sh up`.
- **Plain http to a single-label name.** The CLI takes a plain-http Toadie URL only from the environment, only for one single-label
  host (`toadie-app`); the bound on where that name may lead is the section above.
- **The workspace volume** (`anubis-schedule_workspace`) holds the shallow snapshots of the repos a run reads; `down` removes it, and the
  next run fetches again. **It is marked as Anubis's own (0.28.0):** the file `.anubis-workspace` in its root. The sweep that deletes snapshots and fetch
  directories unused for 24 hours (and any other deletion of an entry of the root) runs only while the root holds that file, so a wrong `ANUBIS_WORKSPACE`
  (a home directory, a project) can never have its files deleted. A root that is **new or empty** is marked by the first fetch. A workspace made **before the
  marker** (the real volume was) is recognised **once**, by its layout: every entry must be something Anubis itself writes, a directory `<name>-<12 hex>`
  that holds only directories `<commit>-<8 hex>.git` (or nothing), or a directory `fetch.<digits>` that is empty or holds only a bare repository's files
  (what `git init --bare` and `git fetch` leave: `HEAD`, `config`, `objects`, `refs`, `FETCH_HEAD`, `shallow`, …); then the marker is written and the root is Anubis's from then on. **Any
  other root is refused and left exactly as it is** (nothing is written to it or deleted from it): that repo's snapshot fails as an `ERROR` that names the
  path and the marker (`the workspace … is not marked as Anubis's own and holds …`); to use such a directory deliberately, create the file yourself. A
  marker that is a link or a directory is no marker. A local repo (`--repo <path>`) never touches the root. The sweep also checks the marker again at its start.
- **The largest file a run may write** is 1 GiB (`ulimits: fsize` in the compose file, bytes; `ulimit -f` shows 512- or 1024-byte blocks): a fetch of a repo that is not
  what it says cannot fill the volume with one file. Sized on 2026-12-09: the largest file in the real workspace was 10.7 MiB (216 files, 52 MB), so 4 times
  it is 43 MiB and the floor of 1 GiB decides. A write over it is that repo's `ERROR`.
- **A sweep by hand.** `run-now` is always `--due` and never sweeps (`once` knows no sweep); nothing of the runner's runs `--all` on demand. The sweep is
  the loop's, kept at most daily by `--since-last`; the plain `anubis run --all` (no flag) always sweeps, wherever the CLI runs.
- **The tests** (`ScheduleScriptTest`, `ComposeScheduleTest`, `DueLoopTest`, `PrivateNetworkDnsTest`) never start a container: the first runs
  the script against a stub `docker`, the second reads the compose file, the third runs the loop with real bash and a stub launcher, the
  fourth gives the client's DNS a resolver of its own.
