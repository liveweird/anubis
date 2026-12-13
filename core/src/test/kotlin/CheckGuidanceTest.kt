package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.KotlinFunctions
import ch.nokillswit.anubis.checks.ScriptFunctions
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckGuidance
import ch.nokillswit.anubis.model.CheckId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The "how to comply" text of each check: shipped for every check of the catalog, and shaped so that a page and a terminal can show it. */
class CheckGuidanceTest {
    private val checks = Catalog.measures().keys.toList()

    private fun text(id: CheckId): String = checkNotNull(CheckGuidance.of(id)) { "no guidance for $id" }

    @Test
    fun `every check of the catalog has a text, and every text is a check of the catalog`() {
        checks.forEach { assertTrue(text(it).isNotBlank(), "$it has a blank text") }
        assertEquals(checks.map { it.value }.sorted(), CheckGuidance.ids().map { it.value })
        assertNull(CheckGuidance.of(CheckId("no-such-check")))
    }

    @Test
    fun `a text is at most 3,000 bytes and has no heading above the third level`() {
        checks.forEach { id ->
            val text = text(id)
            assertTrue(text.toByteArray().size <= CheckGuidance.MAX_BYTES, "$id is ${text.toByteArray().size} bytes")
            assertTrue(text.endsWith("\n") && !text.startsWith("\n"), "$id does not start and end as a file of text")
            headings(text).forEach { assertTrue(it.startsWith("### "), "$id has a heading that is not of the third level: $it") }
        }
    }

    @Test
    fun `a text says what the check reads, how to keep its measurements and when it cannot measure`() {
        checks.forEach { id ->
            val headings = headings(text(id))
            assertEquals(3, headings.size, "$id: $headings")
            assertTrue(headings[0].startsWith("### What Anubis reads"), "$id: ${headings[0]}")
            assertTrue(headings[1].startsWith("### How to keep"), "$id: ${headings[1]}")
            assertTrue(headings[2].startsWith("### When it cannot measure"), "$id: ${headings[2]}")
        }
    }

    @Test
    fun `the limits the function texts name are the checks' own`() {
        assertTrue("over ${KotlinFunctions.MAX_LINES} lines" in text(KotlinFunctions.ID))
        assertTrue("over ${KotlinFunctions.MAX_DECISIONS} decision points" in text(KotlinFunctions.ID))
        assertTrue("over ${ScriptFunctions.MAX_LINES} lines" in text(ScriptFunctions.ID))
        assertTrue("over ${ScriptFunctions.MAX_DECISIONS} decision points" in text(ScriptFunctions.ID))
    }

    @Test
    fun `a file of the jar's guidance is read, and one it does not have is none`() {
        assertEquals(CheckGuidance.of(CheckId("coverage")), CheckGuidance.resource("coverage.markdown"))
        assertNull(CheckGuidance.resource("nothing.markdown"))
    }

    @Test
    fun `an index with a missing text, a name that is no check id or no index at all is refused`() {
        val texts = mapOf("index" to "ci-durations\n\n", "ci-durations.markdown" to "A text.\n")
        assertEquals(mapOf(CheckId("ci-durations") to "A text.\n"), CheckGuidance.load(texts::get))
        assertNotNull(assertFailsWith<IllegalStateException> { CheckGuidance.load { null } }.message)
        assertFailsWith<IllegalStateException> { CheckGuidance.load((texts - "ci-durations.markdown")::get) }
        assertFailsWith<IllegalArgumentException> { CheckGuidance.load((texts + ("index" to "Not A Check\n"))::get) }
    }

    /** The heading lines of [text], outside fenced code blocks. */
    private fun headings(text: String): List<String> {
        var fenced = false
        return text.lines().filter { line ->
            if (line.trimStart().startsWith("```")) fenced = !fenced
            !fenced && line.startsWith("#")
        }
    }
}
