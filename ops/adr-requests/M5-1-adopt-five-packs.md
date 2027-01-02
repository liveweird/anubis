# M5-1: five ADRs that adopt Anubis's available packs (2026-12-13)

**Status: the user's decisions (2026-12-13): `complyBy` 2027-01-15 on every ADR, and a staged rollout.** Wave 1, sent to
Hammurabi's and Toadie's sessions on 2026-12-13: `deps.v1` and `conventions.v1`. Wave 2, a week after wave 1 is reporting:
`tests.v1` and `docs.v3` (`docs.v3` is available since 0.50.0, 2026-12-21, and takes `docs.v2`'s place; `tests.v2`, available since 0.52.0,
2027-01-02, takes `tests.v1`'s).
**2026-12-21: `docs.v3` goes first**: ADR-0020 is active and the key is bound (both lost when Toadie was restored from its 2026-12-19 dump, back on 2027-01-02: Hammurabi re-pushed ADR-0020 from its own backup, Toadie re-bound the key). `tests.v1` is not adopted, because its flake bar mostly counts outages (below); `tests.v2`, which
counts only failures in steps that run tests (0.51.0), takes its place: the user confirmed its bars on 2027-01-02, and it is available since 0.52.0. Wave 3: `buildtime.v1`, superseding ADR-0017. Hammurabi writes the ADRs and Toadie binds the key, each with the user's OK (CLAUDE.md, "Working with the
other agents"); no key travels in a message. The steps for any later version bump: `.claude/docs/pack-versions.md`.

## What is asked

| Pack | ADR | Day one over the eight repos |
|---|---|---|
| `deps.v1` | new | 7 keep it; Lettuce breaks it |
| `conventions.v1` | new | 5 keep it; Adder, Astrid, Toadie break it |
| `tests.v2` (in `tests.v1`'s place) | new | 6 keep it (2027-01-02); Adder breaks it; Lettuce is an `ERROR` |
| `docs.v3` | new | none keeps it (2026-12-20; Covenant did until 2026-12-16) |
| `buildtime.v1` | **supersedes ADR-0017** (`buildtime.v0`) | none keeps it; Hammurabi was an `ERROR` (a GitHub timeout) |

`docs.v1` and `docs.v2` are not adopted: `docs.v3` holds their bars, and two versions of one pack never share a scope.

## The same in all five ADRs

- **Mode** `AUTOMATED`, **checkId** = the pack id (Hammurabi's *Applies to*).
- **Scope** the eight repos, as ADR-0017's: `MATCH (s:service) WHERE s.$identifier IN ['adder', 'astrid', 'astrolabe', 'covenant',
  'flow', 'hammurabi', 'lettuce', 'toadie'] RETURN s` (entities 21–28).
- **freshnessDays 8**: the hourly runner re-reports every known pair once its last attempt is 7 days old (DESIGN.md §10.1).
- **The bar in prose** is the pack's; the ADR links the pack's page in the report app, `https://anubis.localhost:8491/packs/<id>`
  (shown as a link in Hammurabi once M3-4 adds the host to `TOADIE_EVIDENCE_HOSTS`), and the manifest at the release that made the pack available,
  `https://github.com/liveweird/anubis/blob/<tag>/packs/<name>/<version>/pack.yaml` (`v0.43.0` for the packs available then;
  `v0.50.0` for `docs.v3`; `v0.52.0` for `tests.v2`).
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

### `tests.v2` (in `tests.v1`'s place): the tests guard the code, and CI is not flaky

`tests.v2` is `tests.v1` with a truer flake rate: only a run in which a step that runs tests failed counts, a job cut by its time-out
is a failure, and more than 40 re-runs are no `ERROR` (DESIGN.md M2-5b). What `tests.v1` asks, and its numbers:
the JVM and web code's own coverage, from the CI artifact `anubis-reports` (lines at least 90%, branches at least 75%, the
artifact at most 14 days old; only for a repo that publishes it); at most 5% of the default branch's CI runs of the last 30 days
flaky; the shape of the test pyramid measured, with no bar. Day one (2026-12-13): Toadie passes (coverage and 0% flaky),
Flow passes (2.9%), Covenant 5.6%, Astrolabe 7.8%, Hammurabi 8.5%, Adder 12.1% and Astrid 12.2% break the flake bar, and Lettuce
had too few runs to measure (an `ERROR`). Only Toadie and Hammurabi publish `anubis-reports` today; for the other six the
coverage bars are `NOT_APPLICABLE` until they do.

On 2026-12-20: Toadie 2.4% and Astrid 5.0% keep the flake bar; Covenant 7.5%, Hammurabi 7.7%, Flow 8.6%, Astrolabe 12.2% and Adder
14.8% break it; Lettuce has 8 runs in 30 days and a rate needs 20. The coverage bars hold in both repos that publish. Of the 45 flaky
runs, 34 passed on a re-run, so the step that failed is known: at least 21 of them failed only at an image build, a download or a scan
(the Gradle plugin portal's outages, for one). Adopted as it is, the pack would mostly hold repos to somebody else's uptime.

`tests.v2` counts only the runs in which a step that runs tests failed. On 2026-12-21: Adder 4.7%, Astrolabe 3.3%, Hammurabi 2.9%,
Covenant 2.5%, Astrid, Flow and Toadie 0%, all within the same bar of 5%; Lettuce still has too few runs to measure. On 2027-01-02:
Adder 18.2% (8 of 44 runs) breaks it; Covenant 4.4%, Astrolabe 4.0%, Flow 2.9%, Hammurabi 1.1%, Astrid and Toadie 0% keep it; Lettuce
has 7 runs. The user confirmed the bars that day: `tests.v2` is the pack to adopt, at `v0.52.0`.

### `docs.v3`: the docs agents load are true and small

No reference in the docs to a file, line or heading that does not exist, where a file under a directory the repo's own `.gitignore`
ignores (and holds nothing of in git) and a file name with the number placeholder N that a real file fits are not counted; the
always-loaded docs at most 36,000 bytes; the root `AGENTS.md` at most 32,768 bytes; the names that resolve to nothing never more than
the baseline, which each repo's first run of docs.v3 set (the sweep of 2026-12-14). On 2026-12-20: 1 to 3 broken references in each of the
eight repos, all real (the list below); Astrid has 4 broken heading links; Astrid and Lettuce are over the always-loaded bar (58,193 and
91,585 bytes; Toadie, at 52,342 on 2026-12-14, is now at 22,702), and Toadie's `AGENTS.md` is 37,630 bytes. Hammurabi (35,976), Flow
(35,953) and Astrolabe (35,929) are within 71 bytes of the 36,000 bar.

### `buildtime.v1`: CI stays within its own budget (supersedes ADR-0017)

The repo declares its CI budget; no job's p90 over the newest 20 successful runs goes over the alarm; a job uses at most half its
`timeout-minutes` at p90, and every job has a time-out. It replaces `buildtime.v0` (the median of 5 runs) on the same scope, so
ADR-0017 closes when this ADR is activated. Day one: Covenant, Lettuce, Toadie and Astrid declare no budget. Flow, Astrolabe and
Adder have jobs over their alarm. Six repos use more than half a time-out, up to 93.7% (Astrid).

## The eleven references to fix (docs.v3, 2026-12-21)

They are broken under `docs.v2` as well, so none waits for `docs.v3`. Each doc is the sibling's own file (written `~/Sources/<repo>/path`, which Anubis
does not read); what it names is in words.

| Repo | Doc and line | It names | What to do |
|---|---|---|---|
| adder | `~/Sources/adder/.claude/docs/audit-status.md` line 94 | the server's Gradle file with the lines 228 to 620; the file has 318 lines | update the line range |
| astrid | `~/Sources/astrid/api-guidelines/API-GUIDELINES.md` line 435 | a reports doc that Astrid does not have (Flow does) | write it with its repo, or drop it |
| astrid | `~/Sources/astrid/docs/knowledge/flow-reuse-manifest.md` line 138 | Flow's OpenAPI conformance test | write it with its repo |
| astrid | `~/Sources/astrid/docs/knowledge/vocabulary-library-plan.md` line 42 | Lettuce's list toolbar component | write it with its repo |
| astrolabe | `~/Sources/astrolabe/.claude/docs/web-internals.md` line 123 | the API check script, which lives under the web directory | write the path from the root |
| covenant | `~/Sources/covenant/web/CLAUDE.md` line 147 | a favicon under the web app's public directory, which is not in the repo (since 2026-12-16) | add the file, or drop the mention |
| flow | `~/Sources/flow/.claude/docs/build-times.md` line 701 | a compose cache file, deleted in commit 965d631a | drop the code span or the mention |
| flow | `~/Sources/flow/.claude/docs/build-times.md` line 1198 | Lettuce's end-to-end sessions file | write it with its repo |
| lettuce | `~/Sources/lettuce/.claude/docs/performance.md` line 169 | the performance session file, which lives under the e2e directory | write the path from the root |
| lettuce | `~/Sources/lettuce/web/README.md` line 41 | an API client file that does not exist under the web source | fix or drop |
| toadie | `~/Sources/toadie/.claude/docs/persistence.md` line 889 | Lettuce's migrations doc | write it with its repo |

Fixed since: Hammurabi's audit status doc (hammurabi#88, 2026-12-21). No longer counted under docs.v3, nothing to do: Hammurabi's ci doc (line 33) and Toadie's testing doc (line 273) name vitest's coverage
summary, which the web `.gitignore` ignores; Astrolabe's outlines doc (line 24) names the outline fixture pattern, and a fitting file is there.

## For the siblings: where to read what to do (0.43.0)

Each ADR's text links the pack's page, whose checks each carry a "How to comply" text, and names the check a repo can run itself.
The paragraph to ask of each sibling's session for its always-loaded docs, once its ADRs are active:

> **Anubis's packs.** Hammurabi's ADRs hold this repo to Anubis's packs (`<the packs>`); the verdicts are in Toadie (this repo's entity
> page). What each check reads and how to keep its bars: `https://anubis.localhost:8491/packs/<pack id>`, "How to comply". Before a
> push, `~/Sources/anubis/scripts/check.sh <pack id> .` checks this checkout's committed HEAD in a container (the checks that read CI
> need the repo's https URL instead of `.`).

## Toadie: the report key's check ids

The user (ADMIN), or Toadie's session with the user's OK, adds `buildtime.v1`, `conventions.v1`, `deps.v1`, `docs.v3` and
`tests.v2` to the `anubis-runner` client's check ids (`PUT /api/v1/integration-clients/{id}/check-ids`, or Integration clients in
the UI), keeping `buildtime.v0` until ADR-0017 has closed (a bound `docs.v2` may stay: with no ADR it has no due work). Bind first, then activate the ADRs. The next hourly run then reports
every record that is due. Until then it logs `skipped, the report key is not bound to it` for each pack (`scripts/schedule.sh
status`). The key itself does not change and never moves.

## Where the numbers come from

The newest kept sweep, 2026-12-12 20:18 UTC (`buildtime.v1`, `conventions.v1`, `deps.v1`, `docs.v2`; the report app's
`/api/v1/overview`), and `anubis try tests.v1` on each repo, 2026-12-13 (read-only, a throwaway workspace). The docs.v3 numbers are
`scripts/check.sh docs.v3` on each repo's HEAD, 2026-12-14 (adder a96bc26, astrid 05d6468, astrolabe 768baa1e, covenant b6095cb, flow fb4395ac,
hammurabi c11f39b4, lettuce 98788884, toadie 2409b90d). The `tests.v2` numbers of 2026-12-21 and 2027-01-02 are the daily sweeps' (the store;
the report app's trend for `tests.v2`).
