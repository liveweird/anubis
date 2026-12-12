package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CiFacts
import ch.nokillswit.anubis.model.DocsFacts
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.GradleFacts
import ch.nokillswit.anubis.model.RepoFacts
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.plainText
import ch.nokillswit.anubis.report.FactsReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** What a repo's text is made before it reaches a terminal, a log, a report or the store. */
class PlainTextTest {
    @Test
    fun `controls, line separators and format characters are spaces, and ordinary text is left as it is`() {
        val spaces = listOf(
            "\u0000", "\u0007", "\u001b", "\u007f", "\u0085", "\u009f", "\n", "\r", "\t", "\u2028", "\u2029",
            // Format characters (Cf): bidirectional controls, zero-width, joiners, the soft hyphen, the BOM, the word joiner.
            "\u202A", "\u202B", "\u202C", "\u202D", "\u202E", "\u2066", "\u2067", "\u2068", "\u2069", "\u200E", "\u200F", "\u200B",
            "\u200C",
            "\u200D", "\u2060", "\u00AD", "\uFEFF", "\u061C",
            // Tag characters of the supplementary planes (U+E0041 is a surrogate pair), where text can be hidden.
            "\uDB40\uDC41", "\uDB40\uDC7F",
        )
        spaces.forEach { assertEquals("a b", plainText("a${it}b"), "U+" + it.codePointAt(0).toString(16)) }
        val kept = listOf("compose.yaml", "ops/compose.dev.yaml", "é ü ß ł", "日本語", "😀 emoji", "a\uD800b", "services: [a, b] # c")
        kept.forEach { assertEquals(it, plainText(it)) }
        assertEquals("", plainText(""))
    }

    @Test
    fun `a finding, a check's error and the facts report are plain, bidirectional marks and zero-width characters included`() {
        assertEquals("a b/c d", Finding("a\u202Eb/c\u200Bd", 1, Severity.LOW, "m").path)
        assertEquals("node 1 gnp.exe", Finding("a", 1, Severity.LOW, "node 1\u202Egnp.exe").message)
        val error = CheckOutcome.failed("evil\u001b[2J\u0007\u202E/compose.yaml is over the bound").error.orEmpty()
        assertFalse(error.any { it < ' ' || it == '\u202E' })
        assertEquals("evil [2J  /compose.yaml: x", CheckOutcome.failed("evil\u001b[2J\u0007\u202E/compose.yaml: x").error)
        val facts = RepoFacts(
            traits = emptySet(),
            languages = emptyMap(),
            gradle = GradleFacts(emptyList(), null),
            npm = emptyList(),
            openApiSpecs = emptyList(),
            e2e = emptyList(),
            docs = DocsFacts(claudeMd = false, readme = false, claudeDocs = emptyList(), markdownFiles = 0),
            ci = CiFacts(emptyList(), budgets = false, dependabot = false),
            dockerfiles = listOf("a\u001b]0;owned\u0007/Dockerfile"),
            composeFiles = listOf("b\u202E/compose.yaml"),
        )
        val report = FactsReport.render(RepoRef.of("/src/flow"), facts)
        assertEquals(
            listOf("  docker    a ]0;owned /Dockerfile", "  compose   b /compose.yaml"),
            report.lines().filter { it.startsWith("  docker") || it.startsWith("  compose") },
        )
    }
}
