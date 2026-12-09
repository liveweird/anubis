package ch.nokillswit.anubis.checks

/**
 * Whether a `:` in a TypeScript `(…)` annotates a parameter (DESIGN.md M2-6b), or is only text there: `<p>Tags: {…}</p>` in a
 * `return (…)` has a `:` after an identifier too. Told from the code before the `:`, read backwards: a parameter name (an optional
 * `?` allowed) stands right after a `(`, a `,`, a `...` or a modifier (`private`, `readonly`…), and a destructured parameter is the
 * bracket that closed last when it opened right after a `(` or a `,`. Each colon reads back over the blanks and the one name before
 * it, which no other colon reads, so all of them together are linear in the file.
 */
internal object ParameterNames {
    private val MODIFIERS = setOf("public", "private", "protected", "readonly", "override")

    /** Whether the `:` at [colonAt] of [code] follows a parameter's name, or a destructured parameter when [pattern] says so. */
    fun precede(code: String, colonAt: Int, pattern: Boolean): Boolean {
        var i = skipBlanks(code, colonAt - 1)
        if (i >= 0 && code[i] == '?') i = skipBlanks(code, i - 1)
        return when {
            i < 0 -> false
            code[i] == '}' || code[i] == ']' -> pattern
            !isWordPart(code[i]) -> false
            else -> startsParameter(code, i)
        }
    }

    /** Whether the name that ends at [end] follows a `(`, a `,`, a `...` or a modifier. */
    private fun startsParameter(code: String, end: Int): Boolean {
        val start = wordStart(code, end)
        val before = skipBlanks(code, start - 1)
        return before >= 0 && (code[before] in "(,." || (isWordPart(code[before]) && modifier(code, before)))
    }

    private fun modifier(code: String, end: Int) = code.substring(wordStart(code, end), end + 1) in MODIFIERS

    private fun wordStart(code: String, end: Int): Int {
        var start = end
        while (start > 0 && isWordPart(code[start - 1])) start--
        return start
    }

    /** The offset of the last character at or before [from] that is no blank, or -1. */
    private fun skipBlanks(code: String, from: Int): Int {
        var i = from
        while (i >= 0 && code[i].isWhitespace()) i--
        return i
    }
}
