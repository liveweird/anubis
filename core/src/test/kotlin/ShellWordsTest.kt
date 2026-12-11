package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ShellWords
import kotlin.test.Test
import kotlin.test.assertEquals

/** A line split into words the way a shell does, and a word with its quotes taken off. */
class ShellWordsTest {
    @Test
    fun `whitespace separates words except inside quotes, and an escape takes the next character along`() {
        assertEquals(listOf("RUN", "echo", "\"a <<EOF b\"", "'c d'"), ShellWords.split("RUN echo \"a <<EOF b\" 'c d'"))
        assertEquals(emptyList(), ShellWords.split("  \t "))
        assertEquals(listOf("a\\ b", "c"), ShellWords.split("a\\ b c"))
        assertEquals(listOf("'a\\'", "b"), ShellWords.split("'a\\' b"))
        assertEquals(listOf("\"a\\\" b\"", "c"), ShellWords.split("\"a\\\" b\" c"))
        assertEquals(listOf("abc\\"), ShellWords.split("abc\\"))
        assertEquals(listOf("\"open end x"), ShellWords.split("\"open end x"))
        assertEquals(listOf("a'b c'd", "e"), ShellWords.split("a'b c'd e"))
    }

    @Test
    fun `a word's quotes are removed and its escapes taken, except inside single quotes`() {
        assertEquals("a bcd", ShellWords.unquote("\"a b\"c'd'"))
        assertEquals("a b", ShellWords.unquote("a\\ b"))
        assertEquals("a\\b", ShellWords.unquote("'a\\b'"))
        assertEquals("a\\", ShellWords.unquote("a\\"))
        assertEquals("a\"b", ShellWords.unquote("\"a\\\"b\""))
        assertEquals("", ShellWords.unquote("\"\""))
    }
}
