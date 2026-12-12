package ch.nokillswit.anubis

import ch.nokillswit.anubis.facts.FactDetector
import ch.nokillswit.anubis.model.CiFacts
import ch.nokillswit.anubis.model.DocsFacts
import ch.nokillswit.anubis.model.GradleFacts
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.NpmPackage
import ch.nokillswit.anubis.model.RepoFacts
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.workspace.DirectoryTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FactDetectorTest {
    private fun facts(vararg files: Pair<String, String>, limits: Limits = Limits()) =
        FactDetector.detect(MemoryTree(mapOf(*files)), limits)

    private fun fixtureFacts(name: String) = FactDetector.detect(DirectoryTree(TestGit.fixture(name)))

    private val noDocs = DocsFacts(claudeMd = false, readme = false, claudeDocs = emptyList(), markdownFiles = 0)
    private val noCi = CiFacts(emptyList(), budgets = false, dependabot = false)
    private val emptyFacts = RepoFacts(
        emptySet(), emptyMap(), GradleFacts(emptyList(), null), emptyList(), emptyList(), emptyList(), noDocs, noCi,
        emptyList(), emptyList(),
    )

    @Test
    fun `the facts of the kotlin-service fixture are the golden ones`() {
        assertEquals(
            RepoFacts(
                traits = setOf(
                    Trait.KOTLIN, Trait.TYPESCRIPT, Trait.GRADLE, Trait.NPM, Trait.KTOR, Trait.REACT, Trait.VITE, Trait.DOCKER,
                    Trait.COMPOSE, Trait.CI_REPORTS,
                ),
                languages = mapOf(Trait.KOTLIN to 1, Trait.TYPESCRIPT to 2),
                gradle = GradleFacts(listOf("."), "gradle/libs.versions.toml"),
                npm = listOf(
                    NpmPackage("web", "package-lock.json", listOf("@playwright/test", "react", "react-dom", "typescript", "vite")),
                ),
                openApiSpecs = listOf("src/main/resources/openapi/documentation.yaml"),
                e2e = listOf("web"),
                docs = DocsFacts(claudeMd = true, readme = true, claudeDocs = listOf(".claude/docs/testing.md"), markdownFiles = 4),
                ci = CiFacts(listOf(".github/workflows/ci.yml", ".github/workflows/reports.yml"), budgets = true, dependabot = true),
                dockerfiles = listOf("Dockerfile"),
                composeFiles = listOf("compose.yaml"),
            ),
            fixtureFacts("kotlin-service"),
        )
    }

    @Test
    fun `the facts of the kotlin-cli fixture are the golden ones`() {
        assertEquals(
            RepoFacts(
                traits = setOf(Trait.KOTLIN, Trait.GRADLE),
                languages = mapOf(Trait.KOTLIN to 1),
                gradle = GradleFacts(listOf("."), "gradle/libs.versions.toml"),
                npm = emptyList(),
                openApiSpecs = emptyList(),
                e2e = emptyList(),
                docs = DocsFacts(claudeMd = true, readme = true, claudeDocs = emptyList(), markdownFiles = 2),
                ci = noCi,
                dockerfiles = emptyList(),
                composeFiles = emptyList(),
            ),
            fixtureFacts("kotlin-cli"),
        )
    }

    @Test
    fun `the facts of the docs-only fixture are the golden ones`() {
        assertEquals(
            RepoFacts(
                traits = emptySet(),
                languages = emptyMap(),
                gradle = GradleFacts(emptyList(), null),
                npm = emptyList(),
                openApiSpecs = emptyList(),
                e2e = emptyList(),
                docs = DocsFacts(claudeMd = false, readme = true, claudeDocs = emptyList(), markdownFiles = 3),
                ci = noCi,
                dockerfiles = emptyList(),
                composeFiles = emptyList(),
            ),
            fixtureFacts("docs-only"),
        )
    }

    @Test
    fun `an empty tree has no facts`() {
        assertEquals(emptyFacts, facts())
    }

    @Test
    fun `a language trait is the extensions of its files, counted`() {
        val found = facts(
            "a.kt" to "", "b/c.kt" to "", "x.ts" to "", "y.tsx" to "", "z.js" to "", "z.jsx" to "", "z.mjs" to "", "z.cjs" to "",
            "p.py" to "", "notes.txt" to "", "kt" to "", "Makefile" to "",
        )
        assertEquals(
            mapOf(Trait.KOTLIN to 2, Trait.TYPESCRIPT to 2, Trait.JAVASCRIPT to 4, Trait.PYTHON to 1),
            found.languages,
        )
        assertEquals(setOf(Trait.KOTLIN, Trait.TYPESCRIPT, Trait.JAVASCRIPT, Trait.PYTHON), found.traits)
    }

    @Test
    fun `the files under node_modules are nobody's evidence`() {
        val found = facts(
            "node_modules/x/a.kt" to "", "web/node_modules/y/package.json" to """{"dependencies":{"react":"1"}}""",
            "node_modules/z/README.md" to "", "node_modules/openapi.yaml" to "openapi: 3.0.0",
        )
        assertEquals(emptyFacts, found)
    }

    /** One file of every kind of evidence under [dir]: a language, gradle, ktor, npm, react, vite, e2e, a spec and markdown. */
    private fun evidenceUnder(dir: String) = arrayOf(
        "$dir/A.kt" to "", "$dir/b.ts" to "", "$dir/build.gradle.kts" to "io.ktor", "$dir/settings.gradle" to "",
        "$dir/package.json" to """{"dependencies":{"react":"1","vite":"1"}}""", "$dir/playwright.config.ts" to "",
        "$dir/openapi.yaml" to "openapi: 3.0.0", "$dir/README.md" to "", "$dir/CLAUDE.md" to "",
    )

    @Test
    fun `the files of a fixture, sample or test-data directory are nobody's evidence, whatever the rule`() {
        listOf("fixtures", "samples", "sample-data", "examples", "testdata").forEach { segment ->
            assertEquals(emptyFacts, facts(*evidenceUnder(segment)), segment)
            assertEquals(emptyFacts, facts(*evidenceUnder("deep/$segment/repo")), segment)
        }
        assertEquals(emptyFacts, facts(*evidenceUnder("fixtures/repos/kotlin-service/web")))
        // A segment is a whole directory name, not a part of one.
        val own = facts("fixture/A.kt" to "", "sample/b.kt" to "", "example-app/c.kt" to "", "mytestdata/d.kt" to "")
        assertEquals(4, own.languages[Trait.KOTLIN])
    }

    @Test
    fun `test resources are nobody's evidence, but test code, e2e code and other resources are`() {
        listOf("src/test/resources", "core/src/test/resources/deep", "app/src/integrationTest/resources", "src/functionalTest/resources")
            .forEach { assertEquals(emptyFacts, facts(*evidenceUnder(it)), it) }
        val own = facts(
            "src/test/kotlin/A.kt" to "", "test/B.kt" to "", "tests/c.ts" to "", "e2e/d.ts" to "", "src/main/resources/E.kt" to "",
            "src/mytest/resources/F.kt" to "", "resources/test/G.kt" to "", "src/resources/H.kt" to "", "app/test/resources/I.kt" to "",
        )
        assertEquals(mapOf(Trait.KOTLIN to 7, Trait.TYPESCRIPT to 2), own.languages)
        assertEquals(listOf("e2e", "tests"), facts("e2e/package.json" to "{}", "tests/package.json" to "{}").npm.map { it.dir }.sorted())
    }

    @Test
    fun `the facts of a tree with a copy of a fixture under fixtures are those of the tree without it`() {
        val fixture = DirectoryTree(TestGit.fixture("kotlin-service"))
        val own = fixture.files.associate { it.path to fixture.head(it.path, Int.MAX_VALUE).orEmpty() }
        val copied = own + own.mapKeys { "fixtures/repos/kotlin-service/${it.key}" } + own.mapKeys { "src/test/resources/${it.key}" }
        assertEquals(FactDetector.detect(MemoryTree(own)), FactDetector.detect(MemoryTree(copied)))
        assertEquals(fixtureFacts("kotlin-service"), FactDetector.detect(MemoryTree(copied)))
    }

    @Test
    fun `build output, gradle caches and dependencies are nobody's evidence in any tree`() {
        listOf("build", ".gradle", "node_modules", "core/build/generated", "web/node_modules/x", "app/.gradle/caches").forEach {
            assertEquals(emptyFacts, facts(*evidenceUnder(it)), it)
        }
        // A file may be named like one of them: it is a file, not a directory.
        val named = facts("build" to "", "sub/build.gradle.kts" to "", "src/Build.kt" to "", "src/node_modules.kt" to "")
        assertEquals(2, named.languages[Trait.KOTLIN])
    }

    @Test
    fun `gradle is any settings or build script, and a module is a directory with a build script`() {
        assertEquals(setOf(Trait.GRADLE), facts("settings.gradle" to "").traits)
        assertEquals(GradleFacts(emptyList(), null), facts("settings.gradle.kts" to "").gradle)
        val found = facts(
            "build.gradle" to "", "core/build.gradle.kts" to "", "core/sub/build.gradle.kts" to "", "gradle/libs.versions.toml" to "",
        )
        assertEquals(setOf(Trait.GRADLE), found.traits)
        assertEquals(GradleFacts(listOf(".", "core", "core/sub"), "gradle/libs.versions.toml"), found.gradle)
        assertEquals(GradleFacts(emptyList(), null), facts("other/gradle/libs.versions.toml" to "").gradle)
    }

    @Test
    fun `ktor is io dot ktor in the version catalog or in a build script`() {
        assertTrue(Trait.KTOR in facts("gradle/libs.versions.toml" to "ktor = { module = \"io.ktor:ktor-server-core\" }").traits)
        assertTrue(Trait.KTOR in facts("app/build.gradle.kts" to "implementation(\"io.ktor:ktor-client-core:3.0.0\")").traits)
        assertTrue(Trait.KTOR in facts("build.gradle" to "implementation 'io.ktor:ktor-client-core:3.0.0'").traits)
        val neither = facts("gradle/libs.versions.toml" to "clikt = 1", "build.gradle.kts" to "plugins {}", "notes.md" to "io.ktor")
        assertFalse(Trait.KTOR in neither.traits)
        assertFalse(Trait.KTOR in facts("settings.gradle.kts" to "io.ktor", "app/Main.kt" to "import io.ktor.server").traits)
    }

    @Test
    fun `a package json is an npm package with its lockfile and the names it depends on`() {
        val found = facts(
            "package.json" to """{"dependencies":{"b":"1","a":"1"},"devDependencies":{"c":"1"},"peerDependencies":{"d":"1"},""" +
                """"optionalDependencies":{"e":"1"},"scripts":{"f":"x"}}""",
            "package-lock.json" to "{}",
            "yarn.lock" to "",
            "web/package.json" to "{}",
            "web/pnpm-lock.yaml" to "",
            "app/package.json" to "{}",
            "app/bun.lock" to "",
            "tool/package.json" to "{}",
            "tool/bun.lockb" to "",
            "old/package.json" to "{}",
            "old/yarn.lock" to "",
            "lockless/package.json" to """{"dependencies":[],"devDependencies":"no"}""",
            "other/package-lock.json" to "{}",
        )
        assertEquals(
            listOf(
                NpmPackage(".", "package-lock.json", listOf("a", "b", "c", "d", "e")),
                NpmPackage("app", "bun.lock", emptyList()),
                NpmPackage("lockless", null, emptyList()),
                NpmPackage("old", "yarn.lock", emptyList()),
                NpmPackage("tool", "bun.lockb", emptyList()),
                NpmPackage("web", "pnpm-lock.yaml", emptyList()),
            ),
            found.npm,
        )
        assertEquals(setOf(Trait.NPM), found.traits)
    }

    @Test
    fun `react and vite are dependencies of any package, in any section`() {
        assertEquals(
            setOf(Trait.NPM, Trait.REACT, Trait.VITE),
            facts(
                "a/package.json" to """{"peerDependencies":{"react":"^19"}}""",
                "b/package.json" to """{"devDependencies":{"vite":"^8"}}""",
            ).traits,
        )
        assertEquals(setOf(Trait.NPM), facts("package.json" to """{"dependencies":{"react-dom":"^19","vitest":"^3"}}""").traits)
    }

    @Test
    fun `a package json that is not a JSON object is RepoUnreadable, never a package without dependencies`() {
        assertEquals("web/package.json is not valid JSON", assertFailsWith<RepoUnreadable> { facts("web/package.json" to "{") }.message)
        assertEquals("package.json is not a JSON object", assertFailsWith<RepoUnreadable> { facts("package.json" to "[]") }.message)
    }

    @Test
    fun `an OpenAPI spec is a yaml or json file named like one whose head has the top-level key`() {
        val found = facts(
            "api/openapi.yaml" to "openapi: 3.0.3\ninfo: {}\n",
            "api/swagger.yml" to "swagger: '2.0'\n",
            "docs/Quoted-OpenAPI.yaml" to "\"openapi\": 3.1.0\n",
            "api/openapi.json" to "{\"openapi\": \"3.0.0\"}",
            "api/swagger.json" to "{\n  \"swagger\": \"2.0\"\n}",
            "api/min-openapi.json" to "{\"openapi\":\"3.0.0\"}",
            "api/tabbed-openapi.json" to "{\n\t\"swagger\": \"2.0\"\n}",
            "api/nested-openapi.yaml" to "components:\n  openapi: 3\n",
            "api/nested-swagger.json" to "{\n  \"info\": {\n      \"swagger\": \"2.0\"\n  }\n}",
            "api/openapi-notes.yaml" to "# the openapi spec is elsewhere\n",
            "api/openapi.md" to "openapi: 3.0.0",
            "api/spec.yaml" to "openapi: 3.0.0",
            "api/late-openapi.yaml" to "# ${"x".repeat(5000)}\nopenapi: 3.0.0\n",
        )
        assertEquals(
            listOf(
                "api/min-openapi.json", "api/openapi.json", "api/openapi.yaml", "api/swagger.json", "api/swagger.yml",
                "api/tabbed-openapi.json", "docs/Quoted-OpenAPI.yaml",
            ),
            found.openApiSpecs,
        )
    }

    @Test
    fun `a spec in a test, fixture, sample or example directory is no API of the repo`() {
        val spec = "openapi: 3.0.0"
        val found = facts(
            "test/openapi.yaml" to spec, "tests/openapi.yaml" to spec, "src/test/resources/openapi.yaml" to spec,
            "fixtures/openapi.yaml" to spec, "samples/openapi.yaml" to spec, "sample-data/openapi.yaml" to spec,
            "examples/openapi.yaml" to spec, "web/e2e/openapi.yaml" to spec, "testing/openapi.yaml" to spec, "latest/openapi.yaml" to spec,
        )
        assertEquals(listOf("latest/openapi.yaml", "testing/openapi.yaml"), found.openApiSpecs)
    }

    @Test
    fun `a spec is read through the head, bounded by the read limit`() {
        val files = arrayOf("openapi.yaml" to "openapi: 3.0.0")
        assertEquals(listOf("openapi.yaml"), facts(*files).openApiSpecs)
        assertEquals(emptyList(), facts(*files, limits = Limits(maxReadBytes = 5)).openApiSpecs)
    }

    @Test
    fun `an e2e directory holds a playwright or cypress configuration`() {
        val found = facts(
            "playwright.config.ts" to "", "web/playwright.ci.config.js" to "", "web/playwright.config.ts" to "",
            "app/cypress.config.mjs" to "", "app/cypress/support.ts" to "", "docs/playwright.config" to "",
            "docs/my-playwright.config.ts" to "",
            "docs/cypress.json" to "", "node_modules/playwright.config.ts" to "",
        )
        assertEquals(listOf(".", "app", "web"), found.e2e)
    }

    @Test
    fun `docs are the root CLAUDE and README, the claude docs and the markdown files`() {
        val found = facts(
            "CLAUDE.md" to "", "README.md" to "", ".claude/docs/testing.md" to "", ".claude/docs/api.md" to "",
            ".claude/docs/sub/deep.md" to "", ".claude/docs/notes.txt" to "", "docs/CLAUDE.md" to "", "docs/README.md" to "", "a.MD" to "",
        )
        assertEquals(
            DocsFacts(
                claudeMd = true, readme = true, claudeDocs = listOf(".claude/docs/api.md", ".claude/docs/testing.md"), markdownFiles = 7,
            ),
            found.docs,
        )
        assertEquals(
            DocsFacts(claudeMd = false, readme = false, claudeDocs = emptyList(), markdownFiles = 2),
            facts("docs/CLAUDE.md" to "", "docs/README.md" to "").docs,
        )
    }

    @Test
    fun `ci is the workflows, the budgets file and dependabot`() {
        val found = facts(
            ".github/workflows/ci.yml" to "", ".github/workflows/release.yaml" to "", ".github/workflows/README.md" to "",
            ".github/workflows/sub/x.yml" to "", "web/.github/workflows/y.yml" to "", "scripts/timings/budgets.json" to "{}",
            ".github/dependabot.yaml" to "",
        )
        val workflows = listOf(".github/workflows/ci.yml", ".github/workflows/release.yaml")
        assertEquals(CiFacts(workflows, budgets = true, dependabot = true), found.ci)
        assertEquals(CiFacts(emptyList(), budgets = false, dependabot = true), facts(".github/dependabot.yml" to "").ci)
        assertEquals(noCi, facts("web/scripts/timings/budgets.json" to "{}", "dependabot.yml" to "").ci)
    }

    @Test
    fun `a Dockerfile is a file named as one in any case, of the repo's own, and gives the docker trait`() {
        val found = facts(
            "Dockerfile" to "", "dockerfile" to "", "Containerfile" to "", "e2e/visual/Dockerfile" to "", "ops/app/Dockerfile.dev" to "",
            "docker/app.dockerfile" to "", "docker/Web.Dockerfile" to "", "ops/Dockerfile.dockerignore" to "", ".dockerignore" to "",
            "app.dockerignore" to "", "Dockerfiles" to "", "Dockerfile-dev" to "", "docs/dockerfile-notes.md" to "",
            "my.dockerfile.txt" to "", "docs/dockerfile.md" to "", "Dockerfile.txt" to "", "notes/Dockerfile.README.markdown" to "",
            "sample-data/x/Dockerfile" to "", "fixtures/repos/a/Dockerfile" to "", "node_modules/p/Dockerfile" to "",
            "src/test/resources/Dockerfile" to "",
        )
        assertEquals(
            listOf(
                "Containerfile", "Dockerfile", "dockerfile", "docker/Web.Dockerfile", "docker/app.dockerfile", "e2e/visual/Dockerfile",
                "ops/app/Dockerfile.dev",
            ).sorted(),
            found.dockerfiles,
        )
        assertEquals(setOf(Trait.DOCKER), found.traits)
        assertEquals(emptyList(), facts("Dockerfile.dockerignore" to "", "x.dockerignore" to "", "README.md" to "").dockerfiles)
        assertEquals(emptySet(), facts("README.md" to "").traits)
    }

    @Test
    fun `a compose file is a file named as one in any case, of the repo's own, and gives the compose trait`() {
        val found = facts(
            "compose.yaml" to "", "compose.yml" to "", "docker-compose.yaml" to "", "docker-compose.yml" to "", "Docker-Compose.YML" to "",
            "e2e/compose.sso.yaml" to "", "docker-compose.real-toadie.yaml" to "", "perf/docker-compose.perf.yml" to "",
            "ops/postgres/compose.yaml" to "", "ops/Compose.Dev.Yaml" to "", "a/compose.a.b.yml" to "",
            "compose..yaml" to "", "compose.yaml.bak" to "", "compose.json" to "", "compose.md" to "", "docker-compose.md" to "",
            "compose-prod.yaml" to "", "my-compose.yaml" to "", "composer.yaml" to "", "docker-compose" to "", "compose" to "",
            "docs/compose.yaml.md" to "", "compose.yaml/x.txt" to "", "docker-compose.yml.example" to "",
            "sample-data/x/compose.yaml" to "", "fixtures/repos/a/compose.yaml" to "", "node_modules/p/compose.yaml" to "",
            "src/test/resources/compose.yaml" to "",
        )
        assertEquals(
            listOf(
                "Docker-Compose.YML", "a/compose.a.b.yml", "compose.yaml", "compose.yml", "docker-compose.real-toadie.yaml",
                "docker-compose.yaml", "docker-compose.yml", "e2e/compose.sso.yaml", "ops/Compose.Dev.Yaml", "ops/postgres/compose.yaml",
                "perf/docker-compose.perf.yml",
            ),
            found.composeFiles,
        )
        assertEquals(setOf(Trait.COMPOSE), found.traits)
        assertEquals(emptyList(), facts("README.md" to "", "compose.md" to "").composeFiles)
    }

    @Test
    fun `a workflow that names the artifact anubis-reports and uploads artifacts gives the ci-reports trait`() {
        val workflow = { step: String -> ".github/workflows/ci.yml" to "name: ci\non: [push]\njobs:\n  reports:\n    steps:\n$step\n" }
        val upload = "      - uses: actions/upload-artifact@v4"
        listOf(
            "      - uses: actions/upload-artifact@v4\n        with:\n          name: anubis-reports\n          path: x",
            "$upload\n      - name: anubis-reports",
            "$upload\n          name: 'anubis-reports'",
            "$upload\n          name: \"anubis-reports\"   # the contract's name",
            "$upload\n\tname: anubis-reports",
            "$upload\n      - { name: anubis-reports, path: x }",
            "$upload\n        with: {path: x, name: \"anubis-reports\"}",
            "      - uses: actions/upload-artifact@v4\r\n        with:\r\n          name: anubis-reports\r\n",
        ).forEach { step -> assertEquals(setOf(Trait.CI_REPORTS), facts(workflow(step)).traits, step) }
        val named = "      - name: anubis-reports"
        listOf(
            "      - uses: actions/upload-artifact@v4",
            "      - uses: actions/upload-artifact@6f51ac03b9356f520e9adb1b1b7802705f340c2b # v4.0.0",
            "      - uses: actions/upload-artifact/merge@v4",
            "      - uses: actions/upload-artifact",
            "      - uses: actions/upload-artifact/merge",
            "      - uses: \"actions/upload-artifact@v4\"",
            "      - uses: 'actions/upload-artifact@v4'  # the contract",
            "      - Uses: Actions/Upload-Artifact@v4",
            "        uses: actions/upload-artifact@v4",
            "\tuses: actions/upload-artifact@v4",
            "      - { uses: actions/upload-artifact@v4, with: { path: x } }",
            "      - {name: x,uses: \"actions/upload-artifact@v4\"}",
            "      - uses: actions/upload-artifact@v4\r\n",
        ).forEach { step -> assertEquals(setOf(Trait.CI_REPORTS), facts(workflow("$named\n$step")).traits, step) }
        // Naming the artifact without uploading anything, or uploading without naming it, is not it.
        assertEquals(emptySet(), facts(workflow(named)).traits)
        assertEquals(emptySet(), facts(workflow(upload)).traits)
        listOf(
            "      - uses: actions/download-artifact@v4",
            "      - uses: actions/upload-artifact-x@v4",
            "      - uses: actions/upload-artifactx",
            "      - uses: actions/upload-artifact/other@v4",
            "      - uses: other/actions/upload-artifact@v4",
            "      - uses: xactions/upload-artifact@v4",
            "      - uses: ./actions/upload-artifact@v4",
            "      - uses: actions/upload-artifact@v4 extra",
            "      - uses: [actions/upload-artifact@v4]",
            "      # uses: actions/upload-artifact@v4",
            "      - run: echo uses: actions/upload-artifact@v4",
            "      - name: actions/upload-artifact@v4",
            "      - with: uses: actions/upload-artifact@v4",
            "      - { uses: actions/upload-artifact@v4 extra }",
        ).forEach { step -> assertEquals(emptySet(), facts(workflow("$named\n$step")).traits, step) }
        // Another name, a key that is not `name`, a mention in a comment or a value, and an artifact of a longer name are not it.
        listOf(
            "          name: anubis-reports-server",
            "          name: anubis-reports2",
            "          name: my-anubis-reports",
            "          name: anubis-report",
            "          filename: anubis-reports",
            "          name: [anubis-reports]",
            "          # name: anubis-reports",
            "          path: name: anubis-reports",
            "          run: echo name: anubis-reports",
            "  anubis-reports:\n    steps: []",
            "      - uses: actions/upload-artifact@v4 # anubis-reports",
        ).forEach { step -> assertEquals(emptySet(), facts(workflow("$upload\n$step")).traits, step) }
        // Both in one workflow file, not spread over two.
        assertEquals(
            emptySet(),
            facts(
                ".github/workflows/a.yml" to "name: a\njobs:\n  r:\n    steps:\n$named\n",
                ".github/workflows/b.yml" to "name: b\njobs:\n  r:\n    steps:\n$upload\n",
            ).traits,
        )
    }

    @Test
    fun `only the repo's own workflows are read for the artifact, up to the read bound, and a yaml extension counts`() {
        val upload = "name: ci\njobs:\n  r:\n    steps:\n      - uses: actions/upload-artifact@v4\n" +
            "        with:\n          name: anubis-reports\n"
        assertEquals(setOf(Trait.CI_REPORTS), facts(".github/workflows/reports.yaml" to upload).traits)
        assertEquals(emptySet(), facts(".github/workflows/reports.txt" to upload, ".github/workflows/sub/r.yml" to upload).traits)
        assertEquals(emptySet(), facts("ci.yml" to upload, ".github/ci.yml" to upload, "docs/workflows/ci.yml" to upload).traits)
        val foreign = facts("fixtures/repos/a/.github/workflows/ci.yml" to upload, "samples/.github/workflows/ci.yml" to upload)
        assertEquals(emptySet(), foreign.traits)
        assertEquals(emptySet(), facts(".github/workflows/empty.yml" to "").traits)
        // The name past the read bound is not looked at: a workflow that long is not a workflow of this agreement.
        val padded = "# ${"x".repeat(2_000)}\n$upload"
        assertEquals(emptySet(), facts(".github/workflows/r.yml" to padded, limits = Limits(maxReadBytes = 1_000)).traits)
        assertEquals(setOf(Trait.CI_REPORTS), facts(".github/workflows/r.yml" to padded, limits = Limits(maxReadBytes = 4_000)).traits)
    }

    @Test
    fun `a long run of blanks in a workflow is read in linear time, and the reads of workflows count against the bound`() {
        val blanks = " \t".repeat(200_000) + "\n" + "\n".repeat(200_000) + "x: anubis-reports\nuses: actions/upload-artifact"
        assertEquals(emptySet(), facts(".github/workflows/r.yml" to blanks, limits = Limits(maxReadBytes = 2_000_000)).traits)
        val many = (1..3).associate { ".github/workflows/w$it.yml" to "name: w\n" }.toList().toTypedArray()
        val refused = assertFailsWith<RepoUnreadable> { facts(*many, limits = Limits(maxReads = 2)) }
        assertEquals("reading the repo takes more than 2 file reads", refused.message)
    }

    @Test
    fun `the facts do not depend on the order a tree lists its files in`() {
        val tree = object : RepoTree {
            override val commit: String? = null
            override val links = emptyMap<String, String>()
            override val files =
                listOf(RepoFile("web/package.json", 2), RepoFile("b.kt", 0), RepoFile("package.json", 2), RepoFile("a.kt", 0))
            override fun head(path: String, maxBytes: Int): String? = "{}"
        }
        assertEquals(
            FactDetector.detect(MemoryTree(mapOf("a.kt" to "", "b.kt" to "", "package.json" to "{}", "web/package.json" to "{}"))),
            FactDetector.detect(tree),
        )
        assertEquals(listOf(".", "web"), FactDetector.detect(tree).npm.map { it.dir })
    }

    @Test
    fun `a file over the read limit that must be read whole is RepoUnreadable`() {
        val json = """{"dependencies":{"react":"1"}}"""
        assertEquals(setOf(Trait.NPM, Trait.REACT), facts("package.json" to json, limits = Limits(maxReadBytes = json.length)).traits)
        assertEquals(
            "package.json is larger than ${json.length - 1} bytes",
            assertFailsWith<RepoUnreadable> { facts("package.json" to json, limits = Limits(maxReadBytes = json.length - 1)) }.message,
        )
        assertEquals(
            "build.gradle.kts is larger than 4 bytes",
            assertFailsWith<RepoUnreadable> { facts("build.gradle.kts" to "plugins", limits = Limits(maxReadBytes = 4)) }.message,
        )
    }

    @Test
    fun `more file reads than the limit is RepoUnreadable`() {
        val files = arrayOf("a/package.json" to "{}", "b/package.json" to "{}", "c/package.json" to "{}")
        val tree = MemoryTree(mapOf(*files))
        FactDetector.detect(tree, Limits(maxReads = 3))
        assertEquals(3, tree.reads)
        assertEquals(
            "reading the repo takes more than 2 file reads",
            assertFailsWith<RepoUnreadable> { facts(*files, limits = Limits(maxReads = 2)) }.message,
        )
    }

    @Test
    fun `a listed file that cannot be read is RepoUnreadable`() {
        val tree = object : RepoTree {
            override val commit: String? = null
            override val files = listOf(RepoFile("package.json", 2))
            override val links = emptyMap<String, String>()
            override fun head(path: String, maxBytes: Int): String? = null
        }
        assertEquals("package.json is listed but cannot be read", assertFailsWith<RepoUnreadable> { FactDetector.detect(tree) }.message)
    }

    @Test
    fun `limits are at least one each`() {
        assertEquals(Limits(100_000, 1024 * 1024, 200), Limits())
        listOf({ Limits(maxFiles = 0) }, { Limits(maxReadBytes = 0) }, { Limits(maxReads = 0) }).forEach { make ->
            assertEquals("a limit is at least 1", assertFailsWith<IllegalArgumentException> { make() }.message)
        }
    }

    @Test
    fun `a trait is named by its id`() {
        Trait.entries.forEach { assertEquals(it, Trait.of(it.id)) }
        assertEquals(
            listOf(
                "kotlin", "typescript", "javascript", "python", "gradle", "npm", "ktor", "react", "vite", "docker", "compose", "ci-reports",
            ),
            Trait.entries.map { it.id },
        )
        assertNull(Trait.of("kover"))
        assertNull(Trait.of("Kotlin"))
    }
}
