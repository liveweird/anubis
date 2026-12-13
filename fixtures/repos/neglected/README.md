# neglected

A sample repo nobody looks after, for Anubis's dependency and build-time checks. Its Gradle catalog and its npm lockfile pin
versions years behind the ones the registries of Anubis's tests name as the newest, a Dependabot bump has waited 45 days, and its
CI declares no time budgets and no time-out. Its sources hold the two functions `complexity.v1` flags: `importEverything` in
`src/main/kotlin/Legacy.kt` (108 lines, 36 decision points) and `classify` in `web/src/legacy.ts` (59 lines, 56 decision points).
Its Gradle wrapper is at 7.6, its workflow pins a setup action from years ago by a SHA, uses a floating major of another and an
upload action by a SHA with no version comment, and its web package manifest asks for a TypeScript range its lockfile does not record.
Its four tests stand on their head: one unit test under three that need a database.
