# Backlog

Tags: `[next]`, `[todo]`, `[new]`, `[parked]`, `[blocked]`. An item an agent adds is `[new]`; only the user promotes it. A done
item is removed. The full work-item list with dependencies and acceptance is `DESIGN.md` §13; this file tracks what is open.

## M1 Walking skeleton

- [new] **M1-2a** (the rest) The user's read-only GitHub token at `~/.config/anubis/github.token` (`chmod 600`), and loading
  the agent (`scripts/schedule.sh install`) with the user's OK. The weekly known-pairs sweep is M5-2 (after the store, M2-8).
- [new] **M1-3a** The manifest schemas, `anubis validate` and `anubis try`.
- [new] **M1-6** The `buildtime.v0` ADR in Hammurabi, created and activated by the user.
