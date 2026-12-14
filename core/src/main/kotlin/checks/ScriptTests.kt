package ch.nokillswit.anubis.checks

/**
 * The tests a TypeScript or JavaScript test file declares (DESIGN.md M2-5c), read from its code alone ([ScriptCode.mask]: a
 * comment, the text of a string or a template and a regular expression are none): one for every call of a bare `it` or `test`
 * (`it(…)`, `test(…)`: vitest, `node:test`, Playwright), and one for every `it.each` or `test.each`, whatever its table holds.
 * `describe`, `test.describe`, `test.step` and the hooks declare none, and a member is no test (`t.test(…)`).
 *
 * Known errors, accepted: `it.skip`, `it.only`, `it.todo`, `it.concurrent`, `test.fixme` and the like are not counted; a call with
 * a blank or a type argument before its `(` is not; a test made in a loop or by a helper counts as often as it is written; a
 * function of the file's own that is named `it` or `test` counts where it is declared and where it is called.
 */
internal object ScriptTests {
    private val CALLEES = listOf("it", "test")
    private const val EACH = ".each"

    /** The tests [code] declares ([code] is a file after [ScriptCode.mask]). Linear: every character is read once, as a name or not. */
    fun count(code: String): Int {
        var found = 0
        var at = 0
        while (at < code.length) {
            val end = nameEnd(code, at)
            if (end > at && declares(code, at, end)) found++
            at = maxOf(end, at + 1)
        }
        return found
    }

    /** Where the name that starts at [from] ends: [from] itself when no name starts there. */
    private fun nameEnd(code: String, from: Int): Int {
        var i = from
        while (i < code.length && isNamePart(code[i])) i++
        return i
    }

    private fun isNamePart(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'

    /** Whether the name from [from] to [end] is a bare `it` or `test` (no `.` before it) with `(` or `.each` right after it. */
    private fun declares(code: String, from: Int, end: Int): Boolean {
        val callee = CALLEES.any { it.length == end - from && code.startsWith(it, from) }
        val called = code.startsWith("(", end) || code.startsWith(EACH, end)
        return callee && !code.startsWith(".", from - 1) && called
    }
}
