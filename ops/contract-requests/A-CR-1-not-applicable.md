# A-CR-1: a `NOT_APPLICABLE` verdict for runner results (`conformance/v1`, 6.9 and 5.4)

**From:** Anubis (a conformance runner, `report` key). **Status:** approved by the user for Hammurabi as a **v1** change request
(2026-12-06); Hammurabi implements it first (1.9.3) and commits the amended CONTRACT.md and fixtures, which Toadie copies
byte for byte. Approved by the user for Toadie too (2026-12-06): Toadie implements it in 2.52.0 (a migration for a
decisive-results index and a wider `verdict` column, the seventh status, the /api/v1 and MCP enums, the SPA). **Anubis sends
`NOT_APPLICABLE` only after Toadie confirms 2.52.0 is released and `:8081` is rebuilt.**
**Shipped** (2026-12-07): Hammurabi 1.9.3 (`:8090`), Toadie 2.52.0 (`:8081`), Anubis 0.9.0 sends it.
**Affects:** Toadie (stores and derives), Hammurabi (shows and bounds). Anubis only sends it once both sides have shipped.

## What

1. **6.9 bounds:** `verdict` may be `PASS`, `FAIL`, `ERROR` or **`NOT_APPLICABLE`** on a runner's result row. Manual attestations
   (6.10) stay `PASS | FAIL`: a person who finds a rule irrelevant to an asset asks for a waiver or an override, as today.
2. **5.4 status derivation, AUTOMATED branch:** a new current status **`NOT_APPLICABLE`**:
   ```
   latest.verdict == ERROR                       → UNKNOWN
   latest.checkedAt + freshnessDays < now        → STALE
   PASS                                          → COMPLIANT
   FAIL                                          → grace ? ADOPTING : NON_COMPLIANT
   NOT_APPLICABLE                                → NOT_APPLICABLE          (new)
   ```
   It goes stale like any other result, so the record is re-checked once `freshnessDays` pass (the repo may have changed, for
   example gained a web UI). The rule reads "ignoring ERROR results when an older PASS/FAIL/NOT_APPLICABLE exists", and the
   current statuses become seven. Grace does not apply: during `complyBy` a `NOT_APPLICABLE` result stays `NOT_APPLICABLE`,
   never `ADOPTING`.
3. **6.6 / 6.7:** `byStatus` holds all seven keys; 6.7's `status` filter accepts `NOT_APPLICABLE`; `latest.verdict` may be
   `NOT_APPLICABLE`; `freshUntil` is the newest PASS/FAIL/NOT_APPLICABLE `checkedAt` + `freshnessDays` (otherwise such a row
   would show no `freshUntil` and still go stale); the order of 6.7 is pinned as `NON_COMPLIANT`, `STALE`, `UNKNOWN`,
   `ADOPTING`, `EXEMPT`, `NOT_APPLICABLE`, `COMPLIANT`. 6.8 does not return a fresh `NOT_APPLICABLE` record (it is neither
   `UNKNOWN`, `STALE` nor `ADOPTING`).
4. **Fixtures (6.11):** `results-request.json` and `records-page.json` stay verbatim copies of the 6.9 and 6.7 code blocks.
   Two new derived fixtures, described in 6.11 like `records-page-exempt.json`: `results-request-not-applicable.json` (verdict
   `NOT_APPLICABLE`, no `evidenceUrl`, a `message`, answered by `results-response.json`) and
   `records-page-not-applicable.json`. `summary.json` gains `"NOT_APPLICABLE": 0`, so its counts still add up to `total` (140).

## Why

The ADR's scope (a Toadie query) says which assets a rule covers; the runner's pack may still not apply to one of them: a
`tests.v1` threshold on web coverage for a repo with no web module, an API pack for a CLI with no OpenAPI spec. Anubis detects
that from the repository (DESIGN.md §7, tier 0: "listed in the report; never silently") and must tell Toadie something:

- **`PASS`** would show the asset `COMPLIANT` with a decision it was never measured against.
- **`ERROR`** shows `UNKNOWN`, and 6.8 returns the record on every poll, so the runner re-assesses it each hour for nothing.
- **Nothing** (Anubis's behaviour until this lands) also leaves it `UNKNOWN` and due.

Narrowing the scope remains the clean fix when a whole class of assets is out; the new status makes the gap visible until then,
and covers the asset that falls out of applicability later.

## Impact

- **Toadie:** the verdict enum of stored results, the 5.4 function, the 6.6/6.7 status set, the SPA's status badge and filter,
  the fixtures and the contract file.
- **Hammurabi:** the bounding of 6.6/6.7 answers (today a `NOT_APPLICABLE` row makes the whole 6.7 page a `503`, and the 6.6
  summary silently drops the unknown key, so `byStatus` would no longer add up to `total`), the Conformance panel's counts,
  badge, filter and Stale legend, the fixtures and the contract file. The weekly conformance report counts only
  `NON_COMPLIANT` and `STALE`, so it needs no change (`NOT_APPLICABLE` is not owed).
- **Toadie's findings (2026-12-06):** waivers still win (5.4 checks `EXEMPT` first); a fresh `NOT_APPLICABLE` is not a
  `$violations` count, a stale one reads `STALE` and counts (intended: the runner re-assesses `STALE` records hourly); 5.4
  names the set once, "decisive results = PASS, FAIL or NOT_APPLICABLE".
- **Anubis:** sends `NOT_APPLICABLE` for a pack none of whose thresholds applies, with the reason in `message`.
- **Compatibility and order:** adding a status to answers Hammurabi bounds strictly is breaking for an older Hammurabi, so the
  order is Hammurabi first (accepts the seventh status), then Toadie (stores, derives, serves it), then Anubis (sends it).
  Settled as a v1 change request (Hammurabi's session, with the user, 2026-12-06).
- **Alternative considered:** map `NOT_APPLICABLE` to the existing `EXEMPT`. Cheaper (no new status), but `EXEMPT` means a
  waiver someone approved, with an end date; a detection with no approver and no end date would blur that.
