package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.IgnoreBounds
import ch.nokillswit.anubis.checks.IgnoredDir
import ch.nokillswit.anubis.checks.PathExcuses
import ch.nokillswit.anubis.checks.RepoPaths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Why an unresolved span is not broken: git ignores a directory on its way, or it is a number pattern a file fits. */
class PathExcusesTest {
    private fun excuses(files: Map<String, String>, links: Map<String, String> = emptyMap()): PathExcuses {
        val tree = MemoryTree(files, links = links)
        return PathExcuses(tree, RepoPaths(tree.files, tree.links), IgnoreBounds())
    }

    private fun segments(path: String) = path.split('/')

    @Test
    fun `a file under an ignored directory that holds nothing is excused, from the doc's directory`() {
        val excuses = excuses(mapOf("web/.gitignore" to "/src/gen/\n", "web/README.md" to "x", "web/src/api/schema.ts" to "x"))
        assertEquals(IgnoredDir("web/src/gen", "web/.gitignore", 1), excuses.ignored("web", segments("src/gen/types.ts"), true))
        assertNull(excuses.ignored("web", segments("src/api/types.ts"), true))
    }

    @Test
    fun `a span with two rootings is excused when either is ignored`() {
        val files = mapOf("web/.gitignore" to "/src/gen/\n", "src/main.kt" to "x", "web/src/main.kt" to "x")
        assertEquals(IgnoredDir("web/src/gen", "web/.gitignore", 1), excuses(files).ignored("web", segments("src/gen/types.ts"), true))
        val both = files + (".gitignore" to "gen/\n")
        assertEquals(IgnoredDir("src/gen", ".gitignore", 1), excuses(both).ignored("web", segments("src/gen/types.ts"), true))
    }

    @Test
    fun `the first rooting whose ignored directory holds something does not stop the other`() {
        val files = mapOf(".gitignore" to "gen/\n", "src/gen/kept.kt" to "x", "web/src/main.kt" to "x", "src/main.kt" to "x")
        assertEquals(IgnoredDir("web/src/gen", ".gitignore", 1), excuses(files).ignored("web", segments("src/gen/types.ts"), true))
        assertNull(excuses(files).ignored("", segments("src/gen/types.ts"), true))
    }

    @Test
    fun `the path is judged by its real directories, through a symlinked directory`() {
        val files = mapOf("web/.gitignore" to "coverage\n", "web/App.tsx" to "x")
        val excuses = excuses(files, mapOf("alias" to "web"))
        assertEquals(IgnoredDir("web/coverage", "web/.gitignore", 1), excuses.ignored("", segments("alias/coverage/x.json"), true))
    }

    @Test
    fun `an ignored directory that holds a file, a symlink or a directory excuses nothing`() {
        val ignore = mapOf("web/.gitignore" to "coverage\n", "web/App.tsx" to "x")
        val span = segments("web/coverage/x.json")
        assertTrue(excuses(ignore).ignored("", span, true) != null)
        assertNull(excuses(ignore + ("web/coverage/.gitkeep" to "")).ignored("", span, true))
        assertNull(excuses(ignore, mapOf("web/coverage/link" to "../App.tsx")).ignored("", span, true))
        assertNull(excuses(ignore + ("web/coverage/sub/y.json" to "x")).ignored("", span, true))
    }

    @Test
    fun `a path through a directory the commit lacks is not excused, under an unanchored or an anchored pattern`() {
        val tree = mapOf("web/App.tsx" to "x", "web/sub/y.ts" to "x")
        val unanchored = excuses(tree + ("web/.gitignore" to "dist\n"))
        assertNull(unanchored.ignored("", segments("web/oldmodule/dist/app.js"), true))
        assertNull(unanchored.ignored("", segments("web/oldmodule/dist"), false))
        assertEquals(IgnoredDir("web/sub/dist", "web/.gitignore", 1), unanchored.ignored("", segments("web/sub/dist/app.js"), true))
        val anchored = excuses(tree + (".gitignore" to "web/**/dist/\n"))
        assertNull(anchored.ignored("", segments("web/oldmodule/dist/app.js"), true))
        assertEquals(IgnoredDir("web/sub/dist", ".gitignore", 1), anchored.ignored("", segments("web/sub/dist/app.js"), true))
    }

    @Test
    fun `a span with an elision excuses nothing`() {
        val files = mapOf("web/.gitignore" to "coverage\n", "web/App.tsx" to "x", "data/format-1.json" to "x")
        val excuses = excuses(files)
        assertNull(excuses.ignored("", listOf("web", "coverage", "…", "x.json"), true))
        assertFalse(excuses.fitsPattern("", listOf("data", "…", "format-N.json")))
    }

    @Test
    fun `a directory span is asked about all its segments, a file span only about its directories`() {
        val files = mapOf("web/.gitignore" to "dist\n", "web/App.tsx" to "x")
        val excuses = excuses(files)
        assertEquals(IgnoredDir("web/dist", "web/.gitignore", 1), excuses.ignored("", segments("web/dist"), false))
        assertNull(excuses.ignored("", segments("web/dist"), true))
        assertNull(excuses.ignored("", segments("web/src"), false))
        assertNull(excuses.ignored("", segments("elsewhere/dist"), false))
    }

    @Test
    fun `a file that fits the number pattern directly in the directory excuses the span`() {
        val files = mapOf("data/format-1.json" to "x", "data/sub/format-7.json" to "x", "other/format-2.json" to "x")
        val excuses = excuses(files, mapOf("data/format-3.json" to "format-1.json", "link/format-4.json" to "../data/format-1.json"))
        assertTrue(excuses.fitsPattern("", segments("data/format-N.json")))
        assertTrue(excuses.fitsPattern("", segments("link/format-N.json")))
        assertFalse(excuses.fitsPattern("", segments("data/sub/format-N.json").dropLast(1) + "version-N.json"))
        assertTrue(excuses.fitsPattern("", segments("data/sub/format-N.json")))
        assertFalse(excuses.fitsPattern("", segments("data/format-N.yaml")))
    }

    @Test
    fun `a fitting file only in a deeper directory, or a name that is no pattern, excuses nothing`() {
        val files = mapOf("data/sub/format-7.json" to "x", "data/Main.kt" to "x", "docs/guide.md" to "x")
        val excuses = excuses(files)
        assertFalse(excuses.fitsPattern("", segments("data/format-N.json")))
        assertFalse(excuses.fitsPattern("", segments("data/versionN.json")))
        assertFalse(excuses.fitsPattern("", segments("data/Gone.kt")))
        assertFalse(excuses.fitsPattern("", segments("elsewhere/format-N.json")))
        assertFalse(excuses.fitsPattern("", emptyList()))
    }

    @Test
    fun `a pattern is tried from the doc's directory, and from the symlink's name`() {
        val files = mapOf("docs/data/format-3.json" to "x", "docs/README.md" to "x", "data/other.json" to "x")
        val excuses = excuses(files)
        assertTrue(excuses.fitsPattern("docs", segments("data/format-N.json")))
        assertFalse(excuses.fitsPattern("", segments("data/format-N.json")))
    }
}
