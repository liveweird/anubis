-- V2: what a result was made of, so a page can show it (M3-2): the checks, the thresholds with their margins, the first findings.
-- Additive: V1's tables are untouched. A result kept by 0.15.0 has none of these rows ("kept without detail").
CREATE TABLE checks (
    result_id BIGINT NOT NULL REFERENCES results (id), check_id TEXT NOT NULL,
    duration_ms BIGINT,              -- NULL: the check does not apply (it never ran)
    error TEXT, not_applicable TEXT, -- why it could not measure / why it does not apply
    provenance_source TEXT, provenance_version TEXT,
    finding_count INTEGER NOT NULL,  -- what the check reported; `findings` keeps the first of them
    PRIMARY KEY (result_id, check_id));
CREATE TABLE thresholds (
    result_id BIGINT NOT NULL REFERENCES results (id), ordinal INTEGER NOT NULL,  -- the pack's order
    check_id TEXT NOT NULL, measurement TEXT NOT NULL,
    bound_kind TEXT NOT NULL,        -- AT_LEAST, AT_MOST, RATCHET
    bound_limit DOUBLE PRECISION,    -- NULL: a ratchet with no baseline to judge against (`reason` says if it could not be read)
    value DOUBLE PRECISION, margin DOUBLE PRECISION,
    outcome TEXT NOT NULL,           -- HOLDS, BREAKS, UNMEASURED, NOT_APPLICABLE
    reason TEXT,                     -- why not applicable, or why the baselines could not be read
    PRIMARY KEY (result_id, ordinal));
CREATE TABLE findings (
    result_id BIGINT NOT NULL, check_id TEXT NOT NULL, ordinal INTEGER NOT NULL,
    path TEXT NOT NULL, line INTEGER, severity TEXT NOT NULL, message TEXT NOT NULL,
    PRIMARY KEY (result_id, check_id, ordinal),
    FOREIGN KEY (result_id, check_id) REFERENCES checks (result_id, check_id));
CREATE INDEX results_repo_pack ON results (repo, pack, id DESC);
CREATE INDEX runs_started_at ON runs (started_at DESC);
