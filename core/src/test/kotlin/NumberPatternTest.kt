package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.NumberPattern
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A file name with the placeholder `N` (DESIGN.md M2-6d, rule P). */
class NumberPatternTest {
    private fun fits(name: String, candidate: String) = NumberPattern.of(name)!!.matches(candidate)

    @Test
    fun `a name is a pattern only when a token is exactly N`() {
        for (name in listOf("Main.kt", "fooN.kt", "Nfoo.kt", "NN.json", "n.json", "", "---")) assertNull(NumberPattern.of(name), name)
        val patterns = listOf("N.json", "format-N.json", "v_N.tar.gz", "a+N@b.json", "N", "a~N.json", "a:N.json", "caf\u00e9-N.json")
        for (name in patterns) assertTrue(NumberPattern.of(name) != null, name)
    }

    @Test
    fun `a candidate fits when digits stand in place of the N`() {
        assertTrue(fits("format-N.json", "format-1.json"))
        assertTrue(fits("format-N.json", "format-0042.json"))
        assertTrue(fits("N.json", "7.json"))
        assertTrue(fits("v_N.tar.gz", "v_12.tar.gz"))
        assertTrue(fits("a+N@b.json", "a+3@b.json"))
        assertTrue(fits("v-N-N.json", "v-1-22.json"))
        assertTrue(fits("log-N", "log-9"))
        assertTrue(fits("v2-N.json", "v2-5.json"))
    }

    @Test
    fun `a candidate that is anything else does not fit`() {
        assertFalse(fits("format-N.json", "format-.json"))
        assertFalse(fits("format-N.json", "format-1x.json"))
        assertFalse(fits("format-N.json", "format-N.json"))
        assertFalse(fits("format-N.json", "format-1.json.bak"))
        assertFalse(fits("format-N.json", "Format-1.json"))
        assertFalse(fits("format-N.json", "format-١.json"))
        assertFalse(fits("format-N.json", "format-1"))
        assertFalse(fits("format-N.json", "xformat-1.json"))
        assertFalse(fits("v-N-N.json", "v-1.json"))
        assertFalse(fits("log-N", "log-9x"))
    }
}
