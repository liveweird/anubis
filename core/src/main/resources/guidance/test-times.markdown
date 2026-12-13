### What Anubis reads

The JUnit XML of the artifact `anubis-reports` that the repo's own CI uploads: every `TEST-*.xml` in the zip, in any directory, as Gradle writes them (`build/test-results/test/TEST-<class>.xml`), summed. Only successful runs on the default branch that a push triggered are read, and the newest artifact that holds a `TEST-*.xml` among the newest three is used. Nothing is built or run, and only JVM tests are read.

### How to keep each measurement within its bar

- Upload the test results with `actions/upload-artifact` as part of the artifact named `anubis-reports` (the `coverage` check explains the step), from the runs on the default branch.
- Every suite and test needs a `name` and a `time` in plain seconds. A suite or test without them, a `time` with a sign, an exponent or a separator, or XML with a DOCTYPE is refused.
- `slowest_test_s` is the slowest test and `tests_over_10s` counts the tests strictly over 10 seconds. The findings name the slowest tests and classes: speed them up or split them. `classes_total_s` is the sum of the classes' times, not the wall-clock time of the run, and a job's time-out stays with `ci-job-times`.
- `artifact_age_days` is the age of the artifact used; push to the default branch regularly and set `retention-days` so the artifact does not expire.

### When it cannot measure

When none of the newest artifacts holds a `TEST-*.xml`, or the files hold no test, the times are not measured: they are left out, never 0, and a finding says so. A bar on a number that is left out is an ERROR, never a pass. It is an ERROR too when no successful default-branch push run has the artifact, or every one has expired, when the zip is over its bounds (32 MiB, 5,000 entries, 16 MiB an entry, 128 MiB inflated), when a `TEST-*.xml` is not valid or is over 4 MiB, or when the files hold more than 200,000 tests.
