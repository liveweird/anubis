package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.workspace.GitWorkspace
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `anubis new pack` (M2-10, DESIGN.md §6.1), over a catalog with one check. */
class NewCommandTest {
    private val tmp: Path = Files.createTempDirectory("anubis-new")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private class NameLength : Check {
        override val id = CheckId("name-length")
        override val kind = CheckKind.SCRIPT
        override val measures = setOf("chars")

        override fun run(context: CheckContext): CheckOutcome = CheckOutcome(emptyList())
    }

    private val clock = Clock.fixed(Instant.parse("2026-12-08T09:00:00Z"), ZoneOffset.UTC)

    private val environment = Environment(
        catalog = Catalog(emptyList(), listOf(NameLength())),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = clock,
        newRunId = { RunId("test-run") },
        stacks = Stacks(toadie = { _, _ -> error("no Toadie in these tests") }, store = { error("no store in these tests") }),
        workspace = { GitWorkspace(tmp.resolve("workspace"), Git.hermetic(), clock) },
    )

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String, env: Environment = environment): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, env)
        return Result(code, out.toString(), err.toString())
    }

    private val packs: Path = tmp.resolve("packs")

    private fun previous(id: String = "names.v2") = "id: $id\ndimension: naming\nstatus: available\nchecks:\n  - id: name-length\n" +
        "    thresholds:\n      - { measurement: chars, max: 10 }\nchangelog:\n  - \"initial (material)\"\n"

    private fun existing(path: String = "names/v2/pack.yaml", text: String = previous()): Path {
        val file = packs.resolve(path)
        file.parent.createDirectories()
        file.writeText(text)
        return packs
    }

    private fun filesUnder(dir: Path): List<String> =
        Files.walk(dir).use { paths -> paths.filter { Files.isRegularFile(it) }.map { dir.relativize(it).toString() }.sorted().toList() }

    @Test
    fun `a new name is written with no checks yet, and validate says what it lacks`() {
        packs.createDirectories()
        val result = anubis("new", "pack", "tests.v1", "--packs", "$packs")
        val target = packs.resolve("tests/v1/pack.yaml")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            "wrote $target: tests.v1, incubating, with no checks yet\n" +
                "it is refused until it lists a check and a threshold, and a build with it under packs/ fails: " +
                "edit it, then run anubis validate --packs $packs\n",
            result.out,
        )
        assertEquals("", result.err)
        assertEquals(
            """
            # tests.v1: say in a sentence or two what this pack decides, and why these bars (DESIGN.md §5.3, §6.1).
            # It starts incubating: it may change freely, and no ADR can adopt it yet (§5.5).
            id: tests.v1
            dimension: tests   # the quality dimension it belongs to: edit it when that is not the pack's name
            status: incubating
            # List the checks the pack runs. It needs at least one threshold, each on a measurement its check declares:
            #   - id: <check>
            #     appliesTo: [<trait>]          # optional: the traits a repo must all have (anubis facts shows them)
            #     thresholds:
            #       - { measurement: <name>, max: <number> }   # exactly one of min, max, ratchet: true
            # The checks Anubis has, and the measurements each declares:
            #   name-length: chars
            checks: []
            changelog:
              - "v1: initial (material)"
            """.trimIndent() + "\n",
            target.readText(),
        )
        val validated = anubis("validate", "--packs", "$packs")
        assertEquals(ExitCode.FAIL, validated.code)
        assertEquals(
            "tests/v1/pack.yaml: pack tests.v1 needs at least one check\n" +
                "0 pack(s) in $packs: 1 problem(s); the material-change rule not checked (no --since)\n",
            validated.out,
        )
    }

    @Test
    fun `a next version is written from the newest one and validate says it is valid`() {
        existing()
        val result = anubis("new", "pack", "names.v3", "--packs", "$packs")
        val target = packs.resolve("names/v3/pack.yaml")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            "wrote $target: names.v3, incubating, with the checks and thresholds of names.v2\n" +
                "say what changed in its changelog, then run anubis validate --packs $packs and " +
                "anubis try names.v3 --repo <path|url> --packs $packs\n",
            result.out,
        )
        assertEquals(
            """
            # names.v3: say in a sentence or two what this version decides, and what changed since names.v2 (DESIGN.md §5.3).
            # It starts as names.v2's checks, thresholds and appliesTo, incubating: it may change freely, and no ADR can adopt it yet (§5.5).
            id: names.v3
            dimension: naming
            status: incubating
            checks:
              - id: name-length
                thresholds:
                  - { measurement: chars, max: 10 }
            changelog:
              - "v3: <what changed since names.v2> (material)"
            """.trimIndent() + "\n",
            target.readText(),
        )
        val validated = anubis("validate", "--packs", "$packs")
        assertEquals(ExitCode.OK, validated.code, validated.out)
        assertEquals("2 pack(s) in $packs: valid; the material-change rule not checked (no --since)\n", validated.out)
    }

    @Test
    fun `it never overwrites a manifest`() {
        packs.createDirectories()
        assertEquals(ExitCode.OK, anubis("new", "pack", "tests.v1", "--packs", "$packs").code)
        val target = packs.resolve("tests/v1/pack.yaml")
        target.writeText("edited by hand\n")
        val again = anubis("new", "pack", "tests.v1", "--packs", "$packs")
        assertEquals(ExitCode.USAGE, again.code)
        assertTrue(again.err.contains("Error: $target exists already: anubis new never overwrites a manifest"), again.err)
        assertEquals("edited by hand\n", target.readText())
    }

    @Test
    fun `an id that is not a name and a version is refused and nothing is written`() {
        packs.createDirectories()
        listOf("Tests.v1", "tests", "tests.v").forEach { raw ->
            val result = anubis("new", "pack", raw, "--packs", "$packs")
            assertEquals(ExitCode.USAGE, result.code, raw)
            assertTrue(
                result.err.contains("'$raw' is not a pack id with a version: a name, a dot, v and a number, like tests.v1"),
                result.err,
            )
        }
        assertEquals(emptyList(), filesUnder(packs))
    }

    @Test
    fun `only the next version of a name is written`() {
        existing()
        val skipped = anubis("new", "pack", "names.v4", "--packs", "$packs")
        assertEquals(ExitCode.USAGE, skipped.code)
        assertTrue(skipped.err.contains("Error: pack names has v2 already: its next version is names.v3"), skipped.err)
        val old = anubis("new", "pack", "names.v1", "--packs", "$packs")
        assertEquals(ExitCode.USAGE, old.code)
        assertTrue(old.err.contains("Error: pack names has v2 already: its next version is names.v3"), old.err)
        val huge = anubis("new", "pack", "names.v99999999999", "--packs", "$packs")
        assertEquals(ExitCode.USAGE, huge.code)
        assertTrue(huge.err.contains("'names.v99999999999' is not a pack id with a version"), huge.err)
        assertEquals(listOf("names/v2/pack.yaml"), filesUnder(packs))
    }

    @Test
    fun `a missing packs directory, the default one included, and invalid packs are usage errors`() {
        val missing = anubis("new", "pack", "tests.v1", "--packs", "${tmp.resolve("nowhere")}")
        assertEquals(ExitCode.USAGE, missing.code)
        assertTrue(missing.err.contains("Error: --packs ${tmp.resolve("nowhere")} is not a directory"), missing.err)
        assertTrue(anubis("new", "pack", "tests.v1").err.contains("Error: --packs packs is not a directory"), "the default is ./packs")
        existing(text = previous().replace("chars", "words"))
        val invalid = anubis("new", "pack", "names.v3", "--packs", "$packs")
        assertEquals(ExitCode.USAGE, invalid.code)
        assertTrue(invalid.err.contains("the packs in $packs are not valid:\n"), invalid.err)
        assertTrue(invalid.err.contains("check name-length does not declare the measurement words"), invalid.err)
        assertEquals(listOf("names/v2/pack.yaml"), filesUnder(packs))
    }

    @Test
    fun `a file that cannot be written is an ERROR that names it`() {
        packs.createDirectories()
        packs.resolve("tests").writeText("a file where the pack's directory belongs")
        val result = anubis("new", "pack", "tests.v1", "--packs", "$packs")
        assertEquals(ExitCode.ERROR, result.code)
        assertTrue(result.err.startsWith("anubis: cannot write ${packs.resolve("tests/v1/pack.yaml")}: "), result.err)
    }

    @Test
    fun `a catalog that cannot be set up is an ERROR`() {
        packs.createDirectories()
        val token = tmp.resolve("github.token").also {
            Files.writeString(it, "")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        val result = anubis("new", "pack", "tests.v1", "--packs", "$packs", env = Environment.production(token))
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals("anubis: the GitHub token file $token does not hold one token\n", result.err)
        assertEquals(emptyList(), filesUnder(packs))
    }

    @Test
    fun `new alone shows its usage as a usage error, and the helps succeed`() {
        val alone = anubis("new")
        assertEquals(ExitCode.USAGE, alone.code)
        assertTrue(alone.out.startsWith("Usage: anubis new"), alone.out)
        assertEquals("", alone.err)
        val help = anubis("new", "--help")
        assertEquals(ExitCode.OK, help.code)
        assertTrue(help.out.contains("Write the skeleton of something new to author: a pack manifest."), help.out)
        assertTrue(Regex("""\n  pack +Write the skeleton""").containsMatchIn(help.out), help.out)
        val pack = anubis("new", "pack", "--help")
        assertEquals(ExitCode.OK, pack.code)
        assertTrue(pack.out.contains("the new pack: a name, then its version (tests.v1, docs.v2)"), pack.out)
        assertTrue(pack.out.contains("never overwrites."), pack.out)
    }
}
