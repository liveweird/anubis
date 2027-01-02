# Dependencies

## The rules

- **Adding a dependency needs the user's OK** (DESIGN.md §15). Approved for M1 (2026-12-06): a Ktor client, kotlinx.serialization,
  a YAML parser and a CLI parser. Anything else (SQLite JDBC for Q3, the Anthropic SDK for M4, …) is asked for first. Approved
  does not mean added: a dependency enters with the work item that uses it. Added so far: clikt-core 5.2.1 and
  kotlinx-serialization-json 1.11.0 (M1-3); the Ktor client 3.6.3 (3.6.2 until 2027-01-02) with the OkHttp engine, and ktor-client-mock for tests
  (M1-4); kaml 0.79.0 for the pack manifests (M1-3a), the version and checksums Hammurabi and Astrolabe already verified (it
  brings snakeyaml-engine-kmp 3.1.1 and urlencoder-lib 1.6.0, the same there). `it.krzeminski:snakeyaml-engine-kmp` 4.0.1 (2026-12-12, the user's decision) is declared directly in `core`, the very version kaml 0.104.0 resolves at runtime (same jar, lock entry
  and checksums; only `core/gradle.lockfile`'s compile classpath labels changed), because `YamlGuard` counts the events of the parser kaml reads with before kaml builds a tree; bump it together with `kaml`. Approved for M3-1 (the history store, 2026-12-07:
  the user chose Hammurabi's full stack) and added with it, at Astrolabe's pins (Hammurabi's where it has the same):
  exposed-core and exposed-r2dbc 1.6.2, r2dbc-postgresql 1.1.4.RELEASE, r2dbc-pool 1.0.3.RELEASE, the Reactor BOM 2026.0.1 (1.1.3, 1.0.2 and 2026.0.0 until 2027-01-02)
  (reactor-pool, reactor-netty-core), the Netty BOM 4.2.22.Final, flyway-core and flyway-database-postgresql 13.15.0 (whose POM also
  brings flyway-database-cockroachdb 13.15.0, unused), the
  pgjdbc `postgresql` 42.7.15 (Flyway's driver only), `kotlin("reflect")` (the plugin's 2.5.0), the scram-client/-common 3.4
  floor (a constraint), and testcontainers-postgresql 2.0.5 (tests). `:core:checkDependencyAlignment` (rides `check`) fails when
  the Netty modules, kotlin stdlib/reflect, or a Reactor module against its BOM resolve to more than one version.
  Approved for M3-2b (the report app, 2026-12-07: the donors' pins, "NOT taken": the Ktor Gradle plugin, a settings catalog,
  config-yaml, Swagger UI, CORS, CSRF, HSTS, forwarded headers, metrics, mail, bcrypt, auth-jwt) and added with `:server` (S5), at
  Astrolabe's pins: Ktor 3.6.3 server modules `ktor-server-core`, `-netty`, `-content-negotiation`, `-status-pages`,
  `-default-headers`, `-caching-headers`, `-body-limit` and `ktor-serialization-kotlinx-json` (`-auth` and `-rate-limit` arrived with
  the sign-in step, S7, at the same version), logback-classic 1.6.10 (1.6.8 until 2027-01-02), the Guava 33.8.0-jre floor (a constraint) and, for tests only,
  `ktor-server-test-host`, `ktor-client-content-negotiation`, swagger-parser-v3 2.1.49, openapi-request-validator-core 3.0.0 and the
  Jackson 2.23.1 BOM. `:server:checkDependencyAlignment` is `:core`'s (Netty, Reactor, kotlin stdlib/reflect) plus the Jackson family on
  the test classpath. kotlinx-datetime needs no constraint here: `:server` resolves the same `-jvm` build as `:core`
  (0.7.1-0.6.x-compat; Ktor's `ktor-openapi-schema` asks for the root module 0.6.2, which only redirects), so Astrolabe's skew does
  not arise.
- **The web app's npm dependencies** (`web/package.json`; approved 2026-12-07 for M3-2b at the donors' pins, Astrolabe's
  newest line, Hammurabi's shape; added with the scaffold, S9): runtime `react` and `react-dom` 19, `react-router-dom` 7,
  `@mantine/core` and `@mantine/hooks` 9, `@tanstack/react-query` 5, `i18next`, `react-i18next` and
  `i18next-browser-languagedetector`, `@fontsource-variable/inter`, `@tabler/icons-react`; dev `vite` 8, `@vitejs/plugin-react`,
  `typescript` ~6.0, `vitest` and `@vitest/coverage-v8`, `happy-dom`, `@testing-library/*`, `eslint` 10 with `@eslint/js`,
  `globals`, `typescript-eslint`, `eslint-plugin-react-hooks`, `-react-refresh` and `-sonarjs`, `knip`, `openapi-typescript`,
  `postcss` with `postcss-preset-mantine` and `postcss-simple-vars` (the preset's partner), `@types/*`. Not taken: `@mantine/form`,
  `-notifications`, `-spotlight`, `-dates`, editor packages, `remark-gemoji`, Spectral, `ajv`, `eslint-plugin-jsx-a11y`. `@mantine/charts`
  and `recharts` (approved) enter with the run report (S10), `@playwright/test` with the e2e stage (S12, 2026-12-08: `e2e/package.json`, Astrolabe's newest line `^1.65.2`, with the dev tooling `web/` already has: eslint 10, `@eslint/js`, `globals`, sonarjs, typescript-eslint, knip, typescript ~6.0, `@types/node`; Dependabot covers `/e2e`; no `@axe-core/playwright`). `npm ci` needs
  `--legacy-peer-deps`: `openapi-typescript` declares a TypeScript `^5` peer and the repo uses 6 (Dependabot holds TypeScript
  majors back for the same reason). `web/package-lock.json` is committed; the `web` job audits the runtime dependencies (high).
  `react-markdown` ^10.1.0 and `remark-gfm` ^4.0.1 (approved by the user, 2026-12-08, for the changelog page; Adder's renderer and ranges, the only
  markdown packages; `npm install` added 96 packages to the lockfile, all their transitive remark/unified/micromark tree, and changed no existing
  version; `npm audit --omit=dev` reports none; `MarkdownView` renders the "document" variant only, with no raw HTML).
  Node is pinned in `mise.toml` and `.nvmrc` (26.15.1 since 2027-01-02, 26.15.0 from 2026-12-14, 26.14.0 from 2026-12-08, together; the Dockerfile's `node:` tag is the same pin, held by `ComposeAppTest`).
- **New to the family:** a dependency no sibling has verified gets its provenance checked another way. clikt-core 5.2.1
  (2026-12-06): its jar's SHA-1 equals the `.sha1` Maven Central publishes. That is the same repository, not independent
  proof; a PGP check of the `.asc` was not possible (no `gpg` on the machine). The M3-1 stack (2026-12-07) added 134 checksum
  entries: every one equals the entry Astrolabe or Hammurabi already records for the same file, except 13 files no sibling
  verified (resolved by the graph here, at other versions than theirs): the jars `jackson-annotations` 2.20 and `commons-lang3`
  3.18.0 (Testcontainers' docker-java), and the POM/module files of `oss-parent` 70, `jackson-parent` 2.20, `jackson-annotations`
  2.20, `commons-lang3` 3.18.0, `okio` 3.12.0, `reactor-core` 3.5.20, `reactor-pool` 1.0.8, `reactive-streams` 1.0.3 and the SLF4J
  2.0.9 `slf4j-api`/`slf4j-bom`/`slf4j-parent`. Each one's SHA-256 equals the file Maven Central serves and its SHA-1 equals the
  `.sha1` it publishes (the same repository, not independent proof, as above).
  The `:server` module (M3-2b S5, 2026-12-08) added 288 checksum entries: 271 equal the entry Astrolabe or Hammurabi already records
  for the same file, and 17 are files no sibling verified: the POM/module files of `jackson-base` 2.21.3,
  `jackson-datatype-jdk8` 2.21.3, `jackson-modules-java8` 2.21.3, `error_prone_annotations` 2.49.0, `error_prone_parent` 2.49.0,
  `com.sun.activation:all` 1.2.2, `jakarta.activation-api` 1.2.2 (jar too), `jna` 5.9.0 (jar too), `kotlinx-datetime` 0.6.2,
  `kotlinx-io-bytestring`, `kotlinx-io-core` and `kotlinx-io-core-jvm` 0.6.0, `jspecify` 1.0.0 and `junit-bom` 5.14.1. Each one's
  SHA-256 equals the file Maven Central serves and its SHA-1 equals the `.sha1` it publishes (and, where it publishes one, its
  `.sha256`); the same repository, not independent proof, as above.
  `ktor-server-rate-limit` (M3-2b S7, 2026-12-08) added 3 checksum entries (`ktor-server-rate-limit` 3.6.2's module file and
  `ktor-server-rate-limit-jvm` 3.6.2's jar and module file), and every one equals the entry Astrolabe already records for the same
  file: nothing new to the family. `ktor-server-auth` was already resolved and verified (a transitive of the other Ktor server modules); making it a
  declared dependency changed the lockfile's compile classpath lines only.
- **One place for versions:** `gradle/libs.versions.toml`, and every pin carries its reason in a comment above it (why this
  version, what it pairs with, what to check before bumping). Prefer the family's versions (`~/Sources/astrolabe` and
  `~/Sources/hammurabi` carry the newest line) so the siblings move together.
- **Toolchains:** the JDK is pinned in three places that move together: `mise.toml`, `.github/workflows/ci.yml`
  (`java-version`), and the `jvmToolchain(21)` of each module (the LTS major only). The Dockerfile's `eclipse-temurin` JDK and JRE tags
  (`21.0.13.1_2`) and its `node` tag are the same pins, each also by digest; `ComposeAppTest` fails when a tag drifts from `mise.toml`,
  `.nvmrc` or `ci.yml` (a respin's fourth component is not in `ci.yml`: setup-java's `21.0.13` resolves the newest 21.0.13 build). Dependabot's `docker` ecosystem bumps the Dockerfile (and, as
  `docker-compose`, the store's Postgres in `ops/postgres/compose.yaml`: `StoreImagePinTest` then fails until `PostgresTestSupport.IMAGE` moves
  with it). The Temurin digests were Hammurabi's and Astrolabe's until 2026-12-08, when the user took Dependabot's 21.0.13.1 respin (#27)
  ahead of the family: the siblings' images now differ from this one until they take it too (a tag is mutable, a digest is not).
- **`git` in the runner image** (the schedule's `runner` stage of the Dockerfile): installed by `apt-get` from Ubuntu's signed Noble
  repositories, unpinned like the security floors of the `base` stage (an exact revision would stop clean rebuilds when Ubuntu supersedes it);
  the user approved it on 2026-12-08. The workspace's shallow snapshots need it (`Git`, DESIGN.md §4.2); the app image has none.
- **Every dependency change regenerates the locks and the verification metadata** in the same commit
  (`dependency-reproducibility.md`).

## Regenerating the locks

```bash
export JAVA_HOME=$(mise where java)
./gradlew --write-locks :verifySettingsPluginAudit :buildEnvironment :core:buildEnvironment :cli:buildEnvironment :server:buildEnvironment \
  :dependencies :core:dependencies :cli:dependencies :server:dependencies build :cli:installDist :server:installDist
```

Then regenerate `gradle/verification-metadata.xml` from an empty `GRADLE_USER_HOME` and validate it from a second one
(`dependency-reproducibility.md` "Regenerating verification metadata").

When the change adds modules the metadata does not cover yet, the lock command above stops at "Dependency verification failed"
(verification is never switched off): run it once together with `--write-verification-metadata sha256` from an empty
`GRADLE_USER_HOME` (the same task list), then repeat the commands separately as the check that both are stable.

## Dependabot's Gradle bump

Dependabot regenerates the module lockfiles but never `gradle/verification-metadata.xml`, so every Gradle bump PR fails CI until
the metadata is regenerated by hand on its branch (the commands above). Review the checksum diff: only the bumped coordinates
may change.

## Buildscript advisory

The siblings' Trivy scans (Covenant first, 2026-09-26) reported CVE-2026-84939 in the root plugin classpath's transitive
`org.freemarker:freemarker` 2.3.32; Anubis's first lock (2026-12-06) resolved the same 2.3.32, so the family's fix was ported:
a root buildscript constraint selects 2.3.35, and the root `buildscript-gradle.lockfile` records it. It is build-time only,
never packaged in the CLI.
