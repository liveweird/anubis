package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.RepoPaths
import ch.nokillswit.anubis.model.RepoFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** How a reference resolves against a repo's files. */
class RepoPathsTest {
    private val paths = RepoPaths(
        listOf(
            "CLAUDE.md", "README.md", "src/main/kotlin/Main.kt", "src/main/kotlin/util/Text.kt", "docs/guide.md", "docs/assets/logo.png",
            "web/src/App.tsx", "web/build/out.js", "gradle/libs.versions.toml",
        ).map { RepoFile(it, it.length.toLong()) },
    )

    private fun link(dir: String, path: String) = paths.link(dir, path)?.let { it.holds to it.file?.path }

    private fun span(dir: String, text: String, claimsFile: Boolean = !text.endsWith("/")) =
        paths.span(dir, text.split('/').filter { it.isNotEmpty() }, claimsFile)?.let { it.holds to it.file?.path }

    @Test
    fun `a target is normalized from the directory of its document, or from the root`() {
        assertEquals(listOf("docs", "guide.md"), paths.normalize("docs", "guide.md"))
        assertEquals(listOf("docs", "guide.md"), paths.normalize("", "docs//./guide.md"))
        assertEquals(listOf("README.md"), paths.normalize("docs", "../README.md"))
        assertEquals(listOf("README.md"), paths.normalize("docs/assets", "/README.md"))
        assertEquals(emptyList(), paths.normalize("docs", ".."))
        assertNull(paths.normalize("docs", "../../README.md"))
        assertNull(paths.normalize("", ".."))
    }

    @Test
    fun `a file is found by its target from a directory, and a directory is no file`() {
        assertEquals("docs/guide.md", paths.fileAt("docs", "guide.md")?.path)
        assertEquals("CLAUDE.md", paths.fileAt("docs", "../CLAUDE.md")?.path)
        assertNull(paths.fileAt("docs", "assets"))
        assertNull(paths.fileAt("docs", "../../CLAUDE.md"))
        assertNull(paths.fileAt("", "nothing.md"))
        assertEquals("CLAUDE.md", paths.file("CLAUDE.md")?.path)
        assertNull(paths.file("docs"))
    }

    @Test
    fun `a link holds when it names a file, a directory or the root, from the doc's directory`() {
        assertEquals(true to null, link("", "docs"))
        assertEquals(true to null, link("docs", "assets/"))
        assertEquals(true to null, link("docs", ".."))
        assertEquals(true to null, link("", "."))
        assertEquals(true to null, link("docs", "../src/main/kotlin"))
        assertEquals(true to null, link("docs", "/web/src"))
    }

    @Test
    fun `a link is broken when it names nothing, and when it leaves the repo, but not when it goes through somebody else's code`() {
        assertEquals(false to null, link("", "docs/gone.md"))
        assertEquals(false to null, link("docs", "guide.md/x"))
        assertEquals(false to null, link("docs", "../../README.md"))
        assertNull(link("", "web/node_modules/x/index.js"))
        assertNull(link("web", "build/missing.js"))
        assertNull(link("", ".gradle/caches/x"))
    }

    @Test
    fun `a span rooted in the repo resolves to a file, a directory, or nothing`() {
        assertEquals(true to "src/main/kotlin/Main.kt", span("", "src/main/kotlin/Main.kt"))
        assertEquals(true to "src/main/kotlin/Main.kt", span("docs", "src/main/kotlin/Main.kt"))
        assertEquals(true to null, span("", "src/main/kotlin"))
        assertEquals(true to null, span("", "src/"))
        assertEquals(false to null, span("", "src/main/kotlin/Gone.kt"))
        assertEquals(false to null, span("docs", "src/main/kotlin/Gone.kt"))
    }

    @Test
    fun `a span is tried from the doc's directory when its first segment is an entry there`() {
        assertEquals(true to "docs/assets/logo.png", span("docs", "assets/logo.png"))
        assertEquals(false to null, span("docs", "assets/missing.png"))
        assertNull(span("", "assets/logo.png"))
        assertNull(span("web", "assets/logo.png"))
        assertEquals(true to "web/src/App.tsx", span("web", "src/App.tsx"))
        assertEquals(true to "src/main/kotlin/Main.kt", span("web", "src/main/kotlin/Main.kt"), "the root comes first")
        assertEquals(false to null, span("web", "src/Missing.tsx"), "an entry at both places, found at neither")
    }

    @Test
    fun `a span whose first segment is nowhere is not ours`() {
        assertNull(span("", "elsewhere/Foo.kt"))
        assertNull(span("docs", "elsewhere/Foo.kt"))
        assertNull(span("deep/dir", "other/Foo.kt"))
    }

    @Test
    fun `an unresolved span that names no file, or goes through foreign code, is not counted`() {
        assertNull(span("", "src/gone/"))
        assertNull(span("", "src/main/nothing", claimsFile = false))
        assertNull(span("", "web/build/assets/app.js"))
        assertNull(span("", "web/node_modules/x/y.js"))
        assertNull(span("", "src/.gradle/x.bin"))
    }

    @Test
    fun `an elision stands for zero, one or several directories`() {
        assertEquals(true to null, span("", "src/…/Main.kt"))
        assertEquals(true to null, span("", "src/…/Text.kt"))
        assertEquals(true to null, span("", "src/…/kotlin/…/Text.kt"))
        assertEquals(true to null, span("", "gradle/…/libs.versions.toml"))
        assertEquals(true to null, span("", "docs/…/logo.png"))
        assertEquals(false to null, span("", "src/…/Gone.kt"))
        assertEquals(false to null, span("", "web/…/Main.kt"))
        assertEquals(true to null, span("", "src/…/util"), "a directory at the end of an elision")
        assertEquals(true to null, span("docs", "assets/…/logo.png"))
    }

    @Test
    fun `an elision matches literally, never as a pattern`() {
        val odd = RepoPaths(listOf(RepoFile("a.b/zz.kt", 1), RepoFile("axb/e.kt", 1), RepoFile("a.b/c+d/g.kt", 1)))
        assertEquals(false to null, odd.span("", listOf("a.b", "…", "e.kt"), true)?.let { it.holds to it.file?.path })
        assertEquals(true to null, odd.span("", listOf("a.b", "…", "g.kt"), true)?.let { it.holds to it.file?.path })
    }
}
