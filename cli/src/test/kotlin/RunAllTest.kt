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
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `anubis run --all` (M2-9a, DESIGN.md §5.5, §11): the sweep of the targets file. Every environment here has a Toadie that
 * fails the test when asked and a workspace of fixtures, never `Environment.production()`: nothing is fetched.
 */
class RunAllTest {
    private val tmp: Path = Files.createTempDirectory("anubis-sweep")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private class NameLength : Check {
        override val id = CheckId("name-length")
        override val kind = CheckKind.SCRIPT
        override val measures = setOf("chars")

        override fun run(context: CheckContext) =
            CheckOutcome(listOf(Measurement("chars", context.repo.name.length.toDouble(), "count", Direction.LOWER_IS_BETTER)))
    }

    private fun pack(id: String, status: PackStatus, max: Double, appliesTo: Set<Trait>? = null) = Pack(
        PackId(id),
        "naming",
        status,
        listOf(CheckId("name-length")),
        listOf(Threshold(MeasurementRef(CheckId("name-length"), "chars"), Bound.AtMost(max))),
        if (appliesTo == null) emptyMap() else mapOf(CheckId("name-length") to appliesTo),
    )

    /** The one `store:` line of a sweep that has [results] to keep (every test environment keeps them, with no baseline). */
    private fun kept(results: Int) = "anubis: store: $results result(s) kept, 0 baseline(s) set or advanced\n"

    private val fixtures: Path = Path.of(System.getProperty("repo.root"), "fixtures", "repos")
    private val toadieAsked = mutableListOf<String>()
    private val opened = mutableListOf<String>()

    private fun environment(workspace: Workspace, vararg packs: Pack) = Environment(
        catalog = Catalog(packs.toList(), listOf(NameLength())),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(Instant.parse("2026-12-07T18:00:00Z"), ZoneOffset.UTC),
        newRunId = { RunId("sweep-run") },
        stacks = Stacks(toadie = { url, _ -> toadieAsked += url; error("a sweep never talks to Toadie") }, store = { KeepingStore() }),
        workspace = { workspace },
    )

    /** Three packs, none of which reads a repo: the sweep must not open a workspace. */
    private val readsNothing = environment(
        Workspace { error("a check that reads nothing opens no workspace") },
        pack("names.v1", PackStatus.AVAILABLE, 10.0),
        pack("draft.v1", PackStatus.INCUBATING, 10.0),
        pack("old.v1", PackStatus.DEPRECATED, 3.0),
    )

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String, env: Environment = readsNothing): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, env)
        return Result(code, out.toString(), err.toString())
    }

    private fun targets(vararg urls: String): String = tmp.resolve("targets.yaml").also {
        it.writeText("repos:\n" + urls.joinToString("") { url -> "  - { url: $url }\n" })
    }.toString()

    private val siblings = listOf("lettuce", "toadie", "covenant", "flow", "astrolabe", "astrid", "adder", "hammurabi")

    /** The (repo, pack) lines of a text report, in the order printed. */
    private fun lines(report: String): List<String> =
        Regex("""^(\S+)  (\S+\.v1)  """, RegexOption.MULTILINE).findAll(report).map { "${it.groupValues[1]} ${it.groupValues[2]}" }.toList()

    @Test
    fun `a sweep runs the eight siblings with every pack that is not deprecated, in one run, and reports nothing to Toadie`() {
        val result = anubis("run", "--all")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("anubis: sweeping 8 repo(s) with draft.v1, names.v1; nothing goes to Toadie\n${kept(16)}", result.err)
        assertEquals(siblings.flatMap { listOf("$it draft.v1", "$it names.v1") }, lines(result.out))
        assertEquals(1, Regex("run sweep-run").findAll(result.out).count(), result.out)
        assertTrue(result.out.endsWith("16 result(s): 16 PASS · 0 FAIL · 0 ERROR\n"), result.out)
        assertEquals(emptyList(), toadieAsked)
    }

    @Test
    fun `the json sweep is one run with one id, repos in file order and packs by id`() {
        val json = Json.parseToJsonElement(anubis("run", "--all", "--format", "json").out).jsonObject
        assertEquals("anubis.run.v3", json.getValue("format").jsonPrimitive.content)
        assertEquals("sweep-run", json.getValue("runId").jsonPrimitive.content)
        val results = json.getValue("results").jsonArray.map { it.jsonObject }
        fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
        assertEquals(
            siblings.flatMap { listOf("$it draft.v1", "$it names.v1") },
            results.map { "${it.getValue("repo").jsonObject.text("name")} ${it.text("pack")}" },
        )
        assertEquals("https://github.com/liveweird/lettuce", results.first().getValue("repo").jsonObject.text("address"))
    }

    @Test
    fun `a deprecated pack is skipped unless it is named, and --pack narrows the sweep, listing the packs by id`() {
        val deprecated = anubis("run", "--all", "--pack", "old.v1")
        assertEquals(ExitCode.FAIL, deprecated.code, deprecated.err)
        assertEquals("anubis: sweeping 8 repo(s) with old.v1; nothing goes to Toadie\n${kept(8)}", deprecated.err)
        assertTrue(deprecated.out.endsWith("8 result(s): 0 PASS · 8 FAIL · 0 ERROR\n"), deprecated.out)

        val narrowed = anubis("run", "--all", "--pack", "names.v1", "--pack", "draft.v1", "--targets", targets("https://github.com/o/b"))
        assertEquals(ExitCode.OK, narrowed.code, narrowed.err)
        assertEquals("anubis: sweeping 1 repo(s) with draft.v1, names.v1; nothing goes to Toadie\n${kept(2)}", narrowed.err)
        assertEquals(listOf("b draft.v1", "b names.v1"), lines(narrowed.out))
    }

    @Test
    fun `--targets sweeps another list in its order, and the exit code is the worst verdict`() {
        val list = targets("https://github.com/o/zz", "https://github.com/o/a-long-repo-name", "https://github.com/o/aa")
        val result = anubis("run", "--all", "--pack", "names.v1", "--targets", list)
        assertEquals(ExitCode.FAIL, result.code, result.err)
        assertEquals(listOf("zz names.v1", "a-long-repo-name names.v1", "aa names.v1"), lines(result.out))
        assertTrue(result.out.contains("a-long-repo-name  names.v1  FAIL  score 0\n"), result.out)
        assertTrue(result.out.endsWith("3 result(s): 2 PASS · 1 FAIL · 0 ERROR\n"), result.out)
    }

    @Test
    fun `one repo that cannot be read is an ERROR of its packs that need it only, and the others are still swept`() {
        val workspace = Workspace { repo ->
            opened += repo.name
            when (repo.name) {
                "bad" -> throw RepoUnreadable("bad: git failed")
                "web" -> DirectoryTree(fixtures.resolve("kotlin-service"))
                else -> DirectoryTree(fixtures.resolve("kotlin-cli"))
            }
        }
        val env = environment(
            workspace,
            pack("names.v1", PackStatus.AVAILABLE, 10.0),
            pack("react.v1", PackStatus.AVAILABLE, 50.0, setOf(Trait.REACT)),
        )
        val list = targets("https://github.com/o/bad", "https://github.com/o/web", "https://github.com/o/cli")
        val result = anubis("run", "--all", "--targets", list, env = env)
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(
            listOf("bad names.v1", "bad react.v1", "web names.v1", "web react.v1", "cli names.v1", "cli react.v1"),
            lines(result.out),
        )
        assertTrue(result.out.contains("bad  names.v1  PASS"), result.out)
        assertTrue(result.out.contains("bad  react.v1  ERROR"), result.out)
        assertTrue(result.out.contains("the repo cannot be read: bad: git failed"), result.out)
        assertTrue(result.out.contains("web  react.v1  PASS"), result.out)
        assertTrue(result.out.contains("cli  react.v1  NOT_APPLICABLE"), result.out)
        assertEquals(listOf("bad", "web", "cli"), opened)
        assertEquals(emptyList(), toadieAsked)
    }

    @Test
    fun `wrong flags with --all are usage errors that exit 2, and nothing is run or printed`() {
        val missing = tmp.resolve("absent.yaml")
        val empty = tmp.resolve("empty.yaml").also { it.writeText("repos: []\n") }
        val twice = targets("https://github.com/o/a", "https://github.com/o/a")
        listOf(
            listOf("--all", "--due") to "--all and --due are two different runs: name one of them",
            listOf("--all", "--repo", "/src/a") to "--all takes its repos from the targets file: name no --repo",
            listOf("--due", "--repo", "/src/a") to "--due takes its repos from Toadie: name no --repo",
            listOf("--targets", twice) to "--targets goes with --all: it names the file a sweep reads",
            listOf("--due", "--targets", twice) to "--targets goes with --all: it names the file a sweep reads",
            listOf("--since-last", "24") to "--since-last goes with --all: it asks whether a sweep is due",
            listOf("--due", "--since-last", "24") to "--since-last goes with --all: it asks whether a sweep is due",
            listOf("--all", "--no-store", "--since-last", "24") to "--since-last reads the last kept sweep from the history store",
            listOf("--all", "--since-last", "0") to "invalid value for --since-last: 0 is smaller than the minimum valid value of 1",
            listOf("--all", "--since-last", "soon") to "invalid value for --since-last: soon is not a valid integer",
            listOf("--pack", "names.v1") to "missing option --repo",
            listOf("--repo", "/src/a") to "missing option --pack",
            listOf("--all", "--no-report-to-toadie") to "--no-report-to-toadie goes with --due",
            listOf("--all", "--pack", "docs.v1") to "unknown pack docs.v1; known: draft.v1, names.v1, old.v1",
            listOf("--all", "--pack", "names.v1", "--pack", "names.v1") to "pack names.v1 is named twice",
            listOf("--all", "--pack", "Names") to "invalid value for --pack: 'Names' is not a pack id",
            listOf("--all", "--targets", "$missing") to "$missing: cannot be read: ",
            listOf("--all", "--targets", "$empty") to "$empty: repos must list at least one repository",
            listOf("--all", "--targets", twice) to "$twice: the repository https://github.com/o/a is listed twice",
        ).forEach { (flags, message) ->
            val result = anubis("run", *flags.toTypedArray())
            assertEquals(ExitCode.USAGE, result.code, "$flags")
            assertEquals("", result.out, "$flags")
            assertTrue(result.err.contains("Error: $message"), "$flags: ${result.err}")
            assertTrue(!result.err.contains("sweeping"), "$flags: ${result.err}")
        }
        assertEquals(emptyList(), toadieAsked)
    }

    @Test
    fun `a targets file that cannot be used is refused before the catalog is built`() {
        var built = false
        val env = Environment(
            catalog = { _ -> built = true; error("the catalog must not be built") },
            runtime = readsNothing.runtime,
            clock = readsNothing.clock,
            newRunId = readsNothing.newRunId,
            stacks = readsNothing.stacks,
            workspace = readsNothing.workspace,
        )
        val result = anubis("run", "--all", "--targets", "${tmp.resolve("absent.yaml")}", env = env)
        assertEquals(ExitCode.USAGE, result.code)
        assertTrue(!built)
    }

    @Test
    fun `the help of run describes the sweep`() {
        val result = anubis("run", "--help")
        assertEquals(ExitCode.OK, result.code)
        assertTrue(result.out.contains("--all"), result.out)
        assertTrue(result.out.contains("--targets=<file>"), result.out)
        assertTrue(result.out.contains("with --all, sweep the targets file, reporting nothing."), result.out)
    }
}
