### What Anubis reads

- `gradle/libs.versions.toml` at the repo root: every library and plugin that has a version.
- `settings-gradle.lockfile`, when it is there: every `group:artifact:version=configuration` line, which is how a version catalog imported in `settings.gradle.kts` is locked.
- Maven Central, for the newest version of each dependency and the release dates of yours and the newest. A plugin is looked up as `<id>:<id>.gradle.plugin`.

### How to keep each measurement within its bar

The gap of a dependency is the time between the release of the version you use and the release of the newest one of its kind. `libyears` sums them, `majors_behind` counts the dependencies a major version behind, and `outdated` counts those behind at all.

- Bump the oldest and the major-behind dependencies in the catalog (the findings list the ten largest gaps, with file and line). Dependabot with a `gradle` ecosystem keeps this routine.
- Write the catalog in the forms the reader understands: `key = "1.2"` in `[versions]`, `group:artifact:1.2` or an inline table with `module` (or `group` and `name`) and `version` or `version.ref` in `[libraries]`, and `id` with `version` or `version.ref` in `[plugins]`, one entry per line. An entry without a version is left out.
- A dependency Anubis cannot place counts in `unresolved`: a version it cannot order, a module Maven Central does not have, or a release it has no date for.

### When it cannot measure

An ERROR: the repo has no `gradle/libs.versions.toml`; the catalog or the lockfile has a line the reader refuses (a `[bundles]` table or any table other than `versions`, `libraries` and `plugins`, a multi-line value, an escape, a rich version, an unknown key, a `version.ref` that is not in `[versions]`; the message names the line: remove the `[bundles]` or other table the reader refuses, or rewrite the line in a form it reads); or Maven Central does not answer.
