# M5-1: five ADRs that adopt Anubis's available packs (2026-12-13)

**Status: the user's decisions (2026-12-13): `complyBy` 2027-01-15 on every ADR, and a staged rollout.** Wave 1, sent to
Hammurabi's and Toadie's sessions on 2026-12-13: `deps.v1` and `conventions.v1`. Wave 2, a week after wave 1 is reporting:
`tests.v1` and `docs.v2`. Wave 3: `buildtime.v1`, superseding ADR-0017. Hammurabi writes the ADRs and Toadie binds the key, each with the user's OK (CLAUDE.md, "Working with the
other agents"); no key travels in a message. The steps for any later version bump: `.claude/docs/pack-versions.md`.

## What is asked

| Pack | ADR | Day one over the eight repos |
|---|---|---|
| `deps.v1` | new | 7 keep it; Lettuce breaks it |
| `conventions.v1` | new | 5 keep it; Adder, Astrid, Toadie break it |
| `tests.v1` | new | Toadie and Flow keep it; 5 break it; Lettuce is an `ERROR` |
| `docs.v2` | new | Covenant keeps it; 7 break it |
| `buildtime.v1` | **supersedes ADR-0017** (`buildtime.v0`) | none keeps it; Hammurabi was an `ERROR` (a GitHub timeout) |

`docs.v1` is not adopted: `docs.v2` holds all its checks and bars, and two versions of one pack never share a scope.

## The same in all five ADRs

- **Mode** `AUTOMATED`, **checkId** = the pack id (Hammurabi's *Applies to*).
- **Scope** the eight repos, as ADR-0017's: `MATCH (s:service) WHERE s.$identifier IN ['adder', 'astrid', 'astrolabe', 'covenant',
  'flow', 'hammurabi', 'lettuce', 'toadie'] RETURN s` (entities 21–28).
- **freshnessDays 8**: the hourly runner re-reports every known pair once its last attempt is 7 days old (DESIGN.md §10.1).
- **The bar in prose** is the pack's; the ADR links the pack's page in the report app, `https://anubis.localhost:8491/packs/<id>`
  (shown as a link in Hammurabi once M3-4 adds the host to `TOADIE_EVIDENCE_HOSTS`), and the manifest at the release,
  `https://github.com/liveweird/anubis/blob/v0.42.0/packs/<name>/<version>/pack.yaml`.
- **`complyBy` 2027-01-15** (the user, 2026-12-13): most repos break at least one of the five on day one, and the date gives each
  repo's session about a month to fix its own drift before it counts as non-compliant.

## The five decisions

### `deps.v1`: we keep our dependencies current

A repo's Gradle dependencies are at most 3 libyears and 2 majors behind; its npm dependencies at most 6 libyears and 5 majors; no
Dependabot pull request waits more than 30 days. Day one: Lettuce is at 5.7 libyears (Gradle) and 9.8 libyears and 7 majors
behind (npm); the other seven keep it.

### `conventions.v1`: every suppression says why

No suppression of a linter or a type checker without a comment that says why (`unjustified <= 0`), and their count never grows
past the accepted baseline (a ratchet; `anubis baseline accept` re-accepts it with a reason). Day one: Astrid has 13 suppressions
without a reason, Toadie 4, Adder 1.

### `tests.v1`: the tests guard the code, and CI is not flaky

The JVM and web code's own coverage, from the CI artifact `anubis-reports` (lines at least 90%, branches at least 75%, the
artifact at most 14 days old; only for a repo that publishes it); at most 5% of the default branch's CI runs of the last 30 days
flaky; the shape of the test pyramid measured, with no bar. Day one (2026-12-13): Toadie passes (coverage and 0% flaky),
Flow passes (2.9%), Covenant 5.6%, Astrolabe 7.8%, Hammurabi 8.5%, Adder 12.1% and Astrid 12.2% break the flake bar, and Lettuce
had too few runs to measure (an `ERROR`). Only Toadie and Hammurabi publish `anubis-reports` today; for the other six the
coverage bars are `NOT_APPLICABLE` until they do.

### `docs.v2`: the docs agents load are true and small

No reference in the docs to a file, line or heading that does not exist; the always-loaded docs (`CLAUDE.md` and its imports) at
most 36,000 bytes; the root `AGENTS.md` at most 32,768 bytes; the names the docs give that resolve to nothing never more than the
accepted baseline. Day one: 1 to 3 broken references in seven repos. Most are stale paths. A few are a generated file, such as
vitest's coverage summary under web/coverage (Hammurabi, Toadie), or a placeholder, such as an outline fixture named format-N.json
(Astrolabe); BACKLOG.md holds the question whether `docs.v2` should read them. Astrid, Lettuce
and Toadie are also over the always-loaded bar (58,126, 91,585 and 52,342 bytes), and Toadie's `AGENTS.md` is 37,367 bytes.

### `buildtime.v1`: CI stays within its own budget (supersedes ADR-0017)

The repo declares its CI budget; no job's p90 over the newest 20 successful runs goes over the alarm; a job uses at most half its
`timeout-minutes` at p90, and every job has a time-out. It replaces `buildtime.v0` (the median of 5 runs) on the same scope, so
ADR-0017 closes when this ADR is activated. Day one: Covenant, Lettuce, Toadie and Astrid declare no budget. Flow, Astrolabe and
Adder have jobs over their alarm. Six repos use more than half a time-out, up to 93.7% (Astrid).

## For the siblings: where to read what to do (0.43.0)

Each ADR's text links the pack's page, whose checks each carry a "How to comply" text, and names the check a repo can run itself.
The paragraph to ask of each sibling's session for its always-loaded docs, once its ADRs are active:

> **Anubis's packs.** Hammurabi's ADRs hold this repo to Anubis's packs (`<the packs>`); the verdicts are in Toadie (this repo's entity
> page). What each check reads and how to keep its bars: `https://anubis.localhost:8491/packs/<pack id>`, "How to comply". Before a
> push, `~/Sources/anubis/scripts/check.sh <pack id> .` checks this checkout's committed HEAD in a container (the checks that read CI
> need the repo's https URL instead of `.`).

## Toadie: the report key's check ids

The user (ADMIN), or Toadie's session with the user's OK, adds `buildtime.v1`, `conventions.v1`, `deps.v1`, `docs.v2` and
`tests.v1` to the `anubis-runner` client's check ids (`PUT /api/v1/integration-clients/{id}/check-ids`, or Integration clients in
the UI), keeping `buildtime.v0` until ADR-0017 has closed. Bind first, then activate the ADRs. The next hourly run then reports
every record that is due. Until then it logs `skipped, the report key is not bound to it` for each pack (`scripts/schedule.sh
status`). The key itself does not change and never moves.

## Where the numbers come from

The newest kept sweep, 2026-12-12 20:18 UTC (`buildtime.v1`, `conventions.v1`, `deps.v1`, `docs.v2`; the report app's
`/api/v1/overview`), and `anubis try tests.v1` on each repo, 2026-12-13 (read-only, a throwaway workspace).
