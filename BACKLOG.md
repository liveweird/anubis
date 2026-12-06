# Backlog

Tags: `[next]`, `[todo]`, `[new]`, `[parked]`, `[blocked]`. An item an agent adds is `[new]`; only the user promotes it. A done
item is removed. The full work-item list with dependencies and acceptance is `DESIGN.md` §13; this file tracks what is open.

## M1 Walking skeleton

- [new] **M1-2** Toadie and Hammurabi prerequisites on the running stacks (conformance is ON at `:8081` since 2026-12-06;
  still open: the eight entities, the `rules` and `report` keys, Hammurabi's `TOADIE_ENABLED`). Each needs the user's OK (Q13).
- [new] **M1-2a** The launchd agents (weekly sweep, hourly `--due` poll) and a read-only GitHub token on the Mac.
- [new] **M1-3** The core model (C1–C8) and the CLI `run` with local output only.
- [new] **M1-3a** The manifest schemas, `anubis validate` and `anubis try`.
- [new] **M1-4** `buildtime.v0`: per-job medians of successful runs against each repo's own `budgets.json` (Q12 decides the
  repos without one).
- [new] **M1-5** The Toadie client (6.8, 6.9) behind an in-process fake answering from the contract fixtures.
- [new] **M1-6** The `buildtime.v0` ADR in Hammurabi, created and activated by the user.

## Open questions

- [new] **Q12** `buildtime.v0` for a repo without `budgets.json`: `FAIL`, out of scope, or `ERROR` (recommended: `FAIL`).
- [new] **Q14** Smoke tests against `toadie-sandbox` (`:18081`) before M1-2.
