package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckGuidance
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.git.Git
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
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Threshold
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

/**
 * `anubis try` prints a check's "how to comply" text after the report when a bound is broken, unmeasured or the check failed
 * (0.43.0), over a catalog of two checks: one with a shipped text (the id of a real check) and one without.
 */
class TryGuidanceTest {
    private val tmp: Path = Files.createTempDirectory("anubis-try-guidance")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    /** Measures the length of the repo's name; a repo named `broken` cannot be measured. */
    private class NameLength(override val id: CheckId, override val measures: Set<String>) : Check {
        override val kind = CheckKind.SCRIPT

        override fun run(context: CheckContext): CheckOutcome = if (context.repo.name == "broken") {
            CheckOutcome.failed("cannot measure a broken repo")
        } else {
            val chars = Measurement("chars", context.repo.name.length.toDouble(), "count", Direction.LOWER_IS_BETTER)
            CheckOutcome(listOf(chars), emptyList(), Provenance("ruler", "1.0"))
        }
    }

    private val guided = CheckId("suppressions")
    private val plain = CheckId("name-length")

    private fun pack(id: String, check: CheckId) = Pack(
        PackId(id),
        "naming",
        PackStatus.AVAILABLE,
        listOf(check),
        listOf(Threshold(MeasurementRef(check, "chars"), Bound.AtMost(5.0))),
    )

    private val clock = Clock.fixed(Instant.parse("2026-12-13T18:00:00Z"), ZoneOffset.UTC)

    private val environment = Environment(
        catalog = Catalog(
            listOf(pack("guided.v1", guided), pack("plain.v1", plain)),
            listOf(NameLength(guided, setOf("chars")), NameLength(plain, setOf("chars"))),
        ),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = clock,
        newRunId = { RunId("test-run") },
        stacks = Stacks(toadie = { _, _ -> error("no Toadie in these tests") }, store = { error("no store in these tests") }),
        workspace = { GitWorkspace(tmp.resolve("workspace"), Git.hermetic(), clock) },
    )

    private data class Result(val code: Int, val out: String)

    private fun anubis(vararg args: String): Result {
        val out = StringBuilder()
        return Result(run(args.toList(), out, StringBuilder(), environment), out.toString())
    }

    private val block = "\nHow to comply with suppressions:\n\n${checkNotNull(CheckGuidance.of(CheckId("suppressions"))).trimEnd()}\n"

    @Test
    fun `a pack that fails prints the text of the check behind the broken bound, after the report`() {
        val fail = anubis("try", "guided.v1", "--repo", "/src/toolong")
        assertEquals(ExitCode.FAIL, fail.code)
        assertTrue(fail.out.contains("toolong  guided.v1  FAIL"), fail.out)
        assertTrue(fail.out.endsWith("1 result(s): 0 PASS · 1 FAIL · 0 ERROR\n$block"), fail.out)
        assertEquals(1, Regex("How to comply with").findAll(fail.out).count())
    }

    @Test
    fun `a pack that passes prints no text`() {
        val pass = anubis("try", "guided.v1", "--repo", "/src/abc")
        assertEquals(ExitCode.OK, pass.code)
        assertTrue("How to comply" !in pass.out, pass.out)
    }

    @Test
    fun `a check that failed to measure prints its text once, even with an unmeasured threshold on it`() {
        val broken = anubis("try", "guided.v1", "--repo", "/src/broken")
        assertEquals(ExitCode.ERROR, broken.code)
        assertTrue("UNMEASURED  suppressions.chars <= 5  (no value)" in broken.out, broken.out)
        assertTrue(broken.out.endsWith(block), broken.out)
        assertEquals(1, Regex("How to comply with").findAll(broken.out).count())
    }

    @Test
    fun `a check that has no shipped text prints none`() {
        val fail = anubis("try", "plain.v1", "--repo", "/src/toolong")
        assertEquals(ExitCode.FAIL, fail.code)
        assertTrue("How to comply" !in fail.out, fail.out)
    }

    @Test
    fun `a check tried on its own prints its text only when it could not measure`() {
        val measured = anubis("try", "suppressions", "--repo", "/src/toolong")
        assertEquals(ExitCode.OK, measured.code)
        assertTrue("How to comply" !in measured.out, measured.out)

        val broken = anubis("try", "suppressions", "--repo", "/src/broken")
        assertEquals(ExitCode.ERROR, broken.code)
        assertTrue("  could not measure: cannot measure a broken repo\n" in broken.out, broken.out)
        assertTrue(broken.out.endsWith(block), broken.out)

        val plainBroken = anubis("try", "name-length", "--repo", "/src/broken")
        assertEquals(ExitCode.ERROR, plainBroken.code)
        assertTrue("How to comply" !in plainBroken.out, plainBroken.out)
    }
}
