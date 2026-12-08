package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.workspace.GitWorkspace
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `anubis validate` and `anubis try` (M1-3a, DESIGN.md §6.1), over a catalog with one check and one pack. */
class AuthoringTest {
    private val tmp: Path = Files.createTempDirectory("anubis-authoring")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private class NameLength : Check {
        override val id = CheckId("name-length")
        override val kind = CheckKind.SCRIPT
        override val measures = setOf("chars")

        override fun run(context: CheckContext): CheckOutcome = if (context.repo.name == "broken") {
            CheckOutcome.failed("cannot measure a broken repo")
        } else {
            CheckOutcome(
                listOf(Measurement("chars", context.repo.name.length.toDouble(), "count", Direction.LOWER_IS_BETTER)),
                listOf(Finding("README.md", 1, Severity.LOW, "a name")),
                Provenance("ruler", "1.0"),
            )
        }
    }

    private val shortNames = Pack(
        PackId("names.v1"),
        "naming",
        PackStatus.AVAILABLE,
        listOf(CheckId("name-length")),
        listOf(Threshold(MeasurementRef(CheckId("name-length"), "chars"), Bound.AtMost(5.0))),
    )

    private val clock = Clock.fixed(Instant.parse("2026-12-06T18:00:00Z"), ZoneOffset.UTC)

    private val environment = Environment(
        catalog = Catalog(listOf(shortNames), listOf(NameLength())),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = clock,
        newRunId = { RunId("test-run") },
        stacks = Stacks(toadie = { _, _ -> error("no Toadie in these tests") }, store = { error("no store in these tests") }),
        // Only local directories are opened here, so nothing is ever written under this root.
        workspace = { GitWorkspace(tmp.resolve("workspace"), Git.hermetic(), clock) },
    )

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String, env: Environment = environment): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, env)
        return Result(code, out.toString(), err.toString())
    }

    private fun manifest(
        id: String = "names.v2",
        max: Int = 10,
        measurement: String = "chars",
        check: String = "name-length",
        appliesTo: String? = null,
    ) = "id: $id\ndimension: naming\nstatus: available\nchecks:\n  - id: $check\n" +
        (if (appliesTo == null) "" else "    appliesTo: $appliesTo\n") + "    thresholds:\n" +
            "      - { measurement: $measurement, max: $max }\nchangelog:\n  - \"initial (material)\"\n"

    private fun packs(vararg manifests: Pair<String, String>): Path {
        val dir = tmp.resolve("packs")
        manifests.forEach { (path, text) -> dir.resolve(path).also { it.parent.createDirectories() }.writeText(text) }
        return dir.createDirectories()
    }

    @Test
    fun `validate passes valid packs and says the material-change rule was not checked`() {
        val dir = packs("names/v2/pack.yaml" to manifest())
        val result = anubis("validate", "--packs", "$dir")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("1 pack(s) in $dir: valid; the material-change rule not checked (no --since)\n", result.out)
    }

    @Test
    fun `validate passes the packs the repo ships, all five, against the production catalog`() {
        val shipped = Path.of(System.getProperty("repo.root"), "packs")
        val result = anubis("validate", "--packs", "$shipped", env = Environment.production(tmp.resolve("absent.token")))
        assertEquals(ExitCode.OK, result.code, result.out)
        assertEquals("5 pack(s) in $shipped: valid; the material-change rule not checked (no --since)\n", result.out)
    }

    @Test
    fun `validate lists every problem and exits 1`() {
        val dir = packs(
            "names/v2/pack.yaml" to manifest(measurement = "words"),
            "other/v1/pack.yaml" to manifest(id = "other.v1", check = "spelling"),
            "names/pack.yaml" to manifest(),
        )
        val result = anubis("validate", "--packs", "$dir")
        assertEquals(ExitCode.FAIL, result.code)
        assertEquals(
            "names/pack.yaml: pack names.v2 belongs at names/v2/pack.yaml\n" +
                "names/v2/pack.yaml: check name-length does not declare the measurement words (it declares: chars)\n" +
                "other/v1/pack.yaml: Anubis has no check spelling (it has: name-length)\n" +
                "2 pack(s) in $dir: 3 problem(s); the material-change rule not checked (no --since)\n",
            result.out,
        )
    }

    private fun git(vararg args: String) {
        // The user's git configuration (signing, hooks) stays out of the test.
        val process = ProcessBuilder("git", "-C", "$tmp", *args).redirectErrorStream(true)
            .apply { environment().putAll(mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1")) }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0, "git ${args.toList()}: $output")
    }

    @Test
    fun `validate --since refuses a material change to a released pack, and a ref git does not know is an ERROR`() {
        val dir = packs("names/v2/pack.yaml" to manifest())
        git("init", "-q")
        git("add", "packs")
        git("-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "packs")
        git("tag", "v0.6.0")
        assertEquals(ExitCode.OK, anubis("validate", "--packs", "$dir", "--since", "v0.6.0").code)

        dir.resolve("names/v2/pack.yaml").writeText(manifest(max = 12))
        val changed = anubis("validate", "--packs", "$dir", "--since", "v0.6.0")
        assertEquals(ExitCode.FAIL, changed.code)
        val moved = "names/v2/pack.yaml: the checks, thresholds or appliesTo of names.v2 changed since v0.6.0"
        assertTrue(changed.out.startsWith(moved), changed.out)
        assertTrue(changed.out.endsWith("1 pack(s) in $dir: 1 problem(s); compared with v0.6.0\n"), changed.out)

        val unknown = anubis("validate", "--packs", "$dir", "--since", "v9.9.9")
        assertEquals(ExitCode.ERROR, unknown.code)
        assertTrue(unknown.err.startsWith("anubis: git ls-tree -r -z --name-only v9.9.9 -- packs/ failed: fatal: "), unknown.err)
    }

    @Test
    fun `validate and try read a link to the packs directory as the directory`() {
        val dir = packs("names/v2/pack.yaml" to manifest())
        val link = Files.createSymbolicLink(tmp.resolve("linked"), dir)
        val result = anubis("validate", "--packs", "$link")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("1 pack(s) in $link: valid; the material-change rule not checked (no --since)\n", result.out)
        assertEquals(ExitCode.OK, anubis("try", "names.v2", "--repo", "/src/abc", "--packs", "$link").code)
    }

    @Test
    fun `validate refuses a missing directory and a ref that is an option`() {
        val missing = anubis("validate", "--packs", "${tmp.resolve("nowhere")}")
        assertEquals(ExitCode.USAGE, missing.code)
        assertTrue(missing.err.contains("Error: --packs ${tmp.resolve("nowhere")} is not a directory"), missing.err)
        assertTrue(anubis("validate", "--packs", "$tmp", "--since=-x").err.contains("invalid value for --since: '-x' is not a git ref"))
        assertTrue(anubis("validate", "--packs", "$tmp", "--since", " ").err.contains("invalid value for --since: ' ' is not a git ref"))
        assertTrue(anubis("validate").err.contains("Error: --packs packs is not a directory"), "the default is ./packs")
    }

    @Test
    fun `validate and try stop with an ERROR when the catalog cannot be set up`() {
        val token = tmp.resolve("github.token").also {
            Files.writeString(it, "")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        val validate = anubis("validate", "--packs", "$tmp", env = Environment.production(token))
        assertEquals(ExitCode.ERROR, validate.code)
        assertEquals("anubis: the GitHub token file $token does not hold one token\n", validate.err)
        assertEquals(ExitCode.ERROR, anubis("try", "buildtime.v0", "--repo", "/src/a", env = Environment.production(token)).code)
    }

    @Test
    fun `try runs a pack against one repo and exits by its verdict`() {
        val pass = anubis("try", "names.v1", "--repo", "/src/abc")
        assertEquals(ExitCode.OK, pass.code, pass.err)
        assertTrue(pass.out.contains("abc  names.v1  PASS  score 100"), pass.out)
        val fail = anubis("try", "names.v1", "--repo", "/src/toolong")
        assertEquals(ExitCode.FAIL, fail.code)
        assertTrue(fail.out.contains("toolong  names.v1  FAIL"), fail.out)
    }

    @Test
    fun `try runs one check on its own and prints all it reported`() {
        val measured = anubis("try", "name-length", "--repo", "/src/abc")
        assertEquals(ExitCode.OK, measured.code, measured.err)
        val lines = measured.out.lines()
        assertTrue(Regex("""abc {2}check name-length {2}\d+ ms""").matches(lines[0]), lines[0])
        assertEquals(listOf("  chars = 3 count", "  README.md:1: a name", "  measured by ruler 1.0", ""), lines.drop(1))

        val broken = anubis("try", "name-length", "--repo", "/src/broken")
        assertEquals(ExitCode.ERROR, broken.code)
        assertTrue(broken.out.contains("  could not measure: cannot measure a broken repo\n"), broken.out)
        assertTrue(!broken.out.contains("chars ="), broken.out)
    }

    @Test
    fun `try reads edited packs from a directory, and refuses invalid ones`() {
        val dir = packs("names/v2/pack.yaml" to manifest())
        val edited = anubis("try", "names.v2", "--repo", "/src/toolong", "--packs", "$dir")
        assertEquals(ExitCode.OK, edited.code, edited.err)
        assertTrue(edited.out.contains("toolong  names.v2  PASS"), edited.out)

        dir.resolve("names/v2/pack.yaml").writeText(manifest(measurement = "words"))
        val invalid = anubis("try", "names.v2", "--repo", "/src/a", "--packs", "$dir")
        assertEquals(ExitCode.USAGE, invalid.code)
        val expected = "the packs in $dir are not valid:\nnames/v2/pack.yaml: check name-length does not declare"
        assertTrue(invalid.err.contains(expected), invalid.err)

        val missing = anubis("try", "names.v2", "--repo", "/src/a", "--packs", "${tmp.resolve("nowhere")}")
        assertEquals(ExitCode.USAGE, missing.code)
        assertTrue(missing.err.contains("--packs ${tmp.resolve("nowhere")} is not a directory"), missing.err)
    }

    @Test
    fun `try names what it knows when the id is neither a pack nor a check`() {
        listOf("nothing", "Not.An.Id").forEach { id ->
            val result = anubis("try", id, "--repo", "/src/a")
            assertEquals(ExitCode.USAGE, result.code)
            assertTrue(result.err.contains("Error: '$id' is neither a pack nor a check; packs: names.v1; checks: name-length"), result.err)
        }
        val empty = anubis("try", "nothing", "--repo", "/src/a", "--packs", "${Files.createDirectories(tmp.resolve("empty"))}")
        assertTrue(empty.err.contains("packs: none; checks: name-length"), empty.err)
        assertTrue(anubis("try", "names.v1").err.contains("missing option --repo"))
        assertTrue(anubis("try", "names.v1", "--repo", " ").err.contains("invalid value for --repo"))
    }

    @Test
    fun `try prints what setting up the catalog had to say`() {
        val result = anubis("try", "nothing", "--repo", "/src/a", env = Environment.production(tmp.resolve("absent.token")))
        assertEquals(ExitCode.USAGE, result.code)
        assertTrue(result.err.startsWith("anubis: no GitHub token at ${tmp.resolve("absent.token")}"), result.err)
    }

    private val kotlinCli: Path = Path.of(System.getProperty("repo.root"), "fixtures", "repos", "kotlin-cli")

    @Test
    fun `try prints the not-applicable lines of a pack whose check needs a trait the repo lacks`() {
        val dir = packs("names/v2/pack.yaml" to manifest(max = 50, appliesTo = "[react]"))
        val result = anubis("try", "names.v2", "--repo", "$kotlinCli", "--packs", "$dir")
        assertEquals(ExitCode.OK, result.code, result.err)
        val skipped = "kotlin-cli  names.v2  NOT_APPLICABLE\n  NOT_APPLICABLE  name-length.chars <= 50  (needs react)\n"
        assertTrue(result.out.contains(skipped), result.out)
        assertTrue(result.out.contains("1 result(s): 0 PASS · 0 FAIL · 0 ERROR · 1 NOT_APPLICABLE\n"), result.out)
        assertTrue(!result.out.contains("check name-length"), "a check that does not apply is not run: ${result.out}")
    }

    @Test
    fun `try runs the check when the repo has every trait it needs`() {
        val dir = packs("names/v2/pack.yaml" to manifest(max = 50, appliesTo = "[gradle, kotlin]"))
        val result = anubis("try", "names.v2", "--repo", "$kotlinCli", "--packs", "$dir")
        assertEquals(ExitCode.OK, result.code, result.err)
        val passed = "kotlin-cli  names.v2  PASS  score 100\n  HOLDS       name-length.chars <= 50  value 10, margin 40\n"
        assertTrue(result.out.contains(passed), result.out)
    }

    @Test
    fun `try exits 3 when a check that needs the repo's files cannot read the repo`() {
        val dir = packs("names/v2/pack.yaml" to manifest(max = 50, appliesTo = "[kotlin]"))
        val missing = tmp.resolve("nowhere")
        val result = anubis("try", "names.v2", "--repo", "$missing", "--packs", "$dir")
        assertEquals(ExitCode.ERROR, result.code)
        val unreadable = "check name-length could not measure: the repo cannot be read: $missing is not a directory\n"
        assertTrue(result.out.contains(unreadable), result.out)
        assertTrue(result.out.contains("UNMEASURED  name-length.chars <= 50  (no value)"), result.out)
    }

    @Test
    fun `validate refuses a manifest whose appliesTo is wrong, naming the file`() {
        val dir = packs("names/v2/pack.yaml" to manifest(appliesTo = "[]"))
        val result = anubis("validate", "--packs", "$dir")
        assertEquals(ExitCode.FAIL, result.code)
        assertTrue(result.out.startsWith("names/v2/pack.yaml: check name-length has an empty appliesTo"), result.out)
    }
}
