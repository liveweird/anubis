package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Threshold
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CliTest {
    private data class Result(val code: Int, val out: String, val err: String)

    /** A check that measures the repo's name length: `abc` gives 3. */
    private class NameLength : Check {
        override val id = CheckId("name-length")
        override val kind = CheckKind.SCRIPT

        override fun run(context: CheckContext): CheckOutcome =
            if (context.repo.name == "broken") {
                CheckOutcome.failed("cannot measure a broken repo")
            } else {
                CheckOutcome(listOf(Measurement("chars", context.repo.name.length.toDouble(), "count", Direction.LOWER_IS_BETTER)))
            }
    }

    private val shortNames = Pack(
        PackId("names.v1"),
        "naming",
        PackStatus.AVAILABLE,
        listOf(CheckId("name-length")),
        listOf(Threshold(MeasurementRef(CheckId("name-length"), "chars"), Bound.AtMost(5.0))),
    )
    private val environment = Environment(
        catalog = Catalog(listOf(shortNames), listOf(NameLength())),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(Instant.parse("2026-12-06T18:00:00Z"), ZoneOffset.UTC),
        newRunId = { RunId("test-run") },
    )

    private fun anubis(vararg args: String, env: Environment = environment): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, env)
        return Result(code, out.toString(), err.toString())
    }

    private fun declaredVersion(): String? = Regex("""^version = "([^"]+)"$""", RegexOption.MULTILINE)
        .find(File(System.getProperty("repo.root"), "build.gradle.kts").readText())
        ?.groupValues?.get(1)

    @Test
    fun `--help prints the usage with the run command and succeeds`() {
        val result = anubis("--help")
        assertEquals(ExitCode.OK, result.code)
        assertTrue(result.out.startsWith("Usage: anubis [<options>] <command> [<args>]..."), result.out)
        assertTrue(result.out.contains("  run  Run packs over repos"), result.out)
        assertEquals("", result.err)
    }

    @Test
    fun `no command shows the usage and exits as a usage error`() {
        val result = anubis()
        assertEquals(ExitCode.USAGE, result.code)
        assertTrue(result.out.startsWith("Usage: anubis"), result.out)
        assertEquals("", result.err)
    }

    @Test
    fun `--version prints the version the build declares, also with the production environment`() {
        val out = StringBuilder()
        assertEquals(ExitCode.OK, run(listOf("--version"), out, StringBuilder()))
        assertEquals("anubis ${declaredVersion()}\n", out.toString())
    }

    @Test
    fun `run prints the text report and exits 0 when every result passes`() {
        val result = anubis("run", "--repo", "/src/abc", "--repo", "https://github.com/x/xy.git", "--pack", "names.v1")
        assertEquals(ExitCode.OK, result.code, result.err)
        val expected = """
            anubis ${declaredVersion()} · run test-run · 2026-12-06T18:00:00Z · 0 ms

            abc  names.v1  PASS  score 100
              HOLDS       name-length.chars <= 5  value 3, margin 2

            xy  names.v1  PASS  score 100
              HOLDS       name-length.chars <= 5  value 2, margin 3

            2 result(s): 2 PASS · 0 FAIL · 0 ERROR

        """.trimIndent()
        assertEquals(expected, result.out)
        assertEquals("", result.err)
    }

    @Test
    fun `a breaking threshold exits 1, an unmeasurable one 3, and a failure outranks an error`() {
        val fail = anubis("run", "--repo", "/src/toadie", "--pack", "names.v1")
        assertEquals(ExitCode.FAIL, fail.code)
        assertTrue(fail.out.contains("toadie  names.v1  FAIL  score 0\n  BREAKS      name-length.chars <= 5  value 6, margin -1"), fail.out)
        val error = anubis("run", "--repo", "/src/broken", "--pack", "names.v1")
        assertEquals(ExitCode.ERROR, error.code)
        assertTrue(error.out.contains("check name-length could not measure: cannot measure a broken repo"), error.out)
        assertEquals(ExitCode.FAIL, anubis("run", "--repo", "/src/broken", "--repo", "/src/toadie", "--pack", "names.v1").code)
    }

    @Test
    fun `run --format json prints the json report`() {
        val result = anubis("run", "--repo", "/src/abc", "--pack", "names.v1", "--format", "json")
        assertEquals(ExitCode.OK, result.code)
        val json = Json.parseToJsonElement(result.out).jsonObject
        assertEquals("test-run", json.getValue("runId").jsonPrimitive.content)
        val pack = json.getValue("results").jsonArray.single().jsonObject
        assertEquals("PASS", pack.getValue("verdict").jsonPrimitive.content)
    }

    @Test
    fun `wrong command lines are usage errors on stderr that exit 2`() {
        listOf(
            listOf("frobnicate") to "no such subcommand frobnicate",
            listOf("run", "--pack", "names.v1") to "missing option --repo",
            listOf("run", "--repo", "/src/a") to "missing option --pack",
            listOf("run", "--repo", " ", "--pack", "names.v1") to "invalid value for --repo: a repo address must not be blank",
            listOf("run", "--repo", "/a", "--pack", "Names") to "invalid value for --pack: 'Names' is not a pack id",
            listOf("run", "--repo", "/a", "--pack", "docs.v1") to "unknown pack docs.v1; known: names.v1",
            listOf("run", "--repo", "/a", "--pack", "names.v1", "--format", "xml") to "invalid value for --format",
        ).forEach { (args, message) ->
            val result = anubis(*args.toTypedArray())
            assertEquals(ExitCode.USAGE, result.code, "$args")
            assertEquals("", result.out, "$args")
            assertTrue(result.err.contains("Error: $message"), "$args: ${result.err}")
        }
    }

    @Test
    fun `a crash exits 3 with the cause on stderr, never with the 1 that means FAIL`() {
        val broken = object : Clock() {
            override fun getZone(): ZoneOffset = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId): Clock = this
            override fun instant(): Instant = throw UnsupportedOperationException("no clock")
        }
        val env = Environment(environment.catalog, environment.runtime, broken, environment.newRunId)
        val result = anubis("run", "--repo", "/src/abc", "--pack", "names.v1", env = env)
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals("", result.out)
        assertEquals("anubis: internal error: java.lang.UnsupportedOperationException: no clock\n", result.err)
    }

    @Test
    fun `the production catalog ships buildtime-v0, and without a token the run says it goes anonymous`() {
        val absent = Files.createTempDirectory("anubis-env").resolve("absent.token")
        val env = Environment.production(absent)
        // Not a GitHub repo, so nothing is fetched: the check reports an ERROR without a call.
        val result = anubis("run", "--repo", "/src/abc", "--pack", "buildtime.v0", env = env)
        assertEquals(ExitCode.ERROR, result.code)
        assertTrue(result.out.contains("check ci-durations could not measure: /src/abc is not a github.com repository"), result.out)
        assertEquals("anubis: no GitHub token at $absent: the API is called anonymously, 60 requests an hour\n", result.err)
        assertEquals(listOf("buildtime.v0"), env.catalog.packs.map { it.id.value })
        assertTrue(Environment.DEFAULT_GITHUB_TOKEN_FILE.endsWith(Path.of(".config", "anubis", "github.token")))
    }

    @Test
    fun `with a token the run says nothing about it`() {
        val token = Files.createTempDirectory("anubis-env").resolve("github.token").also {
            Files.writeString(it, "github_pat_test")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        val result = anubis("run", "--repo", "/src/abc", "--pack", "buildtime.v0", env = Environment.production(token))
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals("", result.err)
    }

    @Test
    fun `--help and --version never read the token file`() {
        val broken = Files.createTempDirectory("anubis-env").resolve("github.token").also { Files.writeString(it, "") }
        assertEquals(ExitCode.OK, anubis("--version", env = Environment.production(broken)).code)
        assertEquals(ExitCode.OK, anubis("run", "--help", env = Environment.production(broken)).code)
    }

    @Test
    fun `a token file that holds no token is an error that names the file, never a crash`() {
        val token = Files.createTempDirectory("anubis-env").resolve("github.token").also {
            Files.writeString(it, "")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        val result = anubis("run", "--repo", "/src/abc", "--pack", "buildtime.v0", env = Environment.production(token))
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals("", result.out)
        assertEquals("anubis: the GitHub token file $token does not hold one token\n", result.err)
    }

    @Test
    fun `a missing or version-less properties resource fails loudly instead of printing a blank version`() {
        assertEquals("/no-such.properties is missing", assertFailsWith<IllegalStateException> { appVersion("/no-such.properties") }.message)
        assertEquals(
            "/no-version.properties has no version",
            assertFailsWith<IllegalStateException> { appVersion("/no-version.properties") }.message,
        )
    }
}
