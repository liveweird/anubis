package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ParameterNames
import kotlin.test.Test
import kotlin.test.assertEquals

/** Whether a `:` follows a parameter's name, read backwards from the colon. */
class ParameterNamesTest {
    /** The answer for the first `:` of [code]. */
    private fun precede(code: String, pattern: Boolean = false) = ParameterNames.precede(code, code.indexOf(':'), pattern)

    @Test
    fun `a name right after a parenthesis, a comma, a spread or a modifier is a parameter's`() {
        val codes = listOf("(a: T", "(x, a: T", "(x,\n  a: T", "(...a: T", "(private a: T", "(a ?: T", "(a\n  : T")
        assertEquals(codes.map { true }, codes.map { precede(it) })
    }

    @Test
    fun `a name after anything else, or no name, is not`() {
        val codes = listOf("<p>Tags: x", "(foo a: T", "(+a: T", ")  : T", "(: T")
        assertEquals(codes.map { false }, codes.map { precede(it) })
    }

    @Test
    fun `a colon or a name or a question mark at the very start has nothing before it`() {
        val codes = listOf(": x", "?:", "a:")
        assertEquals(codes.map { false }, codes.map { precede(it) })
    }

    @Test
    fun `a bracket right before the colon is a parameter's pattern when the caller says so`() {
        val codes = listOf("({a}: T", "([a]: T")
        assertEquals(codes.map { true }, codes.map { precede(it, pattern = true) })
        assertEquals(codes.map { false }, codes.map { precede(it) })
    }
}
