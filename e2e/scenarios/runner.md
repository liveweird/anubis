# The runner container against a stub Toadie

- **Spec**: [tests/runner.spec.ts](../tests/runner.spec.ts)
- **Actors**: the real runner container (`ops/schedule/compose.yaml`, started by `scripts/schedule.sh up`, project `anubis-runner-e2e`), a stub
  Toadie (`stub-toadie/server.mjs`, container `anubis-e2e-toadie-stub`, network `anubis-e2e-toadie`, host port 28081), the one account
- **Owns** (exclusive state): the runner and the stub, started by the spec's `beforeAll` and removed by the suite's teardown, and what the
  runner keeps in the suite's store: ONE due run (`Due`, one result, `e2e-fixture` x `conventions.v1`, an error), two known pairs and the
  runner's attempts. The spec runs in the `runner` project, after the `chromium` project (every other spec) has finished, so their seeded
  numbers (four runs, three repos' rows, "adopted by") were read before the runner changed them.

The stub answers from the contract fixtures (`core/src/test/resources/conformance-contract/v1/`, mounted read-only): 6.8 for
`conventions.v1` lists two records (ADR-9001, entity 901, and ADR-9002, entity 902) of `https://e2e-fixture.invalid/acme/e2e-fixture`, a host
no resolver answers (a runner's git speaks https only and a test reaches no GitHub, so nothing of the repo can be read: both thresholds are
unmeasured and the result is an `ERROR`); `docs.v1`, `docs.v2` and `deps.v1` are answered 403 (the key is not bound to them, which also keeps the seed's
known pairs of those two packs, whose repos are GitHub's, out of the run); the other two packs have nothing due. The key is a random
throwaway file, mode 0600, that the runner mounts read-only and the stub reads from the same file; the GitHub token is a dummy one, 0600.
The loop starts its run at once (`ANUBIS_SCHEDULE_FIRST_DELAY=0`) and the next one is an hour away; its daily sweep is off
(`ANUBIS_SCHEDULE_SWEEP_HOURS=off`, a setting `scripts/schedule.sh` checks and forwards): the seed's kept sweep is days old, so the sweep would
run, and it fetches the eight repos of `targets.yaml` from GitHub.

## Scenario: the runner container polls Toadie with the key it mounts and reports its due rows

1. Before the runner's first run, the spec asks the stub for the due list with no key.
   - *Expected*: 401 (the stub enforces the key).
2. The spec waits (up to 120 s) until the stub has received a 6.9 report.
   - *Expected*: the only call the stub turned away is that keyless one (the mounted key is the one it reads); it was polled once for each of the eight packs that
     are not incubating (`buildtime.v0`, `buildtime.v1`, `conventions.v1`, `deps.v1`, `docs.v1`, `docs.v2`, `docs.v3`, `tests.v1`; not `complexity.v1`, `deps.v2`, `buildtime.v2` or `tests.v2`),
     answered 403 for `deps.v1`, `docs.v1` and `docs.v2` and with two items for `conventions.v1`.
   - *Expected*: exactly one report, of a run id `anubis-<UTC stamp>-<6 hex>`, with two rows, `ADR-9001` and `ADR-9002` of `conventions.v1`
     by entity id 901 and 902, each an `ERROR` checked within the last ten minutes with a message that says the thresholds were not
     measured; the stub answered both `ACCEPTED`.
   - *Expected*: inside the runner container the key and the token are mode 600.

## Scenario: the loop starts its run at once and, with the sweep off, runs nothing else

1. The spec reads `scripts/schedule.sh status` (the loop's log) until the due run has ended.
   - *Expected*: the log opens with "anubis-due started: the first run in 0s, then every 3600s" and has `=== exit 3` (an `ERROR` result,
     no `FAIL`); the summary line says the last run exited 3; there is no sweep header (`--all`) and nothing stopped or refused (no
     git floor).

## Scenario: the report app shows the run the runner kept, the pairs it learned and a runner that is well

1. The account opens `/runs`.
   - *Expected*: six rows (the header and five runs, "5 runs"); the newest is a `Due` run with "1 Error". Its link opens `/runs/<the run
     id the stub saw>`, whose card `e2e-fixture/conventions.v1` says Error.
2. The account goes to the overview.
   - *Expected*: the status line reads "Runner: due run this minute · sweep off" (the loop told the attempt its sweep setting) with no
     alert (one error in a row is no pattern: three make the runner failing); the matrix has a fourth row, `e2e-fixture`, with an Error cell.
3. The account goes to Packs.
   - *Expected*: `conventions.v1` is adopted by "ADR-9001, ADR-9002", the records the runner remembered from Toadie's due list.

## Not covered here (and why)

- A readable repo: the due list names an https address, and the runner's git is hermetic (https only, no configuration, no `file://`), so
  a fixture repo cannot be read without a production seam; the checks' results over repos are the goldens' (`GoldensTest`).
- A second tick of the loop: the interval is an hour (the script's least is 60 s, and three error runs in a row would turn the runner line
  to "failing"); the loop's timing and locks are `DueLoopTest`'s.
- The sweep itself: it would fetch the eight repos of `targets.yaml` from GitHub (`DueLoopTest` holds the loop's part of it).
- A key or token that others can read: refused by `scripts/schedule.sh` before any docker call, which `ScheduleScriptTest` pins.
