### A pack's next version and its adoption (M5-4)

The runbook for a pack's life after `incubating`: making it available, having an ADR adopt it, and moving an adopted pack to its
next version. Anubis holds the pack, Hammurabi the ADR and Toadie the key; Anubis's session edits only Anubis. Every step on
Hammurabi or Toadie is asked of their sessions through the user, or made by the user (CLAUDE.md, "Working with the other
agents"). No key travels in a message, and none changes here: only the check ids a key is bound to.

**When a new version is needed** (DESIGN.md §5.3): a change that can turn a `PASS` into a `FAIL`, or the reverse, with the repo
unchanged, such as a new check, a bar, or a rule a check applies (`tests.v1`'s layer rule). Once a pack is `available`, that
change is material and ships as the next version. `anubis validate --since <the last release tag>` (CI runs it) refuses a changed check set, threshold or
`appliesTo` in a released pack that is not incubating, and a released pack that was removed (deprecate it instead); a change
inside a check's code is for the review and `GoldensTest` to catch. A check's bug fix or a message's wording keeps the version. If the fix moves
a pinned verdict in `GoldensTest`, the user accepts that in the pull request. The pack's changelog says which kind each change is.

#### 1. In Anubis: the new version, incubating

1. `anubis new pack <name>.v<N+1>`: the skeleton, `incubating`, starting from the newest version; it never overwrites.
2. Make the change. Run `anubis validate`, then `anubis try <id> --repo <url> --packs packs` on the family's repos (read-only,
   with a throwaway `ANUBIS_WORKSPACE`). A changed check needs `./gradlew :core:updateGoldens` and a review of its diff.
3. Release it. The daily sweep then measures it beside the old version; the hourly `--due` skips it, and no ADR can adopt it.
4. The user confirms the bars (DESIGN.md §12, "Confirmed by the user"). Then, in one release: `status: available`, a changelog
   line `the user confirmed the bars (<date>); available (non-material)`, and what the pack decides about every fixture repo,
   pinned by hand in `GoldensTest.releasedVerdicts` (never regenerated). If `e2e/tests/runner.spec.ts` lists the packs polled
   (`PACKS_POLLED`), the new id goes there too.

#### 2. In Hammurabi: the ADR (through the user)

- **A first adoption:** a new ADR, mode `AUTOMATED`, `checkId` = the pack id, the scope, `freshnessDays` 8 to 10 (more than the
  known pairs' 7 days, DESIGN.md §10.1), the bar in prose, and links to `/packs/<id>` in the report app and the manifest at its
  release tag. The draft for the first five: `ops/adr-requests/M5-1-adopt-five-packs.md`.
- **A new version of an adopted pack:** an ADR that supersedes the old one on the same scope, or an amendment of the old one's
  *Applies to* (in force: the Approver and a reason). Two versions of one pack never share a scope.

#### 3. In Toadie: the report key's check ids (the user, ADMIN)

Bind first, then activate. Add the new id to the `anubis-runner` client's check ids (`PUT /api/v1/integration-clients/{id}/check-ids`
or Integration clients in the UI) before the ADR is activated. Remove the old id only once the old rule has closed: a key not
bound to an id it still has records for leaves them `STALE`. Until a pack is bound, every hourly run logs
`toadie: <id>: skipped, the report key is not bound to it`, which is a note and not an `ERROR` (`scripts/schedule.sh status`).

#### 4. Back in Anubis: check it, then retire the old id

1. **Check:** the next hourly run polls the new id (every pack that is not `incubating` is polled). `schedule.sh status` no longer
   shows `not bound` for it. The catalogue page `/packs/<id>` lists the ADR under "adopted by" once 6.8 has listed a record.
   Hammurabi's Conformance panel shows a verdict per repo.
2. **The old pairs go by themselves when the old rule closed:** a known pair is forgotten when 6.9 answers `RULE_NOT_ACTIVE`. A pair whose
   rule no longer uses the old id at all (the same ADR moved to the new id) gets `MODE_MISMATCH` (T-CR-13) and is tried weekly until the old id
   is unbound in Toadie ("3. In Toadie" above; DESIGN.md §7.2).
3. **Deprecate the old version** once no ADR in force names it: `status: deprecated` and a non-material changelog line, in a
   release. A deprecated pack is still polled and runnable, but leaves the daily sweep, and `GoldensTest` keeps its pins.
   A version that no ADR ever adopted (`docs.v1` and `docs.v2` beside `docs.v3`) can be deprecated as soon as its successor is adopted.

**The first uses:** `buildtime.v0` → `buildtime.v1` under ADR-0017, and the first adoption of `deps.v1`, `conventions.v1`,
`docs.v3` and `tests.v2` (M5-1; `tests.v2` in `tests.v1`'s place).
