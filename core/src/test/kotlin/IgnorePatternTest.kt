package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.IgnoreLine
import ch.nokillswit.anubis.checks.IgnorePattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The subset of `.gitignore` syntax that Anubis understands, and how it matches a directory (DESIGN.md M2-6d, R2 to R4). */
class IgnorePatternTest {
    private fun matches(body: String, path: String): Boolean = IgnorePattern.of(body)!!.matches(path.split('/'))

    @Test
    fun `a body outside the subset is not understood`() {
        val outside = listOf(
            "", "/", "a//b", "//top", "foo**bar", "***", "***/x", "**", "**/", "es\\cape", "[Bb]in", "a[", "tab\tx", "a\u0001b", "a\u007fb",
        )
        for (body in outside) assertNull(IgnorePattern.of(body), "`$body` is not understood")
        assertNull(IgnorePattern.of("a".repeat(IgnorePattern.MAX_CHARS + 1)))
        assertNotNull(IgnorePattern.of("a".repeat(IgnorePattern.MAX_CHARS)))
    }

    @Test
    fun `a double star alone is understood only anchored`() {
        assertNotNull(IgnorePattern.of("/**"))
        assertNotNull(IgnorePattern.of("x/**/**/y/"))
        assertNotNull(IgnorePattern.of("**/cache/"))
    }

    @Test
    fun `a name without a slash matches a directory of that name at any depth`() {
        assertTrue(matches("build", "build"))
        assertTrue(matches("build/", "a/b/build"))
        assertFalse(matches("build", "build/src"))
        assertFalse(matches("build", "builds"))
        assertFalse(matches("build", "Build"))
    }

    @Test
    fun `a pattern with a slash is anchored to the directory of its file, with or without the leading slash`() {
        assertTrue(matches("/top/", "top"))
        assertFalse(matches("/top/", "x/top"))
        assertTrue(matches("a/b/", "a/b"))
        assertFalse(matches("a/b/", "x/a/b"))
        assertFalse(matches("a/b/", "a"))
        assertFalse(matches("a/b/", "a/b/c"))
        assertTrue(matches("x/y", "x/y"))
    }

    @Test
    fun `a double star stands for directories`() {
        assertTrue(matches("**/cache/", "cache"))
        assertTrue(matches("**/cache/", "x/y/cache"))
        assertTrue(matches("a/**/z/", "a/z"))
        assertTrue(matches("a/**/z/", "a/b/c/z"))
        assertFalse(matches("a/**/z/", "b/a/z"))
        assertTrue(matches("x/**/**/y/", "x/y"))
        assertTrue(matches("x/**/**/y/", "x/a/b/y"))
        assertTrue(matches("**/src/**/out/", "a/src/out"))
        assertTrue(matches("**/src/**/out/", "src/b/c/out"))
        assertFalse(matches("**/src/**/out/", "out"))
    }

    @Test
    fun `a last double star stands for one directory or more`() {
        assertTrue(matches("gen/**", "gen/x"))
        assertTrue(matches("gen/**", "gen/x/y"))
        assertFalse(matches("gen/**", "gen"))
        assertTrue(matches("/**", "top"))
        assertTrue(matches("deep/**/", "deep/a"))
        assertFalse(matches("deep/**/", "deep"))
    }

    @Test
    fun `a segment is a glob for one name`() {
        assertTrue(matches("a/*/c/", "a/b/c"))
        assertFalse(matches("a/*/c/", "a/c"))
        assertFalse(matches("a/*/c/", "a/b/b/c"))
        assertTrue(matches("*/b/", "a/b"))
        assertFalse(matches("*/b/", "b"))
        assertFalse(matches("*/b/", "x/a/b"))
    }

    @Test
    fun `a star matches any run of characters, a leading dot too, and a question mark exactly one`() {
        assertTrue(IgnorePattern.glob("*", ""))
        assertTrue(IgnorePattern.glob("*cache", ".eslintcache"))
        assertTrue(IgnorePattern.glob("?x", ".x"))
        assertFalse(IgnorePattern.glob("?x", "x"))
        assertTrue(IgnorePattern.glob("temp*", "temp"))
        assertTrue(IgnorePattern.glob("a*b?c", "axxbyc"))
        assertFalse(IgnorePattern.glob("a*b?c", "axxbc"))
        assertTrue(IgnorePattern.glob("*ab", "aabab"))
        assertFalse(IgnorePattern.glob("*a*b", "xaxc"))
        assertFalse(IgnorePattern.glob("a", "b"))
        assertFalse(IgnorePattern.glob("?", ""))
        assertFalse(IgnorePattern.glob("ab", "abc"))
        assertTrue(matches("*.ntvs*", "a.ntvsx"))
        assertTrue(matches("dir.d/", "dir.d"))
    }

    @Test
    fun `a text is read into the lines that say something, numbered from every line`() {
        val text = "﻿# comment\r\n\r\nbuild/  \r\n!keep/\n  lead/\n#hash/\n[x]/\n!\nlast"
        val lines = IgnoreLine.of(text)
        assertEquals(listOf(3, 4, 5, 7, 8, 9), lines.map { it.number })
        assertEquals(listOf(false, true, false, false, true, false), lines.map { it.negated })
        assertTrue(lines[0].decides(listOf("build")))
        assertFalse(lines[0].decides(listOf("src")))
        assertTrue(lines[1].decides(listOf("keep")), "a negated line is a pattern too")
        assertFalse(lines[1].decides(listOf("anything")))
        assertFalse(lines[2].decides(listOf("lead")), "a leading space is part of the name")
        assertFalse(lines[3].decides(listOf("x")), "a positive line that is not understood decides nothing")
        assertTrue(lines[4].decides(listOf("anything")), "a negated line that is not understood takes everything back")
        assertTrue(lines[5].decides(listOf("last")))
        assertEquals(emptyList(), IgnoreLine.of(""))
    }
}
