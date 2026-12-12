package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.ThresholdResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelTest {
    private fun refused(block: () -> Unit): String = assertFailsWith<IllegalArgumentException> { block() }.message.orEmpty()

    @Test
    fun `check and pack ids follow the contract grammar`() {
        listOf("tests.v1", "buildtime.v0", "doc.links-resolve", "suppressions_count", "0", "a".repeat(64)).forEach {
            assertEquals(it, CheckId(it).value)
            assertEquals(it, CheckId.parse(it).toString())
            assertEquals(it, PackId(it).value)
            assertEquals(it, PackId.parse(it).toString())
        }
        listOf("", "Tests.v1", ".tests", "-tests", "_tests", "tests v1", "tests/v1", "tëst", "a".repeat(65)).forEach {
            assertNull(CheckId.parse(it), "'$it' should not parse")
            assertNull(PackId.parse(it), "'$it' should not parse")
        }
        assertEquals("a check id must match ^[a-z0-9][a-z0-9._-]{0,63}$ (conformance/v1 §5.1)", refused { CheckId("Tests") })
        assertEquals("a pack id must match ^[a-z0-9][a-z0-9._-]{0,63}$ (conformance/v1 §5.1)", refused { PackId("Tests") })
    }

    @Test
    fun `a measurement needs a name, a finite value and a unit`() {
        assertEquals(98.85, Measurement("line_pct", 98.85, "%", Direction.HIGHER_IS_BETTER).value)
        assertEquals("a measurement name must match ^[a-z0-9][a-z0-9_]{0,63}$", refused { measurement("line-pct", 1.0) })
        assertEquals("measurement x is not a finite number", refused { measurement("x", Double.NaN) })
        assertEquals("measurement x is not a finite number", refused { measurement("x", Double.POSITIVE_INFINITY) })
        assertEquals(
            "the unit of measurement x must match ^[a-z%][a-z0-9_/%]{0,15}$",
            refused { Measurement("x", 1.0, "Seconds", Direction.LOWER_IS_BETTER) },
        )
        assertEquals("coverage.line_pct", MeasurementRef(CheckId("coverage"), "line_pct").toString())
        assertEquals("a measurement name must match ^[a-z0-9][a-z0-9_]{0,63}$", refused { MeasurementRef(CheckId("c"), "Line") })
    }

    @Test
    fun `a finding is located and one line`() {
        assertEquals("docs/a.md:3: broken link", Finding("docs/a.md", 3, Severity.LOW, "broken link").toString())
        assertEquals("build.gradle.kts: no floor", Finding("build.gradle.kts", null, Severity.HIGH, "no floor").toString())
        assertEquals("a finding needs a path", refused { Finding(" ", null, Severity.LOW, "m") })
        assertEquals("a finding's line is 1-based", refused { Finding("a", 0, Severity.LOW, "m") })
        assertEquals("a finding's message is not blank", refused { Finding("a", 1, Severity.LOW, " ") })
        assertEquals("a finding's message is not blank", refused { Finding("a", 1, Severity.LOW, "\u0000\n\u001b") })
    }

    @Test
    fun `a finding is made plain when it is built, whatever the repo's text held`() {
        // Every control character is a space: the line breaks, NUL, ESC, DEL, C1 and the Unicode separators.
        assertEquals("one two", Finding("a", 1, Severity.LOW, "one\ntwo").message)
        assertEquals("a b c d e f g", Finding("a", 1, Severity.LOW, "a\u0000b\u001bc\rd\u007fe\u0085f\u2028g").message)
        assertEquals(" [31mx", Finding("a", 1, Severity.LOW, "\u001b[31mx").message)
        assertEquals("dir x/package.json", Finding("dir\u0000x/package.json", null, Severity.LOW, "m").path)
        assertEquals(Finding("a b", 1, Severity.LOW, "m n"), Finding("a\nb", 1, Severity.LOW, "m\tn"))
        // A long message is cut at 500 characters with an ellipsis, and a surrogate pair is never split.
        val long = Finding("a", 1, Severity.LOW, "x".repeat(501)).message
        assertEquals("x".repeat(499) + "…", long)
        assertEquals("x".repeat(500), Finding("a", 1, Severity.LOW, "x".repeat(500)).message)
        val pair = Finding("a", 1, Severity.LOW, "x".repeat(498) + "\uD83D\uDE00" + "y".repeat(10)).message
        assertEquals("x".repeat(498) + "…", pair)
        assertEquals(500, Finding("a", 1, Severity.LOW, "x".repeat(497) + "\uD83D\uDE00" + "y".repeat(10)).message.length)
    }

    @Test
    fun `a bound's margin is positive inside it and negative outside`() {
        assertEquals(2.0, Bound.AtLeast(90.0).margin(92.0))
        assertEquals(-5.0, Bound.AtLeast(90.0).margin(85.0))
        assertEquals(40.0, Bound.AtMost(540.0).margin(500.0))
        assertEquals(-60.0, Bound.AtMost(540.0).margin(600.0))
        assertEquals("c.n >= 90", atLeast("c", "n", 90.0).toString())
        assertEquals("c.n <= 12.5", atMost("c", "n", 12.5).toString())
        assertEquals(Bound.Kind.AT_LEAST, Bound.AtLeast(1.0).kind)
        assertEquals(Bound.Kind.AT_MOST, Bound.AtMost(1.0).kind)
        assertEquals("a bound's limit must be a finite number", refused { Bound.AtLeast(Double.NaN) })
        assertEquals("a bound's limit must be a finite number", refused { Bound.AtMost(Double.POSITIVE_INFINITY) })
    }

    @Test
    fun `a threshold result derives its margin and outcome from the value`() {
        val threshold = atLeast("c", "n", 90.0)
        assertEquals(ThresholdOutcome.HOLDS, ThresholdResult(threshold, 90.0).outcome)
        assertEquals(0.0, ThresholdResult(threshold, 90.0).margin)
        assertEquals(ThresholdOutcome.BREAKS, ThresholdResult(threshold, 89.5).outcome)
        assertEquals(ThresholdOutcome.UNMEASURED, ThresholdResult(threshold, null).outcome)
        assertNull(ThresholdResult(threshold, null).margin)
    }

    @Test
    fun `a check outcome names each measurement once and its error in one line`() {
        val failed = CheckOutcome.failed("no token", Provenance("github-api", "2022-11-28"))
        assertEquals("no token", failed.error)
        assertEquals(Provenance("github-api", "2022-11-28"), failed.provenance)
        val twice = listOf(measurement("n", 1.0), measurement("n", 2.0))
        assertEquals("a check outcome names a measurement twice", refused { CheckOutcome(twice) })
        assertEquals("a check error is one non-blank line", refused { CheckOutcome.failed(" ") })
        assertEquals("a check error is one non-blank line", refused { CheckOutcome(emptyList(), error = "a\nb") })
        // Built by `failed`, a reason is made plain first: a line break is a space, so it is one line.
        assertEquals("a b", CheckOutcome.failed("a\nb").error)
    }

    @Test
    fun `a check result yields no measurement when the check failed`() {
        val ok = CheckResult(CheckId("c"), CheckOutcome(listOf(measurement("n", 1.0))), 5)
        assertEquals(1.0, ok.measurement("n")?.value)
        assertNull(ok.measurement("other"))
        val failed = CheckResult(CheckId("c"), CheckOutcome(listOf(measurement("n", 1.0)), error = "partial"), 5)
        assertNull(failed.measurement("n"))
    }

    @Test
    fun `a run id is printable ASCII without spaces, up to 128 characters`() {
        assertEquals("anubis-1", RunId("anubis-1").toString())
        RunId("x".repeat(128))
        listOf("", "x".repeat(129), "a b", "ä", "tab\t").forEach {
            assertEquals("a run id is 1–128 printable ASCII characters, no space", refused { RunId(it) })
        }
    }

    @Test
    fun `a message is cut before its characters are made plain, so that a huge one costs the limit, not its length`() {
        val huge = "x".repeat(20_000_000) + "\u0000"
        val started = System.nanoTime()
        val message = Finding("a", 1, Severity.LOW, huge).message
        val millis = (System.nanoTime() - started) / 1_000_000
        assertEquals("x".repeat(499) + "…", message)
        // Mapping all 20 million characters takes seconds; the margin keeps a loaded CI runner from failing the cut.
        assertTrue(millis < 2000, "$millis ms")
        // A control character before the cut is a space and one after it is gone with the rest.
        assertEquals("a b" + "x".repeat(496) + "…", Finding("p", 1, Severity.LOW, "a\u0000b" + "x".repeat(600) + "\u0007").message)
    }
}
