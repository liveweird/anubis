-- V1: the history store (DESIGN.md §10.2, M3-1) and the ratchet baselines (C9, M2-2). Times are epoch milliseconds, UTC.
-- A column holding a Kotlin enum stores its NAME, with no CHECK: the enum is the whitelist.
-- runs, results and measurements are append-only (inserted once, never updated); baselines holds the accepted value now.
CREATE TABLE runs (
    run_id         TEXT   PRIMARY KEY,
    kind           TEXT   NOT NULL,              -- RunKind: DUE, SWEEP
    anubis_version TEXT   NOT NULL,
    started_at     BIGINT NOT NULL,
    finished_at    BIGINT NOT NULL
);
CREATE TABLE results (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id     TEXT NOT NULL REFERENCES runs (run_id),
    repo       TEXT NOT NULL,                    -- RepoRef.address, the canonical form of conformance/v1 6.2
    pack       TEXT NOT NULL,                    -- the pack id with its version: conventions.v1
    verdict    TEXT NOT NULL,                    -- Verdict
    score      INTEGER,                          -- NULL: NOT_APPLICABLE
    commit_sha TEXT,                             -- NULL: the run never opened the repo
    UNIQUE (run_id, repo, pack)
);
CREATE TABLE measurements (
    result_id          BIGINT NOT NULL REFERENCES results (id),
    check_id           TEXT NOT NULL,
    name               TEXT NOT NULL,
    value              DOUBLE PRECISION NOT NULL,
    unit               TEXT NOT NULL,
    direction          TEXT NOT NULL,            -- Direction
    baseline           DOUBLE PRECISION,         -- the accepted baseline a ratchet judged this value against, if any
    provenance_source  TEXT,
    provenance_version TEXT,
    PRIMARY KEY (result_id, check_id, name)
);
CREATE TABLE baselines (
    repo        TEXT NOT NULL,
    pack        TEXT NOT NULL,
    check_id    TEXT NOT NULL,
    measurement TEXT NOT NULL,
    value       DOUBLE PRECISION NOT NULL,
    direction   TEXT NOT NULL,
    run_id      TEXT NOT NULL REFERENCES runs (run_id),   -- the run that set this value
    set_at      BIGINT NOT NULL,
    PRIMARY KEY (repo, pack, check_id, measurement)
);
