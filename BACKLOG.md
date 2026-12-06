# Backlog

Tags: `[next]`, `[todo]`, `[new]`, `[parked]`, `[blocked]`. An item an agent adds is `[new]`; only the user promotes it. A done
item is removed. The full work-item list with dependencies and acceptance is `DESIGN.md` §13; this file tracks what is open.

## M1 Walking skeleton

- [new] **M1 accept** Hammurabi's ADR-0017 Conformance panel shows the eight verdicts with their `message` (2 COMPLIANT,
  6 NON_COMPLIANT after the first report, 2026-12-06), checked by the user. The evidence link waits for the published report
  (Q5, M3-2).

## Next

- [new] **A-CR-1 in Anubis** Send `NOT_APPLICABLE` for a pack that applies to none of a repo's thresholds: copy the amended
  contract file and fixtures (Hammurabi 1.9.3) verbatim, then switch `ToadieReport`. Blocked until Toadie confirms 2.52.0 is
  released and `:8081` rebuilt (`ops/contract-requests/A-CR-1-not-applicable.md`).
- [new] **The schedule off macOS** A systemd timer around `ops/launchd/anubis-due` for a Linux host (today launchd only).
- [new] **Version catalogs for M2-3** `deps.v1` needs the versions in `gradle/libs.versions.toml`, and Anubis has no TOML parser:
  read the few keys by hand, or ask for a dependency.
- [new] **git on the schedule's PATH** `scripts/schedule.sh install` should check for git once a file-reading pack ships.
- [new] **Private repos** are not supported by the workspace: the GitHub token is never handed to git.
