package ch.nokillswit.anubis

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Keeps the always-loaded instruction set inside its size budget (Hammurabi's test, ported). `CLAUDE.md` and every doc it imports
 * with an `@path` line are in every session's context; together they must stay under [BUDGET_BYTES] bytes (the promise `CLAUDE.md`
 * makes in its "Cross-cutting conventions" section). The imports are read from `CLAUDE.md` itself, so a new one is counted at once.
 */
class AlwaysLoadedDocsBudgetTest {
    private val root = File(System.getProperty("repo.root"))
    private val claudeMd = File(root, "CLAUDE.md")
    private val imports = claudeMd.readLines().filter { it.startsWith("@") }.map { File(root, it.removePrefix("@").trim()) }

    @Test
    fun `CLAUDE_md imports the testing doc, and every import exists`() {
        assertTrue(File(root, ".claude/docs/testing.md") in imports, "imports: $imports")
        assertTrue(imports.all { it.isFile }, "missing imports: ${imports.filterNot { it.isFile }}")
    }

    @Test
    fun `CLAUDE_md plus its imported docs stay under the always-loaded byte budget`() {
        val files = listOf(claudeMd) + imports
        val sizes = files.associate { it.relativeTo(root).path to it.length() }
        val total = sizes.values.sum()
        assertTrue(
            total < BUDGET_BYTES,
            "the always-loaded set is $total bytes ($sizes), the budget is $BUDGET_BYTES. Measure with `wc -c` over CLAUDE.md and " +
                "its @ imports. Detail belongs in an on-demand doc under .claude/docs/ (read on demand, not imported), leaving a " +
                "one-line pointer here.",
        )
    }

    private companion object {
        const val BUDGET_BYTES = 24_000
    }
}
