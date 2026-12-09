# The overview and a pair's trend page

- **Spec**: [tests/overview.spec.ts](../tests/overview.spec.ts)
- **Actors**: the one account, signed in through the API (`login`)
- **Owns** (exclusive state): nothing, read-only. The newest seeded run, `e2e-run-4` (2026-12-04 10:00 UTC, a partial due run), keeps
  ONE result, `widgets/docs.v1` (score 25, down from 50); the other three pairs' latest results are run 3's (finished
  2026-12-03T10:00:09.250Z; run 4's finish is 2026-12-04T10:00:09.250Z): `odd name/tests.v1` Pass, 100, up from 75;
  `odd name/conv.v1` Fail, 50, no change; `widgets/api.v1` Not applicable, no score (`core/src/test/kotlin/SeedStore.kt`). The seed
  also records the runner's attempts (V5) against the clock of the run, so the runner line is always well.

## Scenario: the overview shows the latest result of every repo and pack, whichever run kept it

1. The account opens `/`.
   - *Expected*: the heading is "Overview"; the table "Latest results by repo and pack" has the column headers Repo, api.v1, conv.v1,
     docs.v1, tests.v1, and two repo rows, `odd name` then `widgets`, each row header carrying the repo's address.
   - *Expected*: `odd name` x `tests.v1` is Pass, "Score 100", the arrow "+25 since last", its `time` at 2026-12-03T10:00:09.250Z;
     `odd name` x `conv.v1` is Fail, "Score 50", the arrow "no change since last", the same time.
   - *Expected*: `widgets` x `docs.v1` is Fail, "Score 25", the arrow "−25 since last", its `time` at 2026-12-04T10:00:09.250Z (the
     newest run); `widgets` x `api.v1` is Not applicable, "No score", no arrow, its `time` at 2026-12-03T10:00:09.250Z.
   - *Expected*: the four pairs nobody kept (`odd name` x `api.v1` and `docs.v1`, `widgets` x `conv.v1` and `tests.v1`) are a dash read
     as "No kept result", with no link and no `time`.

## Scenario: the overview says the runner is well, in one line above the matrix

1. The account opens `/`.
   - *Expected*: a status line reads "Runner: due run N minutes ago · sweep N hours ago (4 results)" (the ages move with the clock, the unit with the wait) (the seed records its attempts
     against the clock: a due run 35 minutes ago, a sweep attempt 30 minutes ago, the sweep that kept `e2e-run-2` 3 hours ago), it sits
     above the matrix, and there is no alert on the page.

## Scenario: an overview cell opens its result's card in the run that kept it

1. The account follows the `widgets` x `docs.v1` score link.
   - *Expected*: the address is `/runs/e2e-run-4#widgets/docs.v1`, the heading is "Run e2e-run-4" and the `widgets/docs.v1` card is open
     with "Score 25" and "−25 since last".
2. They go back to the overview through the navigation and follow the `odd name` x `tests.v1` score link.
   - *Expected*: the address is `/runs/e2e-run-3#odd name/tests.v1` (the space percent-encoded or not), the heading is "Run e2e-run-3"
     (the run that kept it, not the newest), the `odd name/tests.v1` card is open with "Score 100" and "+25 since last", and the
     `widgets/docs.v1` card is closed.

## Scenario: a pair's trend page charts its scores and lists its results newest first

1. The account follows the `widgets` x `docs.v1` Trend link.
   - *Expected*: the address is `/trend?repo=https%3A%2F%2Fgithub.com%2Facme%2Fwidgets&pack=docs.v1`; the heading is "widgets · docs.v1"
     with the repo's address under it.
   - *Expected*: a chart named "widgets · docs.v1: Trend of 4 values: first 100, last 25, lowest 25, highest 100" is visible and
     holds a drawn `svg`.
   - *Expected*: the table "Kept results of widgets, docs.v1" lists four results, newest first: 2026-12-04 Fail 25, 2026-12-03 Fail
     50, 2026-12-02 Fail 75, 2026-12-01 Pass 100, each with the commit `1f0c2a9`; the total reads "4 results".
2. They follow the 2026-12-03 row's date.
   - *Expected*: the address is `/runs/e2e-run-3#widgets/docs.v1` and the card reads "Score 50".
3. They return to the overview and follow the `odd name` x `tests.v1` Trend link (the address has a space).
   - *Expected*: the heading is "odd name · tests.v1" with the address `https://github.com/acme/odd name` under it, the chart reads "Trend
     of 3 values: first 50, last 100, lowest 50, highest 100", the table has three rows (the newest 2026-12-03 Pass, the oldest
     2026-12-01) and the total reads "3 results".

## Scenario: a ratchet pair's trend page lists the baselines a person re-accepted, and a pair with none lists no section

1. The account follows the `odd name` x `conv.v1` Trend link.
   - *Expected*: the heading is "odd name · conv.v1" and a level-2 heading "Accepted baselines" shows.
   - *Expected*: the table "Accepted baselines of odd name, conv.v1" has the columns Accepted, Measurement, Baseline and Reason and one
     row (the seed's one `baseline_acceptances` row, made after the four runs): 2026-12-05 09:30 UTC, "suppressions · count", "8 → 10" and
     "two new suppressions in src/D.kt and src/E.kt, each with its comment".
2. They return to the overview and follow the `widgets` x `docs.v1` Trend link.
   - *Expected*: the heading is "widgets · docs.v1" and there is no "Accepted baselines" heading: nobody re-accepted a baseline of that pair.

## Scenario: the navigation moves between the overview and the runs

1. The account opens `/`.
   - *Expected*: the navigation's Overview link is the current page and Runs is not.
2. They follow Runs.
   - *Expected*: the address is `/runs`, the heading is "Runs", and Runs is the current page, Overview not.
3. They follow Overview, then a pair's Trend link.
   - *Expected*: the overview heading shows at `/` with Overview current; on the trend page ("widgets · docs.v1") Overview is still the
     current link and Runs is not.

## Not covered here (and why)

- **A late or failing runner, an unknown one, the line while it loads or when its read fails**: pinned by `RunnerLine.test.tsx` and the
  server's `RunnerRoutesTest` (the seed has one healthy runner, and its ages move with the clock).
- **An empty store, a truncated overview, a pair with no kept result (404), a page past the end, the store being down**: pinned by
  `Overview.test.tsx`, `Trend.test.tsx` and the server's `OverviewRoutesTest`; the seed is four runs of four pairs.
- **The accepted baseline's note in a run report's card** ("Baseline accepted 4 days ago (2026-12-05 09:30 UTC) · 5 → 8" under a ratchet's reason): a card shows it
  only for a run kept after the acceptance, and the seed's acceptance comes after its four runs; pinned by `RunReport.test.tsx`,
  `AcceptanceNote.test.tsx` and the server's `RunRoutesTest`, and the rule (before the result, still the baseline it was judged
  against) by `PostgresHistoryTest`.
- **The relative age's wording**: it depends on the clock; the cell's `time[datetime]` is asserted instead, the phrase by
  `utils/report.test.ts`.
