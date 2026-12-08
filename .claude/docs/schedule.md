# The hourly runner: running it

The hourly `anubis run --due` (DESIGN.md §4.2, M1-2b) is **one container**, the `anubis-runner` service of `ops/schedule/compose.yaml`
(compose project `anubis-schedule`). Everything is started by `scripts/schedule.sh`; the compose file is never run by hand. **Nothing of
Anubis runs on the host and nothing of its making is kept there** (no launchd agent, no log, no password or key file of its own): the
only host files are the user's own `~/.config/anubis/toadie-report.key` and `github.token`, mounted read-only into the container.
Starting it starts real reports to the user's Toadie, so only with the user's OK.

## What runs when

The image is the Dockerfile's `runner` stage (the `:cli` distribution, git, and the loop `ops/schedule/anubis-due` as PID 1; `app.md`
"What the container is"). The loop waits `ANUBIS_DUE_FIRST_DELAY` seconds after the container starts (300), then runs `anubis run --due`
every `ANUBIS_DUE_INTERVAL` seconds (3600). It prints a header and the exit code of every run to stdout: **Docker's json-file log is the
only log** (three files of 10 MB), read with `scripts/schedule.sh status`. A run takes the lock `/tmp/anubis-due.lock`, so a second one
(`run-now` during a scheduled run) is skipped, exit 75; a run is stopped after 3000 s (TERM, KILL 30 s later, exit 124) and the loop goes
on. A stopped container (`docker stop`, a restart of the engine) ends a run in progress, releases the lock and logs `stopped`.

| Exit code of a run (`=== exit N`) | Meaning |
|---|---|
| 0 | every result passed (or nothing was due) |
| 1 | at least one result is `FAIL` |
| 3 | no `FAIL`, at least one `ERROR`: something could not be measured, or the store did not answer (`anubis: store: <why>`) |
| 75 | skipped: another run holds the lock |
| 124 | the run took longer than 3000 s and was stopped |

A run that needs the store when none answers is an `ERROR`, but Toadie still gets its rows (DESIGN.md §10.2). The runner reaches the store
as `anubis-store:5432` (the alias of `ops/postgres/compose.yaml`; the store's password is the family's fixed local one, built into the
CLI) and Toadie as `http://toadie-app:8081`, plain http inside the host's Docker networks: the runner joins the store's network
(`anubis_default`) and Toadie's (`toadie_default`), both **external**, and publishes no port.

## The commands

```
scripts/schedule.sh up [--evidence]   build the image, (re)create the runner, wait until it runs
scripts/schedule.sh status            state, CLI version, evidence setting, the last 40 log lines, the two files present or missing
scripts/schedule.sh run-now [ARGS…]   one run now inside the runner: anubis run --due ARGS…; the exit code is the run's
scripts/schedule.sh down              remove the runner, its image and the workspace volume
```

`up` needs the store (`scripts/store.sh up`) and Toadie's stack up. It **always recreates** the runner, so run it again after a replaced
key or token file (a file bind sees the new file only then), a changed setting, `--evidence` given or dropped, or a re-created Toadie or
store stack (the runner holds the old network until then; a runner that cannot restart says so in `docker ps`). `--evidence` puts
`ANUBIS_REPORT_URL` (`https://anubis.localhost:8091`, the app's port) in the runner's environment, so the rows reported to Toadie carry
links to the report app (`app.md` "Evidence links"); the setting lives in the container, so it is given at every `up`. `status` says
whether it is on. `run-now --no-store --no-report-to-toadie` is the dry run (the key, the network and the token are used; nothing is
kept or reported). `down` removes only this project's runner, image and workspace volume; the store, its data, the report app and
Toadie are never touched.

## Settings

All environment variables of the script; none is remembered.

| Variable | Default |
|---|---|
| `ANUBIS_SCHEDULE_PROJECT` | `anubis-schedule` |
| `ANUBIS_SCHEDULE_TOADIE_NETWORK` | `toadie_default` |
| `ANUBIS_SCHEDULE_TOADIE_URL` | `http://toadie-app:8081` |
| `ANUBIS_SCHEDULE_TOADIE_KEY_FILE` | `~/.config/anubis/toadie-report.key` (absolute) |
| `ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE` | `~/.config/anubis/github.token` (absolute) |
| `ANUBIS_SCHEDULE_FIRST_DELAY`, `ANUBIS_SCHEDULE_INTERVAL` | `300`, `3600` seconds (digits; the interval at least 60) |
| `ANUBIS_SCHEDULE_REPORT_URL` (with `--evidence` only) | `https://anubis.localhost:${ANUBIS_APP_PORT:-8091}` (must be https) |
| `ANUBIS_STORE_PROJECT` | `anubis` |

`up` refuses, before any compose call: root (the container runs as your uid:gid, to read two `0600` files; the CLI refuses a secret that
group or others can read, and so does the script), a project equal to the store's, a relative or missing, empty or group/other-readable
key or token (their content is never read or shown by the script), and a missing store container or Toadie network. The compose file's
variables are all set by the script, so the file cannot be started by hand by mistake.

**The fuse.** Only the project `anubis-schedule` may use Toadie's real network (`toadie_default`), the real key file
(`~/.config/anubis/toadie-report.key`, symlinks resolved) or the real store project (`anubis`); a project of any other name is refused
all three, so a throwaway can never report to the user's Toadie or write the real history.

## A throwaway check

A live check of the runner uses names of its own for everything, a stand-in for Toadie, and dummy files, and removes all of it
afterwards. It never uses `anubis-schedule`, `toadie_default`, the real key or the real store:

```
export ANUBIS_STORE_PROJECT=anubis-check ANUBIS_STORE_PORT=25443 ANUBIS_APP_PROJECT=anubis-check-app ANUBIS_APP_PORT=28093
export ANUBIS_SCHEDULE_PROJECT=anubis-check-schedule ANUBIS_SCHEDULE_TOADIE_NETWORK=anubis-check-toadie
export ANUBIS_SCHEDULE_TOADIE_URL=http://toadie-stub:8081 ANUBIS_SCHEDULE_FIRST_DELAY=20 ANUBIS_SCHEDULE_INTERVAL=180
export ANUBIS_SCHEDULE_TOADIE_KEY_FILE=/tmp/anubis-check/toadie.key ANUBIS_SCHEDULE_GITHUB_TOKEN_FILE=/tmp/anubis-check/github.token
```

(two dummy `0600` files in a `0700` directory; a Docker network `anubis-check-toadie` and a stub container with the network alias
`toadie-stub` that answers 6.8 and 6.9; `scripts/store.sh up`, `scripts/app.sh up`, `scripts/schedule.sh up --evidence`). Clean up with
`scripts/schedule.sh down`, `scripts/app.sh down` and `docker volume rm anubis-check-app_tls`, removing the stub, its network, the
store's `down` and `docker volume rm anubis-check_store-data`, and the stack's images; never `docker system prune`.

## Things to know

- **Plain http to a single-label name.** The CLI takes a plain-http Toadie URL only from the environment, only for one single-label host
  (`toadie-app`). The compose file sets `dns_search: .` and `ndots:0` so the name goes to Docker's own DNS as typed; when Toadie's
  container is absent that resolver could, on a hostile LAN, answer the name, and the report key would go to the answerer. That is the
  route the sibling Hammurabi takes; the boundary is the user's machine and its Docker networks.
- **The workspace volume** (`anubis-schedule_workspace`) holds the shallow snapshots of the repos a run reads; `down` removes it, and the
  next run fetches again.
- **The tests** (`ScheduleScriptTest`, `ComposeScheduleTest`, `DueLoopTest`) never start a container: the first runs the script against a
  stub `docker`, the second reads the compose file, the third runs the loop with real bash and a stub launcher.
