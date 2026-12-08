-- V3: re-accepting a ratchet baseline after a justified regression (DESIGN.md Q15, `anubis baseline accept`). Additive: V1's and V2's
-- tables are untouched. Times are epoch milliseconds, UTC. Append-only (inserted once, never updated or deleted): the audit of who moved
-- a baseline against the rule that a kept run moves it only to a strictly better value. The baseline itself is still the row of
-- `baselines`; an acceptance writes it in the same transaction as the row below, with `set_at` = `accepted_at`.
CREATE TABLE baseline_acceptances (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    repo        TEXT NOT NULL,                   -- RepoRef.address, as in baselines
    pack        TEXT NOT NULL,                   -- the pack id with its version: conventions.v1
    check_id    TEXT NOT NULL,
    measurement TEXT NOT NULL,
    old_value   DOUBLE PRECISION,                -- the baseline before; NULL: the pair had none
    new_value   DOUBLE PRECISION NOT NULL,       -- the baseline from now on: the measurement's value in the result below
    reason      TEXT NOT NULL,                   -- why the regression is justified: at most 500 characters, never blank
    accepted_at BIGINT NOT NULL,
    result_id   BIGINT NOT NULL REFERENCES results (id)   -- the newest kept result of the pair, whose value became the baseline
);
CREATE INDEX baseline_acceptances_pair ON baseline_acceptances (repo, pack, check_id, measurement, id DESC);
