# Persistence

Anubis keeps its history in **Postgres 18**, in a container of its own on loopback (DESIGN.md §10.2, Q3, M3-1): the runs a sweep
kept (`runs`, `results`, `measurements`) and the **baselines** the ratchet thresholds are judged against (`baselines`, C9). The
code is `core/src/main/kotlin/store/`; it knows nothing about the command line. The stack is the family's, ported from Hammurabi
and Astrolabe with the user's OK (2026-12-07), cut down to what a batch job needs.

## The stack

- **Flyway** migrates the schema from `core/src/main/resources/db/migration/` through the Java API, on its own short JDBC
  connection (pgjdbc, used for nothing else). The migrations are the one source of truth for the schema: no `SchemaUtils`,
  anywhere. **An applied migration's bytes are immutable, comments included**: Flyway validates the stored checksums, so an edit
  makes every existing store refuse to open. `MigrationChecksumTest` pins each file's checksum; a new migration adds one line, a red
  pin means REVERT the edit (a clarification goes here), never update the value. Today: **V1** `runs`, `results`, `measurements`
  and `baselines`.
- **Exposed on R2DBC** (`exposed-core`, `exposed-r2dbc`, `r2dbc-postgresql`, `r2dbc-pool`) does every read and write. The table
  objects in `StoreTables.kt` are query-only: they describe the schema, never create it. Statements live in `StoreStatements.kt`;
  `PostgresStore.kt` is the connection, the bounds and the bridge.
- A column that holds a Kotlin enum stores its **name**, with no `CHECK`: the enum is the whitelist. Times are epoch milliseconds,
  UTC. `runs`, `results` and `measurements` are append-only (inserted once, never updated); `baselines` holds the accepted value now.

## The baseline rule

A baseline is kept under (repo address, pack id with its version, check, measurement); a new pack version starts without one. The
upsert in `StoreStatements.kt` makes the **database** enforce "only better": a first value inserts, and a later one replaces the
stored value only when it is strictly better the way the measurement's direction now says (`LOWER_IS_BETTER`: lower;
`HIGHER_IS_BETTER`: higher), the direction the evaluator judges by. A stored baseline whose direction differs (a check that
changed its direction in a later Anubis) is reset to the new value. Equal or worse changes nothing. It advances whatever the pack's verdict was; a ratchet that was not measured (its check
failed, or the baselines could not be read) moves nothing. How a baseline is re-accepted after a justified regression is open (DESIGN.md Q15).

## Calls and bounds

`Store` is synchronous. The first call migrates the schema; nothing connects before it, and `baselines` with no keys never
connects. Each call opens a pool of two connections for itself and disposes it at its end (a run makes one or two calls).

| Bound | Default | What it caps |
|---|---|---|
| connect | 5 s | the TCP connect, the login, a pooled connection (pgjdbc: `connectTimeout`, `loginTimeout`) |
| statement | 30 s | one statement: the server cancels it (Exposed's query timeout; pgjdbc: `socketTimeout`) |
| call | 60 s | the whole call, because the R2DBC driver has no read time-out of its own |

The call bound runs on a thread: the coroutine is `runBlocking` on a worker of a cached pool of daemon threads
(`engine/daemonThreads`, shared with the check runtime), and the caller waits with `Future.get`. A timed-out call is cancelled and
abandoned on its daemon thread, which never holds the process open; a timed-out **write** is in doubt, and its message says the run
may have been kept. Every failure is a `StoreException` with one line: `the store at <url> could not <what>: <the innermost
cause>`. The password is in no message, and a store URL carries no credentials (`StoreUrl` refuses them).

Not ported from Hammurabi, deliberately: the three connection decorators (a long-lived server's leaks; a batch job's pool lives
one call), the prepared-statement cache bound, the multi-row insert batching, and connect retries (a run is not a service: one
failed attempt is a `store:` note and the next hourly run tries again).

## Running the store

`ops/postgres/compose.yaml` is the store's one service: `postgres:18.7-alpine` pinned by digest, loopback only, database and user
`anubis`, port **5441** (the family uses 5432-5440; the throwaway of a live check uses 15441), data in the volume `store-data`.
The password is `ANUBIS_STORE_PASSWORD`, which `scripts/store.sh` sets from `~/.config/anubis/store.password` (0600).

- `scripts/store.sh up`: makes the password file when it is absent (`umask 077`, `openssl rand -hex 24`, never printed), then
  `docker compose -p anubis -f ops/postgres/compose.yaml up -d --wait`. A second `up` leaves the file alone. The password reaches
  compose only through the environment, never a command line.
- `status`: `docker compose ps`, and whether the password file exists. `down`: `docker compose down` **without `-v`**; the volume
  `store-data` is the history, and no subcommand removes it (to drop it deliberately, use docker by hand, on the user's say).
- Overrides: `ANUBIS_STORE_PROJECT` (default `anubis`), `ANUBIS_STORE_PORT` (5441), `ANUBIS_STORE_PASSWORD_FILE`. A live check uses a
  throwaway: project `anubis-verify`, port 15441, its own password file.
- The password is bound to the volume: Postgres reads `POSTGRES_PASSWORD` only when it first creates the data directory, so a
  password file deleted while the volume lives is lost for good (`up` would make a new one the old data does not accept).
- `scripts/schedule.sh install` warns when the file is missing (runs are not kept). `StoreScriptTest` runs the script against a stub
  `docker`, which records the arguments and only the length of the password variable.

Never run the real store from a test, and never stop or reuse another stack's container.

## Tests

The store's tests start a throwaway Postgres through Testcontainers (`PostgresTestSupport`: one container per test JVM, the image of
the compose file by digest, checked by `StoreImagePinTest`), never `:5441`. Each test makes a scratch database and reads rows back
through bounded JDBC, never through Exposed. They need Docker: `scripts/gates.sh` points `DOCKER_HOST` at OrbStack's socket when it
is not set. Kover must hold 100% lines and branches over `store/` with no exclusion (`testing.md`).
