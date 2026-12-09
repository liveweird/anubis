-- V5: every attempt of the runner's two commands (0.26.0, "runner health"): `anubis run --due` and `anubis run --all`, whenever the
-- history store is in use. A due run with nothing due keeps no run, and a run that fails before it keeps leaves no trace, so without
-- this the store could not tell "the runner ran an hour ago and nothing was due" from "the runner stopped three days ago". One row per
-- attempt, written by the CLI at its end with the exit code it returns; a skipped daily sweep (`--since-last`) writes one too, with
-- its note. Additive: V1 to V4 are untouched. Times are epoch milliseconds, UTC. Append-only; every insert also deletes the rows of
-- its own kind older than 90 days, in the same transaction, so the table stays the size of a quarter of attempts.
CREATE TABLE run_attempts (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind        TEXT   NOT NULL,   -- DUE or SWEEP, as runs.kind (the enum's name, no CHECK)
    started_at  BIGINT NOT NULL,
    finished_at BIGINT NOT NULL,
    exit_code   INT    NOT NULL,   -- what the command returned: 0 pass, 1 a normal FAIL verdict, 3 an ERROR (any other: an ERROR too)
    results     INT    NOT NULL,   -- how many results the run had (and kept)
    run_id      TEXT,              -- the kept run's id; NULL when no run was kept (nothing due, skipped, or the keep failed)
    note        TEXT               -- NULL, or one short line (at most 200 characters, never a secret): "nothing due", "store: ..."
);
CREATE INDEX run_attempts_kind_started ON run_attempts (kind, started_at DESC);
