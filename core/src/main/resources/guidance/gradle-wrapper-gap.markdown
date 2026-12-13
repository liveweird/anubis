### What Anubis reads

- `gradle/wrapper/gradle-wrapper.properties` at the repo root, as text: the `distributionUrl` and the Gradle version in it (`.../gradle-9.9.3-bin.zip` or `-all.zip`). The URL is never fetched.
- The releases of `gradle/gradle` on GitHub (the newest 100, pre-releases left out) for the newest release and the release dates.

### How to keep each measurement within its bar

The gap is the time between the release of your Gradle version and the release of the newest one. `libyears` is that gap in years, `majors_behind` is 1 when a new major is out, and `outdated` is 1 when you are behind at all.

- Update the wrapper: `./gradlew wrapper --gradle-version <version>`, then commit `gradle/wrapper/gradle-wrapper.properties`, the wrapper jar and the scripts it rewrites.
- Name a released version. A version GitHub has no release for (a milestone or a snapshot, for example) cannot be placed, and that is an error, not a pass.

### When it cannot measure

An ERROR when the repo has no `gradle/wrapper/gradle-wrapper.properties`; when it has no `distributionUrl`, or sets it twice (Java properties take the last one, so Anubis refuses the file rather than read another wrapper); when the URL names no Gradle version in the form `gradle-<version>-bin.zip` or `-all.zip`, or one that cannot be ordered; when GitHub has no release for that version; or when GitHub does not answer.
