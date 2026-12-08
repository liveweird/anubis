-- V4: the known (rule, pack, entity) pairs (DESIGN.md §7.2, M2-8, M5-2): every record 6.8 has listed, remembered so that a `--due` run
-- may assess and report it again when Toadie has not had a result for it for a while (a fresh or waived record drops out of 6.8, and its
-- numbers would stop). Additive: V1's, V2's and V3's tables are untouched. Times are epoch milliseconds, UTC.
-- Unlike the history tables this one is mutable: a pair is inserted when 6.8 first lists it, updated each time 6.8 lists it again
-- (`repo`, `last_seen_at`; `repo` of every pair of the entity), each time Toadie gives any row-level answer for it (`last_tried_at`) and
-- each time it accepts a row (`last_reported_at`), and deleted when 6.9 answers NOT_IN_SCOPE, RULE_NOT_ACTIVE, UNKNOWN_ENTITY or
-- UNKNOWN_RULE for it.
CREATE TABLE known_pairs (
    rule             TEXT   NOT NULL,   -- the ADR key 6.8 gave: ADR-0042
    pack             TEXT   NOT NULL,   -- the pack id with its version: conventions.v1
    entity_id        BIGINT NOT NULL,   -- Toadie's id of the entity, from 6.8
    repo             TEXT   NOT NULL,   -- RepoRef.address as 6.8 last showed it (the canonical form of conformance/v1 6.2)
    first_seen_at    BIGINT NOT NULL,
    last_seen_at     BIGINT NOT NULL,   -- the last time 6.8 listed the pair
    last_tried_at    BIGINT,            -- the start of the last run Toadie answered a row for it (any status); NULL: never; what staleness is judged by
    last_reported_at BIGINT,            -- the last time Toadie accepted a row for it (stored or a duplicate); NULL: never; information only
    PRIMARY KEY (rule, pack, entity_id)
);
