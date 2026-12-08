# E2E scenarios: versioned test-design artifacts

One markdown file per spec file: `scenarios/auth.md` describes `tests/auth.spec.ts`. These are **design artifacts, not executable
tests** (deliberately not Gherkin: no step-definition glue to rot). They exist so a test's intent is reviewable and diffable. Ported
from Hammurabi's `e2e/scenarios/README.md`.

**The same-commit rule**: a new or behaviourally changed `test()` lands with its scenario file updated in the same commit.
`npm run check:scenarios` (and the `e2e-static` CI job) enforces the parity; a spec without a scenario file is a review failure.

## Format

```md
# <Journey name, short and human>

- **Spec**: [tests/<name>.spec.ts](../tests/<name>.spec.ts)
- **Actors**: <the one account, anonymous visitors>
- **Owns** (exclusive state): <what the file may change; "nothing, read-only" when applicable>

## Scenario: <the test() title, VERBATIM>

1. <numbered prose steps: actor, action, in user terms>
   - *Expected*: <the observable consequence asserted at that step>

## Not covered here (and why)
```

Rules:

- The `## Scenario:` heading equals the `test()` title verbatim (a double-quoted string literal): that is the traceability link,
  greppable both ways. One `## Scenario` section per test in the file.
- The seeded data the scenarios read is fixed in `core/src/test/kotlin/SeedStore.kt`; a scenario names the values it expects.
- The coverage map of the app's behaviours to scenario files is in `e2e/README.md`.
