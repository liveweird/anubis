# The runs and the run report

- **Spec**: [tests/run-report.spec.ts](../tests/run-report.spec.ts)
- **Actors**: the one account, signed in through the API (`login`), and in the last scenario an anonymous visitor who signs in through
  the form
- **Owns** (exclusive state): nothing, read-only. The store holds four runs, `e2e-run-1` to `e2e-run-4`, a day apart from
  2026-12-01 10:00 UTC (`core/src/test/kotlin/SeedStore.kt`). The first three keep four results each: `widgets/docs.v1` (score 100,
  75, 50), `widgets/api.v1` (no score), `odd name/tests.v1` (50, 75, 100) and `odd name/conv.v1` (a ratchet on the suppression count
  9, 8, 10; score 50 three times; 3, 1 and 2 findings). The fourth is a partial due run: it keeps only `widgets/docs.v1` (score 25,
  Fail). The report scenarios read `e2e-run-3`, the newest run that holds all four.

## Scenario: the runs list shows the seeded runs, newest first

1. The account opens the runs.
   - *Expected*: four rows, started 2026-12-04, 2026-12-03, 2026-12-02 and 2026-12-01 (10:00 UTC), in that order; the kinds Due and
     Sweep (the third row); the newest row, the partial run, says "1 Fail" and no Pass; the second row says "1 Pass", "2 Fail" and
     "1 Not applicable"; the total reads "4 runs".
2. They follow the newest row's link.
   - *Expected*: the address is `/runs/e2e-run-4` and the heading reads "Run e2e-run-4".

## Scenario: a run's report has a card per result with its verdict, score and delta

1. The account opens `/runs/e2e-run-3`.
   - *Expected*: four cards, each named `<repo name>/<pack>`.
   - *Expected*: `widgets/docs.v1` is Fail, "Score 50", "−25 since last" (the falling score; the minus is U+2212) and carries its
     short commit; `odd name/tests.v1` is Pass, "Score 100", "+25 since last"; `odd name/conv.v1` says "no change since last".
   - *Expected*: `widgets/api.v1` is Not applicable with "No score" and no change line.

## Scenario: opening a card shows its thresholds with their margins and a three-point sparkline

1. The account opens the `widgets/docs.v1` card.
   - *Expected*: its button is expanded and the thresholds table shows `docs · coverage_pct` "at least" 80, value 70, margin −10,
     Breaks; `docs · link_pct` margin 3, Holds; `docs · broken_links` "at most", margin −3.
   - *Expected*: the measurements table shows coverage 70 pct, "−15 (worse)" since the previous point, and a sparkline named "Trend
     of 3 values: first 92, last 70, lowest 70, highest 92" with its line drawn.

## Scenario: a ratchet card shows its baseline, its change and its findings

1. The account opens the `odd name/conv.v1` card.
   - *Expected*: the ratchet threshold has limit 8 (the baseline the second run moved from 9), value 10, margin −2, Breaks.
   - *Expected*: the count measurement is 10 with "+2 (worse)" and a three-point sparkline (9, 8, 10); the check lists "2 of 2 kept"
     findings, the first at `src/D.kt:8`.

## Scenario: a deep link opened signed out lands on its card, opened and in view, after signing in

1. In a window too short to show the third card, an anonymous visitor opens `/runs/e2e-run-3#odd name/tests.v1` (the name has a
   space, so the address carries it percent-encoded).
   - *Expected*: they are on `/login` with the sign-in form.
2. They sign in through the form.
   - *Expected*: the address is the run's with the same fragment; the `odd name/tests.v1` card is open (its detail region shown), in the
     viewport, with its button focused; the page scrolled; the `widgets/docs.v1` card is still closed.

## Not covered here (and why)

- **Paging past 20 runs, empty and schema-older states, the store being down**: pinned by `Runs.test.tsx`, `RunReport.test.tsx` and the
  server's route tests; the seed is four runs.
- **Results kept without detail (0.15.0 shape)**: pinned by `PostgresHistoryTest` and the web page tests.
