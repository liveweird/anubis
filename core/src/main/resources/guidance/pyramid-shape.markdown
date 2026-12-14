### What Anubis reads

Only the repo's test files, as they are at the assessed commit; nothing is built or run. A test is one the code declares, whether or not a run executes it.

- **Kotlin**: a file in a Gradle source set whose name has `test` as a camel-case word under `src` (`src/test`, `src/integrationTest`, `src/jvmTest`). One test is one `@Test`, `@ParameterizedTest`, `@RepeatedTest`, `@TestFactory` or `@TestTemplate`. The file's tests are **integration** tests when its code names a harness (Ktor's test host or server engines, Testcontainers, JDBC, R2DBC, Exposed, Flyway, the Postgres driver, Hikari, WireMock, OkHttp's MockWebServer, the JDK's `HttpServer`, a `ServerSocket`, `java.net.http`, Kafka); else **unit** tests.
- **TypeScript and JavaScript**: a file with `.test.` or `.spec.` in its name. One test is a bare `it(...)` or `test(...)` call, or an `it.each` or `test.each`; `describe`, `test.describe`, `it.skip`, `it.only` and `it.todo` are not counted. A `.spec.` file under a directory that holds a `playwright*.config.*` or `cypress*.config.*` is an **end-to-end** file; every other file is **unit**.

### How to keep each measurement within its bar

- `unit_share_pct`, `integration_share_pct` and `e2e_share_pct` are each layer's share of `tests`. `inversions` is how many layers hold more tests than the one beneath (integration over unit, end-to-end over integration). Keep many unit tests, fewer integration ones and fewest end-to-end ones.
- A file is one layer as a whole: one harness name makes every test in it an integration test, so keep unit tests in files of their own.
- Name Playwright specs `*.spec.ts` under the directory of the config. A config's `testDir` is not read: every `.spec.` file under the config's directory is end-to-end, so a Playwright or Cypress config at the repo root makes every `*.spec.*` file of the repo end-to-end. Name unit tests `*.test.*`, or keep the e2e config in its own directory. Playwright specs named `*.test.*` count as unit tests. A config with no counted test under it is a finding: its tests are named another way and are not counted.

### When it cannot measure

When the repo declares no test, the shares and `inversions` are left out, with a finding: a share of nothing is no number. An ERROR when the repo has more than 20,000 test files, a test file over 4 MiB, or more than 256 MiB of them in all. Tests outside `src` (`test/ATest.kt`), Java tests, Cypress's `*.cy.*` files and test files in directories named `fixtures`, `samples`, `sample-data`, `examples`, `testdata`, `node_modules`, `build` or `.gradle` (names are case-sensitive), and test resources (`src/test/resources`, `src/<name>Test/resources`) are not counted.
