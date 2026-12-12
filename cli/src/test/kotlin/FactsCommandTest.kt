package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.workspace.GitWorkspace
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `anubis facts` (M2-1), over the fixture repos and a workspace that reads local directories. */
class FactsCommandTest {
    private val tmp: Path = Files.createTempDirectory("anubis-facts")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private val clock = Clock.fixed(Instant.parse("2026-12-06T18:00:00Z"), ZoneOffset.UTC)

    private val environment = Environment(
        catalog = Catalog(emptyList(), emptyList()),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = clock,
        newRunId = { RunId("test-run") },
        stacks = Stacks(toadie = { _, _ -> error("no Toadie in these tests") }, store = { error("no store in these tests") }),
        workspace = { GitWorkspace(tmp.resolve("workspace"), Git.hermetic(), clock) },
    )

    private fun fixture(name: String): Path = Path.of(System.getProperty("repo.root"), "fixtures", "repos", name)

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, environment)
        return Result(code, out.toString(), err.toString())
    }

    @Test
    fun `facts prints what the detector finds in a repo`() {
        val result = anubis("facts", "--repo", "${fixture("kotlin-service")}")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("", result.err)
        assertEquals(
            """
            kotlin-service  facts
              traits    ci-reports, compose, docker, gradle, kotlin, ktor, npm, react, typescript, vite
              languages kotlin 1, typescript 2
              gradle    modules .; version catalog gradle/libs.versions.toml
              npm       web (lockfile package-lock.json, 5 dependencies)
              openapi   src/main/resources/openapi/documentation.yaml
              e2e       web
              docs      CLAUDE.md yes, README.md yes, .claude/docs .claude/docs/testing.md, 4 markdown file(s)
              ci        workflows .github/workflows/ci.yml, .github/workflows/reports.yml; budgets yes; dependabot yes
              docker    Dockerfile
              compose   compose.yaml

            """.trimIndent(),
            result.out,
        )
    }

    @Test
    fun `facts says none for what a repo lacks`() {
        val result = anubis("facts", "--repo", "${fixture("docs-only")}")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            """
            docs-only  facts
              traits    none
              languages none
              gradle    modules none; version catalog none
              npm       none
              openapi   none
              e2e       none
              docs      CLAUDE.md no, README.md yes, .claude/docs none, 3 markdown file(s)
              ci        workflows none; budgets no; dependabot no
              docker    none
              compose   none

            """.trimIndent(),
            result.out,
        )
    }

    @Test
    fun `facts exits 3 with one line when the repo cannot be read`() {
        val missing = tmp.resolve("nowhere")
        val result = anubis("facts", "--repo", "$missing")
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals("", result.out)
        assertEquals("anubis: $missing is not a directory\n", result.err)
    }

    @Test
    fun `facts says which addresses it supports when the repo is in another scheme`() {
        val result = anubis("facts", "--repo", "ssh://git@github.com/acme/x.git")
        assertEquals(ExitCode.USAGE, result.code)
        assertTrue(result.err.contains("only https:// repository addresses are supported"), result.err)
    }

    @Test
    fun `facts needs a repo`() {
        val result = anubis("facts")
        assertEquals(ExitCode.USAGE, result.code)
        assertTrue(result.err.contains("missing option --repo"), result.err)
    }
}
