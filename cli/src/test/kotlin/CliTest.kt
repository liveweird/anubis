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
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.model.Threshold
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ch.nokillswit.anubis.toadie.DueEntity
import ch.nokillswit.anubis.toadie.DueItem
import ch.nokillswit.anubis.toadie.EntityRef
import ch.nokillswit.anubis.toadie.KtorToadie
import ch.nokillswit.anubis.toadie.ResultRow
import ch.nokillswit.anubis.toadie.RowOutcome
import ch.nokillswit.anubis.toadie.RowStatus
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.toadie.ToadieException
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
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
        override val measures = setOf("chars")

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
    /**
     * Toadie as the CLI sees it: due items per check id, and every report it was sent. A check id outside [bound] (when it is
     * given) is refused with 403, as Toadie refuses a key that is not bound to it.
     */
    private class StubToadie(
        val due: Map<String, List<DueItem>> = emptyMap(),
        val answer: (ResultRow) -> RowStatus = { RowStatus.ACCEPTED },
        val failure: String? = null,
        val bound: Set<String>? = null,
    ) : Toadie {
        val reports = mutableListOf<Pair<RunId, List<ResultRow>>>()
        val asked = mutableListOf<String>()
        var connectedTo: Pair<String, Path>? = null

        override fun due(checkId: PackId, limit: Int): List<DueItem> {
            asked += checkId.value
            failure?.let { throw ToadieException(it) }
            if (bound != null && checkId.value !in bound) {
                throw ToadieException("Toadie answered 403 for /integration/conformance/v1/due (not bound to this check id)", status = 403)
            }
            return due[checkId.value].orEmpty()
        }

        override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> {
            reports += runId to rows
            return rows.mapIndexed { index, row -> RowOutcome(index, answer(row), null) }
        }
    }

    private var toadie = StubToadie()

    private val environment = Environment(
        catalog = Catalog(listOf(shortNames), listOf(NameLength())),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(Instant.parse("2026-12-06T18:00:00Z"), ZoneOffset.UTC),
        newRunId = { RunId("test-run") },
        stacks = Stacks(toadie = { url, keyFile -> toadie.also { it.connectedTo = url to keyFile } }, store = { KeepingStore() }),
        workspace = { Workspace { error("no workspace in these tests") } },
    )

    /** The one `store:` line of a `--due` run that has [results] to keep (every test environment keeps them, with no baseline). */
    private fun kept(results: Int) = "anubis: store: $results result(s) kept, 0 baseline(s) set or advanced\n"

    /** The one `known pairs:` line of a `--due` run that remembered [remembered] pairs of what 6.8 returned and forgot [forgotten]. */
    private fun pairs(remembered: Int, forgotten: Int = 0) = "anubis: known pairs: $remembered remembered, $forgotten forgotten\n"

    private fun item(rule: String, id: Long, repository: String?) =
        DueItem(rule, DueEntity(id, "service", repository?.substringAfterLast('/') ?: "x$id", repository), "UNKNOWN")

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
    fun `--help prints the usage with the commands and succeeds`() {
        val result = anubis("--help")
        assertEquals(ExitCode.OK, result.code)
        assertTrue(result.out.startsWith("Usage: anubis [<options>] <command> [<args>]..."), result.out)
        listOf("run", "baseline", "new", "try", "validate", "facts").forEach { command ->
            assertTrue(Regex("""\n  $command +[A-Z]""").containsMatchIn(result.out), "$command: ${result.out}")
        }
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
            listOf("run", "--due", "--repo", "/a") to "--due takes its repos from Toadie: name no --repo",
            listOf("run", "--due", "--pack", "docs.v1") to "unknown pack docs.v1; known: names.v1",
            listOf("run", "--due", "--pack", "names.v1", "--pack", "names.v1") to "pack names.v1 is named twice",
            listOf("run", "--repo", "/a", "--pack", "names.v1", "--no-report-to-toadie") to "--no-report-to-toadie goes with --due",
            listOf("run", "--due", "--toadie-url", "http://toadie.example.com") to
                "invalid value for --toadie-url: the Toadie URL must be https, or http on localhost or 127.0.0.1",
        ).forEach { (args, message) ->
            val result = anubis(*args.toTypedArray())
            assertEquals(ExitCode.USAGE, result.code, "$args")
            assertEquals("", result.out, "$args")
            assertTrue(result.err.contains("Error: $message"), "$args: ${result.err}")
        }
    }

    @Test
    fun `--due runs what Toadie says is due and reports each result to its records`() {
        toadie = StubToadie(
            due = mapOf(
                "names.v1" to listOf(
                    item("ADR-1", 21, "https://github.com/liveweird/abc"),
                    item("ADR-2", 21, "https://github.com/liveweird/abc"),
                    item("ADR-1", 22, "https://github.com/liveweird/toadie"),
                ),
            ),
        )
        val result = anubis("run", "--due", "--toadie-url", "http://127.0.0.1:18081", "--toadie-key-file", "/keys/report.key")
        assertEquals(ExitCode.FAIL, result.code, result.err)
        assertEquals("http://127.0.0.1:18081" to Path.of("/keys/report.key"), toadie.connectedTo)
        assertTrue(result.out.contains("abc  names.v1  PASS  score 100"), result.out)
        assertTrue(result.out.contains("toadie  names.v1  FAIL  score 0"), result.out)
        val (runId, rows) = toadie.reports.single()
        assertEquals(RunId("test-run"), runId)
        assertEquals(
            listOf("ADR-1 21 PASS", "ADR-2 21 PASS", "ADR-1 22 FAIL"),
            rows.map { "${it.rule} ${(it.entity as EntityRef.ById).id} ${it.verdict}" },
        )
        assertEquals(Instant.parse("2026-12-06T18:00:00Z"), rows.first().checkedAt)
        assertEquals("score 100 · all 1 thresholds hold", rows.first().message)
        assertEquals("${kept(2)}anubis: toadie: 3 result(s) stored\n${pairs(3)}", result.err)
    }

    private fun environmentOf(vararg packs: Pack) = Environment(
        Catalog(packs.toList(), listOf(NameLength())),
        environment.runtime,
        environment.clock,
        environment.newRunId,
        environment.stacks,
        environment.workspace,
    )

    private val skipped = "skipped, the report key is not bound to it (bind it in Toadie to report it)"
    private val refused = "Toadie answered 403 for /integration/conformance/v1/due (not bound to this check id)"

    @Test
    fun `--due without --pack skips a pack the key is not bound to, with a line, and exits by the verdicts`() {
        val env = environmentOf(shortNames, shortNames.copy(id = PackId("other.v1")))
        val due = mapOf("names.v1" to listOf(item("ADR-1", 22, "https://github.com/liveweird/toadie")))
        toadie = StubToadie(due = due, bound = setOf("names.v1"))
        val failing = anubis("run", "--due", env = env)
        assertEquals(ExitCode.FAIL, failing.code, failing.err)
        assertEquals(listOf("names.v1", "other.v1"), toadie.asked)
        assertEquals("anubis: toadie: other.v1: $skipped\n${kept(1)}anubis: toadie: 1 result(s) stored\n${pairs(1)}", failing.err)

        // Nothing due is OK, and the line names only the pack that was polled.
        toadie = StubToadie(bound = setOf("names.v1"))
        val idle = anubis("run", "--due", env = env)
        assertEquals(ExitCode.OK, idle.code, idle.err)
        assertEquals("anubis: toadie: other.v1: $skipped\nanubis: toadie: nothing is due for names.v1\n", idle.err)
    }

    @Test
    fun `--due without --pack is an ERROR when the key is bound to none of the packs, naming each refusal`() {
        val env = environmentOf(shortNames, shortNames.copy(id = PackId("other.v1")))
        toadie = StubToadie(bound = emptySet())
        val result = anubis("run", "--due", env = env)
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(
            "anubis: toadie: names.v1: $refused\nanubis: toadie: other.v1: $refused\n" +
                "anubis: toadie: nothing is due for names.v1, other.v1\n",
            result.err,
        )
    }

    @Test
    fun `--due with a named pack the key is not bound to is an ERROR, never a skip`() {
        val env = environmentOf(shortNames, shortNames.copy(id = PackId("other.v1")))
        val due = mapOf("names.v1" to listOf(item("ADR-1", 21, "https://github.com/liveweird/abc")))
        toadie = StubToadie(due = due, bound = setOf("names.v1"))
        val result = anubis("run", "--due", "--pack", "names.v1", "--pack", "other.v1", env = env)
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("anubis: toadie: other.v1: $refused\n${kept(1)}anubis: toadie: 1 result(s) stored\n${pairs(1)}", result.err)

        toadie = StubToadie(bound = emptySet())
        val alone = anubis("run", "--due", "--pack", "other.v1", env = env)
        assertEquals(ExitCode.ERROR, alone.code, alone.err)
        assertEquals("anubis: toadie: other.v1: $refused\nanubis: toadie: nothing is due for other.v1\n", alone.err)
    }

    @Test
    fun `--due polls no incubating pack unless it is named, because no ADR can adopt it`() {
        val draft = shortNames.copy(id = PackId("draft.v1"), status = PackStatus.INCUBATING)
        val env = environmentOf(shortNames, draft)
        val bare = anubis("run", "--due", env = env)
        assertEquals(ExitCode.OK, bare.code, bare.err)
        assertEquals(listOf("names.v1"), toadie.asked)
        assertEquals("anubis: toadie: nothing is due for names.v1\n", bare.err)

        toadie = StubToadie()
        anubis("run", "--due", "--pack", "draft.v1", env = env)
        assertEquals(listOf("draft.v1"), toadie.asked)
    }

    @Test
    fun `--due with nothing due, or with --no-report-to-toadie, reports nothing`() {
        val nothing = anubis("run", "--due", "--format", "json")
        assertEquals(ExitCode.OK, nothing.code)
        assertTrue(nothing.out.contains("\"results\": []"), nothing.out)
        assertEquals("anubis: toadie: nothing is due for names.v1\n", nothing.err)
        assertEquals(Environment.DEFAULT_TOADIE_KEY_FILE, toadie.connectedTo?.second)
        assertEquals(RunCommand.DEFAULT_TOADIE_URL, toadie.connectedTo?.first)

        toadie = StubToadie(due = mapOf("names.v1" to listOf(item("ADR-1", 21, "https://github.com/liveweird/abc"))))
        val dry = anubis("run", "--due", "--pack", "names.v1", "--no-report-to-toadie")
        assertEquals(ExitCode.OK, dry.code)
        assertTrue(toadie.reports.isEmpty())
        assertEquals(kept(1) + pairs(1), dry.err)
    }

    @Test
    fun `--due is an ERROR when an item cannot be assessed or Toadie refuses a row, and says why`() {
        toadie = StubToadie(
            due = mapOf("names.v1" to listOf(item("ADR-1", 21, "https://github.com/liveweird/abc"), item("ADR-1", 25, null))),
            answer = { RowStatus.UNKNOWN_RULE },
        )
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals(
            "anubis: toadie: ADR-1: service:x25 (id 25) has no repository, so it cannot be assessed\n" + kept(1) +
                "anubis: toadie: 0 result(s) stored\n" +
                "anubis: toadie: ADR-1 names.v1 entity 21: refused, UNKNOWN_RULE\n" + pairs(1, forgotten = 1),
            result.err,
        )

        // A refused row alone is enough: the result is not where it belongs.
        val abc = mapOf("names.v1" to listOf(item("ADR-1", 21, "https://github.com/liveweird/abc")))
        toadie = StubToadie(due = abc, answer = { RowStatus.INVALID })
        assertEquals(ExitCode.ERROR, anubis("run", "--due").code)
        // A skipped row is logged, not an error.
        toadie = StubToadie(due = abc, answer = { RowStatus.NOT_IN_SCOPE })
        val skipped = anubis("run", "--due")
        assertEquals(ExitCode.OK, skipped.code)
        assertEquals(
            "${kept(1)}anubis: toadie: 0 result(s) stored\nanubis: toadie: ADR-1 names.v1 entity 21: skipped, NOT_IN_SCOPE\n" +
                pairs(1, forgotten = 1),
            skipped.err,
        )
    }

    @Test
    fun `--due when Toadie cannot be asked, or its key cannot be read, is an ERROR naming the cause`() {
        val unauthorised = "Toadie answered 401 for /integration/conformance/v1/due (the key is missing, unknown or revoked)"
        toadie = StubToadie(failure = unauthorised)
        val refused = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, refused.code)
        assertEquals("anubis: toadie: names.v1: $unauthorised\nanubis: toadie: nothing is due for names.v1\n", refused.err)

        // Two due repos with one name: the first is assessed, the second is a note (and the run an ERROR).
        val twins = listOf(item("ADR-1", 21, "https://github.com/a/same"), item("ADR-1", 22, "https://github.com/b/same"))
        toadie = StubToadie(due = mapOf("names.v1" to twins))
        val namesake = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, namesake.code)
        val sent = toadie.reports.single().second
        assertEquals(listOf("ADR-1 21 PASS"), sent.map { "${it.rule} ${(it.entity as EntityRef.ById).id} ${it.verdict}" })
        assertTrue(namesake.err.startsWith("anubis: toadie: ADR-1: service:same (id 22) has the repository https://github.com/b/same"))

        val dir = Files.createTempDirectory("anubis-env")
        val absent = dir.resolve("absent.key")
        val production = productionWithToken(dir.resolve("absent.token"))
        val noKey = anubis("run", "--due", "--pack", "buildtime.v0", "--toadie-key-file", "$absent", "--no-store", env = production)
        assertEquals(ExitCode.ERROR, noKey.code)
        assertTrue(noKey.err.endsWith("anubis: there is no Toadie report key file at $absent\n"), noKey.err)

        val key = dir.resolve("report.key").also {
            Files.writeString(it, "toadie-key")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        assertTrue(Environment.production().stacks.toadie("http://localhost:1", key) is KtorToadie)
    }

    /** A pack whose only check applies to React repos, and the environment that reads the `kotlin-cli` fixture for every repo. */
    private val reactOnly = Pack(
        PackId("web.v1"),
        "web",
        PackStatus.AVAILABLE,
        listOf(CheckId("name-length")),
        listOf(Threshold(MeasurementRef(CheckId("name-length"), "chars"), Bound.AtMost(50.0))),
        mapOf(CheckId("name-length") to setOf(Trait.REACT)),
    )
    private val kotlinCli: Path = Path.of(System.getProperty("repo.root"), "fixtures", "repos", "kotlin-cli")
    private val opened = mutableListOf<String>()
    private val withFixture = Environment(
        catalog = Catalog(listOf(shortNames, reactOnly), listOf(NameLength())),
        runtime = environment.runtime,
        clock = environment.clock,
        newRunId = environment.newRunId,
        stacks = Stacks(toadie = { url, keyFile -> toadie.also { it.connectedTo = url to keyFile } }, store = { KeepingStore() }),
        workspace = { Workspace { repo -> DirectoryTree(kotlinCli).also { opened += repo.name } } },
    )

    @Test
    fun `a pack that does not apply to the repo exits 0, says so, and is counted apart`() {
        val text = anubis("run", "--repo", "$kotlinCli", "--pack", "web.v1", env = withFixture)
        assertEquals(ExitCode.OK, text.code, text.err)
        val skipped = "kotlin-cli  web.v1  NOT_APPLICABLE\n  NOT_APPLICABLE  name-length.chars <= 50  (needs react)\n"
        assertTrue(text.out.contains(skipped), text.out)
        assertTrue(text.out.contains("1 result(s): 0 PASS · 0 FAIL · 0 ERROR · 1 NOT_APPLICABLE\n"), text.out)
        val asJson = anubis("run", "--repo", "$kotlinCli", "--pack", "web.v1", "--format", "json", env = withFixture)
        val json = Json.parseToJsonElement(asJson.out)
        assertEquals("anubis.run.v3", json.jsonObject.getValue("format").jsonPrimitive.content)
        val result = json.jsonObject.getValue("results").jsonArray.single().jsonObject
        assertEquals("NOT_APPLICABLE", result.getValue("verdict").jsonPrimitive.content)
        assertEquals("""{"name-length":"needs react"}""", result.getValue("notApplicable").toString())
        assertEquals(listOf("kotlin-cli", "kotlin-cli"), opened)
    }

    @Test
    fun `a run of packs without appliesTo never opens the workspace`() {
        val result = anubis("run", "--repo", "/src/abc", "--pack", "names.v1", env = withFixture)
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(emptyList(), opened)
    }

    @Test
    fun `--due reports a result that does not apply as a NOT_APPLICABLE row`() {
        toadie = StubToadie(
            due = mapOf(
                "web.v1" to listOf(
                    item("ADR-7", 31, "https://github.com/liveweird/abc"),
                    item("ADR-8", 31, "https://github.com/liveweird/abc"),
                ),
                "names.v1" to listOf(item("ADR-1", 21, "https://github.com/liveweird/abc")),
            ),
        )
        val env = Environment(withFixture.catalog, withFixture.runtime, withFixture.clock, withFixture.newRunId, withFixture.stacks) {
            Workspace { DirectoryTree(kotlinCli) }
        }
        val result = anubis("run", "--due", env = env)
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("${kept(2)}anubis: toadie: 3 result(s) stored\n${pairs(3)}", result.err)
        assertTrue(result.out.contains("abc  web.v1  NOT_APPLICABLE\n"), result.out)
        assertEquals(
            listOf("ADR-1 names.v1 PASS", "ADR-7 web.v1 NOT_APPLICABLE", "ADR-8 web.v1 NOT_APPLICABLE"),
            toadie.reports.single().second.map { "${it.rule} ${it.checkId} ${it.verdict}" }.sorted(),
        )
    }

    @Test
    fun `a crash exits 3 with the cause on stderr, never with the 1 that means FAIL`() {
        val broken = object : Clock() {
            override fun getZone(): ZoneOffset = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId): Clock = this
            override fun instant(): Instant = throw UnsupportedOperationException("no clock")
        }
        val env = Environment(
            environment.catalog,
            environment.runtime,
            broken,
            environment.newRunId,
            environment.stacks,
            environment.workspace,
        )
        val result = anubis("run", "--repo", "/src/abc", "--pack", "names.v1", env = env)
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals("", result.out)
        assertEquals("anubis: internal error: java.lang.UnsupportedOperationException: no clock\n", result.err)
    }

    @Test
    fun `the production catalog ships the seven packs, and without a token the run says it goes anonymous`() {
        val absent = Files.createTempDirectory("anubis-env").resolve("absent.token")
        val env = productionWithToken(absent)
        // Not a GitHub repo, so nothing is fetched: the check reports an ERROR without a call.
        val result = anubis("run", "--repo", "/src/abc", "--pack", "buildtime.v0", env = env)
        assertEquals(ExitCode.ERROR, result.code)
        assertTrue(result.out.contains("check ci-durations could not measure: /src/abc is not a github.com repository"), result.out)
        assertEquals("anubis: no GitHub token at $absent: the API is called anonymously, 60 requests an hour\n", result.err)
        assertEquals(
            listOf(
                "buildtime.v0", "buildtime.v1", "buildtime.v2", "complexity.v1", "conventions.v1", "deps.v1", "deps.v2", "docs.v1",
                "docs.v2", "docs.v3", "tests.v1", "tests.v2",
            ),
            env.catalog.packs.map { it.id.value },
        )
        assertTrue(Environment.DEFAULT_GITHUB_TOKEN_FILE.endsWith(Path.of(".config", "anubis", "github.token")))
    }

    @Test
    fun `with a token the run says nothing about it`() {
        val token = Files.createTempDirectory("anubis-env").resolve("github.token").also {
            Files.writeString(it, "github_pat_test")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        val result = anubis("run", "--repo", "/src/abc", "--pack", "buildtime.v0", env = productionWithToken(token))
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals("", result.err)
    }

    @Test
    fun `--help and --version never read the token file`() {
        val broken = Files.createTempDirectory("anubis-env").resolve("github.token").also { Files.writeString(it, "") }
        assertEquals(ExitCode.OK, anubis("--version", env = productionWithToken(broken)).code)
        assertEquals(ExitCode.OK, anubis("run", "--help", env = productionWithToken(broken)).code)
    }

    @Test
    fun `a token file that holds no token is an error that names the file, never a crash`() {
        val token = Files.createTempDirectory("anubis-env").resolve("github.token").also {
            Files.writeString(it, "")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        val result = anubis("run", "--repo", "/src/abc", "--pack", "buildtime.v0", env = productionWithToken(token))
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
