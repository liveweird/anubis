# Persistence

Anubis keeps its history in **Postgres 19**, in a container of its own on loopback (DESIGN.md §10.2, Q3, M3-1): the runs a sweep
kept (`runs`, `results`, `measurements`, and the detail of each result: `checks`, `thresholds`, `findings`), the **baselines** the ratchet thresholds are judged against (`baselines`, C9), the **acceptances** that moved one against the rule (`baseline_acceptances`) and the **known pairs** the hourly runner re-assesses (`known_pairs`). The
code is `core/src/main/kotlin/store/`; it knows nothing about the command line. The stack is the family's, ported from Hammurabi
and Astrolabe with the user's OK (2026-12-07), cut down to what a batch job needs.

## The stack

- **Flyway** migrates the schema from `core/src/main/resources/db/migration/` through the Java API, on its own short JDBC
  connection (pgjdbc, used for nothing else). The migrations are the one source of truth for the schema: no `SchemaUtils`,
  anywhere. **An applied migration's bytes are immutable, comments included**: Flyway validates the stored checksums, so an edit
  makes every existing store refuse to open. `MigrationChecksumTest` pins each file's checksum; a new migration adds one line, a red
  pin means REVERT the edit (a clarification goes here), never update the value. Today: **V1** `runs`, `results`, `measurements`
  and `baselines`; **V2** `checks`, `thresholds` and `findings` (what a result was made of) and two indexes, creating only; **V3** `baseline_acceptances` (below), creating only; **V4** `known_pairs` (below), creating only; **V5** `run_attempts` (below), creating only (checksum -1431881234); **V6** three columns on it (below).
- **Exposed on R2DBC** (`exposed-core`, `exposed-r2dbc`, `r2dbc-postgresql`, `r2dbc-pool`) does every read and write. The table
  objects in `StoreTables.kt` are query-only: they describe the schema, never create it. The write side's statements live in
  `StoreStatements.kt` (the known pairs' in `PairStatements.kt`, the attempts' in `AttemptStatements.kt`), the read side's in `HistoryStatements.kt` (runs, a run, the newest run of a kind), `DetailStatements.kt` (a result, a trend) and `OverviewStatements.kt` (the overview, a pair's
  trend);
  `StoreCalls.kt` is the connection and the bounds, `PostgresStore.kt` the write side's bridge (it also migrates) and
  `PostgresHistory.kt` the read side's.
- A column that holds a Kotlin enum stores its **name**, with no `CHECK`: the enum is the whitelist. Times are epoch milliseconds,
  UTC. `runs`, `results`, `measurements`, `checks`, `thresholds`, `findings` and `baseline_acceptances` are append-only (inserted once, never updated; the only deletion is `anubis store prune`, which the user runs by hand: "Retention of old runs"); `baselines` holds the accepted value now, and `known_pairs` (V4) is the other mutable table: its rows are inserted, updated and deleted; `run_attempts` (V5) is inserted once and deleted when it is 90 days old.

## The detail of a result (V2, M3-2)

Besides its measurements, a kept result keeps what the report shows of it: a `checks` row per check that ran (its duration in
ms, its error, its provenance, and `finding_count`, how many findings it reported) and per check that does not apply (no duration,
`not_applicable` says why); a `thresholds` row per threshold, in the pack's order (`ordinal`), mapped as `anubis.run.v3` maps it
(`bound_kind`; `bound_limit` null for a ratchet with no baseline to judge against, either because it has none yet or because the
baselines could not be read, and `reason` tells the two apart; `value`, `margin`, `outcome`; `reason` is also why it does not
apply; `measurement` is the name, its check has a column); and a `findings` row for the
**first 200** findings of each check (`MAX_FINDINGS_KEPT`; `finding_count` stays the full number). A result with no `thresholds`
row was kept by 0.15.0, before V2 (every pack has a threshold): "kept without detail". A 0.15.0 CLI keeps working on a V2 store
(`migrate()` pins `ignoreMigrationPatterns("*:future")`, so the older CLI the hourly runner's image may still carry ignores the
migration it does not know; a test holds it), and keeps results without detail. V2 adds the indexes the report reads by:
`results (repo, pack, id DESC)` and `runs (started_at DESC)`.

## The last score (M3-2)

`record` also answers `Recorded.previous`: for each kept result, the score of the newest EARLIER kept result of the same (repo
address, pack id) that has one, of either run kind (`NOT_APPLICABLE` results have no score and are skipped). It is read in the
transaction that keeps the run, before anything is inserted (the `results (repo, pack, id DESC)` index serves it), and the `--due`
run is kept BEFORE Toadie is told, so the 6.9 message can say `score 82 (−3 since last)` (DESIGN.md §10.1).

## The read side (M3-2b)

`History` (`store/History.kt`, `PostgresHistory`) is what the report app reads: `schemaVersion()` (from `flyway_schema_history`,
rows with a version and `success`; `null` when the database was never migrated, or the role cannot read the table), `runs(offset,
limit)` (newest first, with the total and each run's verdict counts), `run(id)`, `result(id)` (thresholds, checks with their
findings, measurements) and `trend(id, limit)` (that repo and pack up to the result, oldest first), the overview and a pair's trend, and
`adoptions()` (M2-9b: the distinct `rule` of the known pairs per pack, sorted; needs V4). It never migrates and never
writes: every one of its transactions is **read-only** (`StoreCalls.call(readOnly = true)`, Exposed's `readOnly`, which the server
enforces; a test holds it). It shares the connection, the bounds and the one-line failures with `PostgresStore` (`StoreCalls`). A
result's `previousScore` is the very rule of the 6.9 message's delta (`lastScore` of `StoreStatements.kt`), read over the results kept
before it, for a whole page of results in one statement (`previousScores`, "The overview read").

## The overview read

The overview is the newest kept result of every (repo, pack), at most the app's 500 pairs, in repo, pack order, each with its
`previousScore`; it must cost a descent per pair, not a visit per kept result, because the store only grows (a prune is the user's, by
hand). `readOverview` (`OverviewStatements.kt`) is two steps over the existing index `results (repo, pack, id DESC)`, **no schema change, no
new index, no table of latest results**:

1. **The newest id of each pair, a loose index scan**: a recursive CTE takes the first row of the index, then for each pair the first
   row after it, `WHERE (repo, pack) > (previous repo, previous pack) ORDER BY repo, pack, id DESC LIMIT 1`, through a `LATERAL`; the outer
   `LIMIT` (the bound plus one: "truncated") stops the recursion, which is lazy. The row comparison is in the column's collation, the index's
   own and the one `ORDER BY repo, pack` uses, so a pair's newest result and the order of the pairs are the rule they were with `DISTINCT ON`,
   which `PruneStatements.kt` still uses for what it spares (a prune reads everything by design; the two must keep agreeing: a result is the
   newest of its pair when no result of the pair has a higher id). Exposed has no recursive CTE, so this one statement is raw SQL through
   `exec` with its limit bound as a parameter, the way the keep's baseline upsert is.
2. **The last scores, one statement** (`previousScores`, `HistoryStatements.kt`, used by `summaries` for the overview, a run's page and a
   result's page alike): the page's results joined to a correlated `LIMIT 1` subquery, "the newest result of the same pair with a lower id and a
   score", an index probe each, instead of one statement each. `lastScore` stays only for the keep, which asks it of a run not yet inserted;
   `OverviewReadTest` holds the two equal (every result's `previousScore` is what its run was told at its keep) and the whole overview equal to
   the old statements (`DISTINCT ON`, one probe per pair) on a randomised history with gaps, scoreless results and runs that are gone.

Measured on a Testcontainers Postgres 19, after `VACUUM ANALYZE`, `EXPLAIN (ANALYZE, BUFFERS)` (execution time, shared buffers touched):

| Kept results | Pairs | Newest ids, `DISTINCT ON` | Newest ids, loose scan | Last scores |
|---|---|---|---|---|
| 100,000 | 50 | 12.1 ms, 1,454 buffers | 0.47 ms, 168 | 0.38 ms, 50 probes in one statement |
| 200,000 | 500 | 31.0 ms, 2,588 | 4.9 ms, 1,793 | 6.9 ms, 500 probes in one statement |
| 1,000,000 | 500 | 134 ms (cold cache), 14,500 | 4.3 ms, 2,300 | 4.1 ms |

The `DISTINCT ON` scans the whole index (rows = kept results), the loose scan does one descent per pair (rows = pairs), so the first
grows with the history and the second does not. The old one-probe-per-pair read cost a round trip each: 500 probes were 68 to 103 ms of
round trips on a loopback JDBC connection against 6 to 8 ms for the one statement. No new index was needed: the planner reads the last
scores through `results_repo_pack` (or the primary key when a pair's earlier results sit just below, as in a 50-pair store).

The app connects as `anubis_report`, made by `ops/postgres/report-role.sql`: plain SQL run by the store's owner (a superuser;
`psql -v ON_ERROR_STOP=1 -1`, idempotent, password-free, no database name: it reads `current_database()`). It makes the role `NOLOGIN`
if absent (whoever runs it gives the role its login and its fixed password separately: `scripts/app.sh up` does, with `ALTER ROLE anubis_report LOGIN PASSWORD 'anubis_report'`, the literal of `ops/app/compose.yaml`; running the file again keeps both) and brings an existing
role back to the intended state each time: no superuser, `CREATEDB`, `CREATEROLE`, replication or row-security bypass, no
memberships in other roles. What the role **can** do: connect (to the store's database only), `USAGE` on `public`, `SELECT` on every table of `public` now and on
the tables the owner creates later (`ALTER DEFAULT PRIVILEGES`), and its transactions default to read-only
(`default_transaction_read_only`). What it **cannot**: any `INSERT`, `UPDATE`, `DELETE`, `TRUNCATE` or DDL, create temporary tables
(`TEMPORARY` is revoked from `PUBLIC` on the database), use a sequence (`nextval`, `setval`), execute a function the owner creates
later (new functions are not executable by `PUBLIC`), create a large object (`lo_creat`, `lo_create` and `lo_from_bytea`
are revoked from `PUBLIC`; the store's database is its own, so this takes nothing from anyone else), and, once its read-only default
is switched off, which the role may do for itself, still nothing above: the privileges are the wall, the default is a second line.
It also cannot connect to any other database of the cluster (`CONNECT` is revoked from `PUBLIC` on each of them, and from the role; the
store's database is granted to it explicitly), hold more than 8 connections (`CONNECTION LIMIT 8`: four concurrent calls, a pool of two
each), take an advisory lock (`pg_advisory_lock` and its `try`, `xact` and `shared` forms are revoked from `PUBLIC` in the store's
database; the owner, a superuser, keeps the keep lock and Flyway's), or keep a setting of its own: every run starts with `ALTER ROLE …
RESET ALL`, role-wide and `IN DATABASE` each database, before the read-only default is set. What stays open because Postgres lets every
role do it: **a role can change its own password**; that can only lock the app out, and `scripts/app.sh up` sets it back. The role's password is a committed literal like the store's (the family's way); it can read the history the store's own port already gives, so it adds no exposure (`.claude/docs/app.md`, "The boundary": this Mac and every container on its engine).
`ReportRoleTest` holds all of it, including a pre-existing role made `SUPERUSER`/`CREATEDB`/`CREATEROLE`/`REPLICATION`/`BYPASSRLS`, a
member of two roles and holding stray grants, which the file brings back with its login and password kept. The app reaches the
store by its compose service name, and the hourly runner by the alias `anubis-store` (the store's `networks.default.aliases`, because a container on two networks also meets Toadie's `postgres`): `StoreUrl.onComposeNetwork` admits one single-label host, and the CLI reads `ANUBIS_STORE_URL` with it; `StoreUrl.parse`, the CLI's, stays
loopback-only.

The server reads `History` only through `HistoryReads` (`server/`): each call runs on the IO dispatcher and **at most 4 run at once** (a
semaphore), because every `StoreCalls` call opens its own two-connection pool: a busy page queues in the app instead of using up
Postgres's connections. A `StoreException` is a `503` with fixed wording (its message names the store's address, so neither the
response nor the log carries it); `GET /api/v1/ready` tells "cannot be reached", "not migrated or not readable" and "older than this
app needs" (schema below 2) apart.

## The baseline rule

A baseline is kept under (repo address, pack id with its version, check, measurement); a new pack version starts without one. **Every kept run
moves baselines the same way, `DUE` or `SWEEP`**: since 0.23.0 the runner keeps a sweep of the targets file every day (`schedule.sh` "The daily sweep"),
so a repo's ratchets are set and advanced by it, not only by `--due` runs, and what the sweep measures first is the baseline the next run is judged
against. The
upsert in `StoreStatements.kt` makes the **database** enforce "only better": a first value inserts, and a later one replaces the
stored value only when it is strictly better the way the measurement's direction now says (`LOWER_IS_BETTER`: lower;
`HIGHER_IS_BETTER`: higher), the direction the evaluator judges by. A stored baseline whose direction differs (a check that
changed its direction in a later Anubis) is reset to the new value. Equal or worse changes nothing. It advances whatever the pack's verdict was; a ratchet that was not measured (its check
failed, or the baselines could not be read) moves nothing. A run never moves a baseline to a worse value, with no
tolerance: that is the user's decision, below.

## Re-accepting a baseline (V3, DESIGN.md Q15)

After a justified regression (a new, explained suppression raises `suppressions.count` for good) the **user** re-accepts the baseline with
`anubis baseline accept --repo URL --pack ID --check ID --measurement NAME --value N --reason TEXT`, run by `scripts/schedule.sh baseline accept ARGS…`
(`.claude/docs/schedule.md`: a one-off container, never on the host). `--value` is the value the user reviewed (a required number): it
sets the baseline to the measurement's value in the **newest kept result** of that (repo, pack), whatever its verdict, but only when that
value IS `--value` (a run kept since the review is not silently accepted), and writes `baseline_acceptances` in the same transaction: repo, pack, check,
measurement, `old_value` (null when the pair had no baseline), `new_value`, `reason`, `accepted_at` (epoch ms) and `result_id` (the
result the value came from). The baseline row gets that result's run as `run_id`, the direction the measurement had, and `accepted_at` as
`set_at`. So only an explicit acceptance moves a baseline to a worse value, and every one leaves a row.

It refuses, changing nothing: a reason that is blank or over 500 characters, or a (pack, check, measurement) the built-in pack does not
put a `ratchet: true` threshold on (usage, exit 2); no kept result for the pair, a newest result without that measurement (its check
failed or did not apply: wait for a run that measures it), a newest value other than `--value` ("the newest kept value of <check>.<measurement> is V (result R, run X), not N: review it and accept
that value"), or a newest value that is not worse than the baseline ("nothing to accept: the baseline already holds the newest value V", or
"the newest value V is not worse than the baseline B"; exit 3). It takes the keep lock (`KEEP_LOCK_KEY`) first and reads the newest result
after it, so no run moves the baseline or the newest value between its reads and its write. `anubis baseline list [--repo URL] [--pack ID]` shows the baselines and what set each: a baseline is an acceptance's while a
`baseline_acceptances` row has its value and its `accepted_at` as the baseline's `set_at` (a later run that advances it replaces both, and the
list says `run` again). The report role reads the new table like any other (default privileges, no change to `report-role.sql`); the report
app reads it (`History.acceptances`, and a ratchet's acceptance in `History.result`; `.claude/docs/app.md`, "The accepted baselines"), so it needs schema V3. The store keeps no name for who accepted: the app shows what, when and why.

## The known pairs (V4, DESIGN.md §7.2, M2-8, M5-2)

A **pair** is what a 6.9 row is due to: (`rule`, `pack`, `entity_id`), the rule (ADR key) and the entity id from 6.8 and the pack id with its
version. `known_pairs` holds every pair 6.8 has listed, with `repo` (the `RepoRef.address` 6.8 last showed it with), `first_seen_at`,
`last_seen_at` (the last 6.8 listing), `last_tried_at` (the start of the last run Toadie gave ANY row-level answer for it: accepted, a duplicate, skipped
such as `MODE_MISMATCH`, refused such as `INVALID`; null: never) and `last_reported_at` (the last time Toadie accepted a row for it, `ACCEPTED` or
`DUPLICATE`; null: never; information only, nothing reads it), epoch ms UTC. 6.8 skips a record that is fresh or waived, so without this its numbers stop and
it goes `STALE` between polls (DESIGN.md §4.2): the runner's `anubis run --due --known-older-than DAYS` (`schedule.md`) adds the known pairs of the packs it
polled that are **stale**: `last_tried_at` is null or **at least DAYS days before the run** (the cut-off itself is in, so DAYS 0 is every pair), to what it
assesses and reports. Staleness is the try, not the acceptance, so a pair Toadie skips or refuses waits its DAYS like an accepted one and is not re-run at
every hourly run.

The rules (the CLI's side is `RunCommand`, the store's `Store` and `PairStatements.kt`):
- **Remember**: every `--due` run that reaches the store upserts the pairs 6.8 returned, before it reads anything: a new pair inserts, a known one updates
  `repo` and `last_seen_at` and nothing else (`last_tried_at` and `last_reported_at` are only ever set by Toadie's answers below). **6.8's repository is a
  property of the entity**, so the repository it shows for an entity id becomes the `repo` of EVERY known pair of that entity id, listed in this run or not
  (a moved entity's other pairs do not keep the old address). The same pair is never twice in a run: a known pair already due, under whichever repository, is
  not added again.
- **Mark**: after the report, in one call (`Store.markPairs`), the pairs Toadie gave any row-level answer for get `last_tried_at` = the **run's start** (the
  clock reading the run took first): accepted, duplicate, skipped (`MODE_MISMATCH`) or refused (`INVALID`, `AMBIGUOUS_ENTITY`, an unrecognised status); the pairs
  whose row it stored (`ACCEPTED`, `DUPLICATE`) get `last_reported_at` too. A request that failed as a whole (403, 400, the network; the batches before it
  were answered and count) or a run that was not reported (`--no-report-to-toadie`, no result) marks nothing, so those pairs are stale again at the next run.
- **Forget**: a pair whose row came back **`NOT_IN_SCOPE`, `RULE_NOT_ACTIVE`, `UNKNOWN_ENTITY` or `UNKNOWN_RULE`** (6.9's row statuses that say the pair no
  longer exists: out of scope, the rule off or deleted, the entity retired) is deleted, due or known, and is not marked; 6.8 lists it again once a record of it is due (an
  entity id is stable; until then a waived record that came back is not re-assessed). Without that a retired entity would keep its pair for ever and every hourly run would end in `ERROR`. The statuses about the row, not the
  pair (`MODE_MISMATCH`, `INVALID`, `AMBIGUOUS_ENTITY`) forget nothing; to a bound key a rule that does not use the check id, or does not exist, is a
  `MODE_MISMATCH` too, never `UNKNOWN_RULE` (T-CR-13, from Toadie 2.90.0; DESIGN.md §7.2). A known pair of a pack the run did not poll, or Toadie did not answer for (unbound,
  incubating, a failed poll, not in the catalog), is left alone: not assessed, not marked, not forgotten.
- **The stale pairs** (`Store.stalePairs`) come in the order `last_tried_at` NULLS FIRST (never tried, then the longest-waiting), `repo`, `pack`, `rule`,
  `entity_id` (Postgres puts NULLs last ascending, so the query says so; the CLI tests' in-memory store orders the same). **One run adds the pairs of at most 16
  distinct repos** (`DueWork.MAX_KNOWN_REPOS`, a named constant, no flag: every repo is a snapshot and a run of its packs, and the hourly run is stopped after
  3000 s): the first 16 met in that order, any further pair of a repo already taken as well; the rest are held back for the next hour (they stay the
  longest-waiting). A pair whose repository cannot be assessed is a note and takes no slot.
- **Transactions and locks**: each store method is one transaction (single-row statements, plus one `UPDATE … WHERE entity_id = ?` per listed entity in
  `rememberPairs`, a scan of the small table), and **none takes the keep lock**: the lock exists so
  that a keep reads its previous scores after every earlier keep committed and so that an acceptance's read and write are one step, and no known-pair statement
  reads what a keep writes or the other way round. Concurrent runs are kept apart by the runner's lock file, and each statement is atomic besides; a `--due` run that
  fails to mark or forget costs only a repeated report next time. A `--no-store` run touches none of it (`--known-older-than` with `--no-store` is a usage error).
- **Trouble** (remembering, reading, marking or forgetting failing) is one `store:` note and an `ERROR`, like every store failure; the run goes on with what it has, and
  the session leaves the store alone from then on and prints no `known pairs:` counts line (the counts of a store that gave up would read as fact). A run with `--known-older-than` opens the store at every run, even when nothing is due (it reads the pairs).

The report role reads the table like any other (default privileges, no change to `report-role.sql`). **The report app reads it for one thing**
(M2-9b): `History.adoptions()`, `SELECT DISTINCT pack, rule FROM known_pairs ORDER BY pack, rule`, which is the catalogue pages' "adopted by"
(`app.md` "The catalogue pages"). That is what "adopted" means (DESIGN.md §5.5): derived from Toadie's due work as the assessor last saw it,
never declared; a pair 6.9 says is gone is forgotten and its rule leaves the page, a pack whose key is not bound has no pair and no rules.
`ReportRoleTest` reads it as the role. A store older than V4 has no table, and a store that is down cannot answer: the pack pages are still served, with `adoptedBy` null ("unknown", shown as such) until a newer `anubis` migrates it or the store is back. The rules and the packs are sorted in Kotlin (`readAdoptions`), not by the database's collation.

## The newest run of a kind (M2-8 follow-up, 0.23.0)

`Store.newestRunStart(kind)` answers when the newest kept run of a `RunKind` started (`runs.started_at`, `null` for none): a read-only call over the
existing `runs` table, no migration. `anubis run --all --since-last HOURS` asks it of `SWEEP` to make the sweep daily (`schedule.md`). The order is
served by `runs (started_at DESC)` (V2) with the kind as a filter on it: the store holds one `--due` run an hour and one sweep a day, so the newest
sweep is within the newest day's rows and an index on `(kind, started_at)` would buy nothing today (should the due runs ever be kept in the thousands
between two sweeps, a later migration creating it is the answer). A failure is the usual one-line `StoreException`, so a sweep that cannot read it does not run.

## Every attempt of the runner (V5, V6, 0.26.0)

`run_attempts` records what each `anubis run --due` and `anubis run --all` did, kept run or not, so the app can say the runner is late or keeps
failing (`app.md` "The runner's health"): `id` (identity), `kind` (`DUE` or `SWEEP`, the `RunKind` name), `started_at` and `finished_at` (epoch
ms), `exit_code` (the run's: 0 PASS, 1 FAIL, 3 ERROR), `results` (how many results the run PRODUCED, kept or not; 0 for none), `run_id` (null when
no run was kept: nothing due, a skipped sweep, a failed keep), `note` (one line of at most 200 characters, cut with an ellipsis, never between the
halves of a surrogate pair: the FIRST trouble in time, or `nothing due`, or `sweep skipped: ...`, or for an exit 3 that only a check caused
`check error: pack/check: why`, else null) and an index `(kind, started_at DESC)`. **V6** (V5 is applied on the user's store and is never edited)
adds `trouble BOOLEAN NOT NULL DEFAULT false`, set when the run had trouble whatever it exited with (a store that failed, a Toadie report that
failed or a row refused, a row or known pair that could not be assessed, a check that could not measure (an expired GitHub token must not
hide behind another pair's FAIL), a crash): a run with a FAIL result and a refused report exits 1, and
must not look like a good hour; and `sweep_hours INT NULL`, the sweep setting the attempt ran under (a sweep: its `--since-last`; a due run: the
loop's `ANUBIS_SWEEP_HOURS`, passed as `--sweep-hours N|off`, which `ops/schedule/anubis-due` adds to its due run, rather than the CLI reading the
environment itself, so the CLI stays a function of its flags; 0 is off, null is unknown, every V5 row); and `interval_seconds INT NULL`, the loop's
`ANUBIS_DUE_INTERVAL`, passed as `--interval-seconds` (a run by hand, `once`, passes both too: validated like the loop's). **An error** is `exit_code NOT IN (0, 1)
OR trouble` (`RunAttempt.isError`). **Written by the CLI at the end of a run, once** (`Store.recordAttempt`, `StoreSession.recordAttempt`, the
run's `AttemptLog`): when the store is in use (never `--no-store`, never a local `--repo` run), a run that crashed after its start included (exit 3,
"internal error: ..."; a failure to record it is added to the crash as suppressed and the crash goes on), a usage error not (nothing ran). It goes
through the SAME `Stacks` as the run, never a default one. When the store failed earlier in the run the insert is tried ONCE anyway; if that
fails too nothing more is printed and the exit code is unchanged (the run's own `store:` line already said it); an insert that fails alone prints
one `anubis: store: ...` line, and the exit code stays the run's own. **Retention:** each insert deletes that kind's rows started more than 90 days
before its own start, in the same transaction (no job). A run killed from outside (exit 124 by `timeout`) or skipped by the lock (75) writes no
row: the CLI never finished or never ran; repeated time-outs therefore show as a STALE runner, not as errors.

The report role reads it like any other table (default privileges, `report-role.sql` unchanged); `ReportRoleTest` reads it as the role and holds that
it can neither INSERT nor DELETE and cannot use the identity's sequence. **The read side** is `History.runnerAttempts()`: per kind the newest attempt,
the count of consecutive errors at the head (read over the newest 100) and the newest attempt that kept a run; and the loop's settings, the
`sweep_hours` and the `interval_seconds` of the newest DUE attempt that recorded each (so an older release's or a manual run's attempt resets nothing). A store older than V6 (no table, or
no `sweep_hours` column, found through `information_schema`) answers "none", so the app serves `UNKNOWN`, not a 503; a store that is down is the
usual 503. Until the runner's next run migrates a V5 store to V6 the app says "unknown".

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

`ops/postgres/compose.yaml` is the store's one service: `postgres:19.0-alpine` pinned by digest, loopback only, database and user
`anubis`, port **5441** (the family uses 5432-5440; the throwaway of a live check uses 15441), data in the volume `store-data`.
The password is `anubis`, a **committed literal** (`POSTGRES_PASSWORD: anubis`), the family's way: every sibling does the same,
and the CLI is built with the same literal (`PostgresStore.LOCAL_PASSWORD`; `StoreComposeTest` holds the two equal). There is no
password file and no flag, and nothing of the store is written on the host. **The boundary is the port's loopback publishing**
(`127.0.0.1:${ANUBIS_STORE_PORT:-5441}:5432`, pinned by `StoreComposeTest`): do not widen it, and know that a running container
keeps its old binding until it is recreated (`scripts/store.sh up` after a change). **The boundary is this Mac and every container on its
engine** (a container reaches the Mac's loopback through `host.docker.internal`), not only the user's own processes: any of them can read
and write the history; `docker inspect` shows the value. The container itself takes no new privilege and forks at most 256 processes
(`security_opt: no-new-privileges:true`, `pids_limit: 256`, pinned by `StoreComposeTest`) next to its 512 MB and its bounded log. The log is a json-file of at most three files of 10 MB. A volume made before 0.20.0 keeps the
password it was made with: set the new one once with `docker exec anubis-postgres-1 psql -U anubis -d anubis -c "ALTER ROLE anubis
PASSWORD 'anubis'"` (over the container's own socket, which needs no password), or the CLI's first call is refused.

A **major** Postgres bump (18 → 19 on 2026-12-08, when no store held data yet) cannot open a data volume of the old major: once
the real store holds history, a major bump is a planned step (`pg_dump` from the old container, `store.sh down`, a new volume,
restore), never a merged Dependabot PR alone. Minor and patch bumps open the same volume.

- `scripts/store.sh up`: `docker compose -p anubis -f ops/postgres/compose.yaml up -d --wait`, and nothing else: it makes no file
  and reads none (HOME stays as it was; `StoreScriptTest` holds it). `status`: `docker compose ps`. `down`: `docker compose down`
  **without `-v`**; the volume `store-data` is the history and `<project>_backups` its copies, and no subcommand removes either (to drop one
  deliberately, use docker by hand, on the user's say).
- Overrides: `ANUBIS_STORE_PROJECT` (default `anubis`) and `ANUBIS_STORE_PORT` (5441). A live check uses a throwaway: project
  `anubis-verify`, port 15441.
- `StoreScriptTest` runs the script against a stub `docker`, which records the arguments, the port and that no password variable is
  set; `StoreBackupScriptTest` does the same for `backup`, `backups`, `verify` and `restore` (above).
- A run that needs the store when none answers (not started, wrong port) is an `ERROR`: one `anubis: store: <why>` line and exit 3
  unless a result is a `FAIL`; `--no-store` is the opt-out. `--due` and `--all` with results, and a `--repo` run of a ratcheted pack,
  need it; Toadie still gets its rows.

The report app's container (`scripts/app.sh up`, `.claude/docs/app.md`) applies `ops/postgres/report-role.sql` to this store and sets the
role's login and fixed password over `docker exec -i` (on stdin: the SQL file, then the `ALTER ROLE`), so the store's container must be running first.

Never run the real store from a test, and never stop or reuse another stack's container.

## Backup and restore (0.29.0)

`scripts/store.sh` takes care of the history's copies. **Every process runs in a container and nothing is written on the host**: a one-off
container of the store's own image (the compose file's digest, read with `compose config --images`) on the store project's network
(`<project>_default`), against the alias `anubis-store`, with the family's committed password given as `PGPASSWORD`, a read-only root, no
capability and no new privilege. The dumps live in the Docker volume **`<project>_backups`** (made by the first `backup`); `down` never removes
it, nor the data volume.

- `backup`: `pg_dump -Fc` into `<project>-<UTC stamp>.dump` (written as `.partial` and renamed only when it is whole, so a failed dump never
  looks like a backup and never triggers a deletion), then it keeps the newest **`ANUBIS_STORE_BACKUPS`** dumps (14; a whole number 1 to 9999,
  anything else exits 64 before docker is called) and deletes the older ones **of that project's own name pattern only**: another project's dump, a
  `.partial`, a stray file are never listed, let alone removed. It prints the name and its size. It refuses (exit 1) when the store container is
  not running. It is the user's to run (or to schedule from outside); the runner never calls it.
- `backups`: the project's dumps, newest first: name, size, time (from the stamp). It reads only the volume: it needs neither a running store nor its network (its container runs on no network at all).
- `verify NAME`: restores the dump into a scratch database `verify_<stamp>_<pid>` on the same server, prints its Flyway version and the counts of runs
  and results, and **drops it again on every way out** (success, failure, a signal; the drop is the script's own trap, so a container that was
  killed still gets it; the name is kept only once CREATE succeeded, so a database that was already there is never dropped). It first reads the archive with `pg_restore --list`. The store's own database is never a target of `verify`: this is the safe
  way to prove a backup is good, and the one to run after a `backup` that matters.
- `restore NAME [--yes]`, **the dangerous one**: replaces the contents of the database `anubis` with the dump (`pg_restore --clean --if-exists
  --single-transaction --no-acl`: it drops every object the dump holds and recreates it from the dump, so a failure leaves the store as it was, and an object
  the dump does not hold is left as it is). **Only a dump of the store's own Flyway version is restored**: `--clean` would leave the objects a later migration
  made, and the next migrate would fail. So before it replaces anything it restores the dump into a scratch database (as `verify` does), reads the dump's
  Flyway version and refuses (exit 1, one line naming both versions and the Anubis release each belongs to, the table is `release_of` in the script, which
  `StoreBackupScriptTest` holds against the migration files) unless it equals the store's; a store with no schema yet (a fresh data volume) takes any dump, but **only when the server positively says so** (`to_regclass('public.flyway_schema_history') IS NULL` answered): a query that fails, in the dry run too, refuses the restore (exit 1) instead of being read as "fresh", so `--clean` never runs unguarded over a populated store.
  Without `--yes` it does the same check, prints what it would replace (the database, what it holds now and what the dump holds, both versions, whether the
  version check would refuse, what the restore does) and exits 64. With `--yes` it also refuses (exit 1) when **any other container is on the store's
  network**, running or restarting (the runner `anubis-schedule`, the report app `anubis-app`: both are attached to it), verifies the dump with
  `pg_restore --list` first, restores, and prints the Flyway version and the runs count. It never stops or starts a container itself. `--no-acl` leaves the
  grants out of the dump: the report role's default privileges live in the database and give the recreated tables their `SELECT`; `scripts/app.sh up`
  re-applies the role in any case.
- A NAME is refused (exit 64) unless it is exactly `<project>-<stamp>.dump` (stamp `YYYYMMDDTHHMMSSZ`): no `/`, no `..`, no other project's dump, not even one whose name only starts like this project's (`anubis-care-…` is not a dump of `anubis`); one the volume does not hold is
  refused too (exit 1).

**The recovery recipe** (the store lost or damaged; the user does each step): `scripts/schedule.sh down` and `scripts/app.sh down` (the runner and
the app hold connections and the restore refuses while they run), `scripts/store.sh backups`, `scripts/store.sh verify NAME`, `scripts/store.sh
restore NAME` (read what it says: both versions), `scripts/store.sh restore NAME --yes`, then `scripts/app.sh up` and `scripts/schedule.sh up` again.
**Into a fresh data volume**: no script makes one, on purpose. By hand and only on the user's say: `scripts/store.sh down`, `docker volume rm
<project>_store-data` (the history is gone: be sure of the dump first), `scripts/store.sh up` (it makes the empty volume and a database with no schema), then
the same `restore NAME --yes` (an empty database takes any dump version). A dump of an older version than the store is refused: restore it with the release
that wrote it (the refusal names it), or take a new backup. The backups volume survives a lost data volume: `down` removes neither.
**The dumps share the Docker VM's disk with the data volume**: a lost VM or engine loses both, so an off-VM copy is the user's choice and their path:
`docker run --rm -v <project>_backups:/b:ro -v "<a directory of yours>":/out alpine cp /b/NAME /out/` (or `docker cp` from any container that mounts the
volume); this script writes nothing on the host and never does it for you.
`StoreBackupScriptTest` holds all of it over a stub `docker` that really runs the in-container scripts over a temporary directory (retention,
listing, the refusals, the order of the calls); the live check of 0.29.0 ran a throwaway project (`anubis-care-check`, port 35441) through
`backup`, `verify`, a restore of a deliberately emptied store, retention with `ANUBIS_STORE_BACKUPS=2`, the refusal with a container on the network and the refusal of a dump of another Flyway version.

## Retention of old runs (0.29.0)

`anubis store prune --older-than DAYS [--yes]` (`StoreCommand.kt`; the store's side is `Store.retention` (`Retention.pruneRuns`) and `PruneStatements.kt`), run as
`scripts/schedule.sh store-prune ARGS…` (`schedule.md` "Pruning old runs"). **Never automatic: nothing in the runner calls it.** DAYS is at least 30
(a usage error below). It removes the `runs` whose `started_at` is **strictly older** than DAYS days with their `results` and the `measurements`,
`checks`, `thresholds` and `findings` of those results, in that FK order, in ONE transaction that takes the keep lock first (so no keep or
acceptance moves what is spared between its reads and its writes); any failure undoes all of it (`PruneStoreTest` provokes one with a trigger).

**What it keeps**, so the overview of the pairs does not change: for every (repo, pack) the run holding its **newest kept result** (the overview's cell and the
trend's newest point); the run of the newest **earlier result that has a score** (the overview's arrow "since last" is `lastScore`; without that run it
would turn into "none"); every run a **`baselines` row** names (`run_id`: the run that set the value); and the run of every result a
**`baseline_acceptances` row** names (`result_id`: its foreign key, so the acceptance and what it accepted stay). A spared run keeps ALL its results,
also those of other pairs.

**What goes, and what that costs the app**: every other run older than DAYS. A pair's **trend and history points older than DAYS disappear** (the
trend chart and the pair's list of results shorten; the sparklines too). A spared run's page can **lose the "since last" of the other pairs' results
it holds** (their earlier results are gone). And **a link to a pruned run is a 404 in the app**: Toadie's evidence links (`<base>/runs/<runId>`,
`app.md` "Evidence links") for results older than DAYS stop opening. Nothing else of what the app shows changes. A reader that is in the middle of a
page when a prune commits can see a result whose run is gone: `History` leaves such a result out (the overview, a pair's trend and a result's trend),
never an error.

**What it never touches**: `run_attempts` (its own 90-day retention, V5; an attempt may name a run that is gone, and nothing links from it), `known_pairs`
and `baselines`/`baseline_acceptances` themselves.

Without `--yes` it is a dry run, in a read-only transaction: it prints how many runs, results and findings would go, when the oldest and newest of
them started, and how many runs older than the cut-off it spared; with `--yes` it deletes and prints what it deleted ("deleted"). Each takes its own cut-off from the clock when it runs, so a dry run's counts and a later `--yes`'s can differ (a run can have crossed the line in between, or a keep can have spared one). Exit 0 either way,
3 when the store cannot be reached. Measured on the real store on 2026-12-09 (read-only): 1 run (a sweep), 40 results, 236 findings, 13 attempts,
8 baselines, an 8.7 MB database, `measurements` the largest table at 176 kB: nothing is prunable yet, a day's runs are a few hundred kB at the
very most, and the first prune is for later. **Take a `backup` before the first real `--yes`.**

## Tests

The store's tests start a throwaway Postgres through Testcontainers (`PostgresTestSupport`: one container per test JVM, the image of
the compose file by digest, checked by `StoreImagePinTest`), never `:5441`. Each test makes a scratch database and reads rows back
through bounded JDBC, never through Exposed. They need Docker: `scripts/gates.sh` points `DOCKER_HOST` at OrbStack's socket when it
is not set. Kover must hold 100% lines and branches over `store/` with no exclusion (`testing.md`).
