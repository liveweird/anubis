package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.Followed
import ch.nokillswit.anubis.checks.RepoPaths
import ch.nokillswit.anubis.model.RepoFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
        assertEquals("docs/guide.md", paths.followAt("docs", "guide.md").file?.path)
        assertEquals("CLAUDE.md", paths.followAt("docs", "../CLAUDE.md").file?.path)
        assertNull(paths.followAt("docs", "assets").file)
        assertNull(paths.followAt("docs", "../../CLAUDE.md").file)
        assertNull(paths.followAt("", "nothing.md").file)
        assertEquals("CLAUDE.md", paths.follow("CLAUDE.md").file?.path)
        assertEquals(Followed(null), paths.follow("docs"))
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
    fun `the rootings of a span are the root, the doc's directory, both or none`() {
        assertEquals(listOf(listOf("src", "main", "Gone.kt")), paths.rootings("", listOf("src", "main", "Gone.kt")))
        assertEquals(listOf(listOf("docs", "assets", "x.png")), paths.rootings("docs", listOf("assets", "x.png")))
        assertEquals(
            listOf(listOf("src", "App.tsx"), listOf("web", "src", "App.tsx")),
            paths.rootings("web", listOf("src", "App.tsx")),
        )
        assertNull(paths.rootings("docs", listOf("elsewhere", "Foo.kt")))
        assertNull(paths.rootings("", emptyList()))
    }

    @Test
    fun `the rootings follow a symlinked directory, stop at an elision, and refuse what cannot be followed or is too deep`() {
        assertEquals(listOf(listOf("shared", "gone.md")), linked.rootings("", listOf("shared-link", "gone.md")))
        assertEquals(listOf(listOf("shared", "…", "x.md")), linked.rootings("", listOf("deep-link", "…", "x.md")))
        assertNull(linked.rootings("", listOf("outside-link", "x.md")))
        assertNull(linked.rootings("", listOf("outside-link", "…", "x.md")))
        assertNull(paths.rootings("", List(RepoPaths.MAX_SEGMENTS + 1) { "a" } + "b.kt"))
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

    private val linked = RepoPaths(
        listOf("AGENTS.md", "docs/guide.md", "shared/x.md", "web/App.tsx").map { RepoFile(it, 5) },
        mapOf(
            "CLAUDE.md" to "AGENTS.md", "docs/up.md" to "../AGENTS.md", "docs/self.md" to "self.md", "docs/out.md" to "../../etc/x.md",
            "docs/abs.md" to "/etc/hosts", "docs/nowhere.md" to "gone.md", "shared-link" to "shared", "web/a" to "b", "web/b" to "c",
            "web/c" to "d", "web/d" to "e", "web/e" to "App.tsx", "web/f" to "App.tsx", "web/g" to "f", "outside-link" to "../outside",
            "deep-link" to "./shared-link", "docs/to-shared" to "..//shared/./x.md",
        ),
    )

    @Test
    fun `a symlink is followed relative to its directory, to a file inside the repo`() {
        assertEquals("AGENTS.md", linked.follow("CLAUDE.md").file?.path)
        assertEquals("AGENTS.md", linked.follow("docs/up.md").file?.path)
        assertEquals("AGENTS.md", linked.followAt("docs", "up.md").file?.path)
        assertEquals("AGENTS.md", linked.follow("AGENTS.md").file?.path)
        assertEquals(Followed(null), linked.follow("docs/nowhere.md"))
        assertEquals(Followed(null), linked.follow("shared-link"))
        assertEquals(Followed(null), linked.followAt("", "../CLAUDE.md"))
    }

    @Test
    fun `a symlink that leaves the repo, loops, or is too long a chain is refused with a reason`() {
        assertEquals(Followed(null, "a symlink that leaves the repo"), linked.follow("docs/out.md"))
        assertEquals(Followed(null, "a symlink that leaves the repo"), linked.follow("docs/abs.md"))
        assertEquals(Followed(null, "a chain of more than 4 symlinks"), linked.follow("docs/self.md"))
        assertEquals(Followed(null, "a chain of more than 4 symlinks"), linked.follow("web/a"))
        assertEquals("web/App.tsx", linked.follow("web/g").file?.path, "two hops")
        assertEquals("web/App.tsx", linked.follow("web/e").file?.path)
        assertEquals("web/App.tsx", linked.follow("web/d").file?.path)
    }

    @Test
    fun `a symlink is a path that exists, and a path through a symlinked directory of the repo is the path behind it`() {
        fun link(dir: String, path: String) = linked.link(dir, path)?.let { it.holds to it.file?.path }
        assertEquals(true to null, link("", "CLAUDE.md"))
        assertEquals(true to null, link("docs", "nowhere.md"))
        assertEquals(true to null, link("", "shared-link"))
        assertEquals(true to null, link("", "shared-link/x.md"))
        assertEquals(true to null, link("", "deep-link/x.md"))
        assertEquals(true to null, link("docs", "to-shared"))
        assertEquals(false to null, link("", "shared-link/gone.md"))
        assertEquals(false to null, link("", "shared/gone.md"))
        assertEquals(true to "AGENTS.md", linked.span("", listOf("CLAUDE.md"), true)?.let { it.holds to it.file?.path })
        assertEquals(true to "AGENTS.md", linked.span("", listOf("docs", "up.md"), true)?.let { it.holds to it.file?.path })
        assertEquals(true to "shared/x.md", linked.span("", listOf("shared-link", "x.md"), true)?.let { it.holds to it.file?.path })
        assertEquals(true to null, linked.span("", listOf("deep-link", "…", "x.md"), true)?.let { it.holds to it.file?.path })
        assertEquals(false to null, linked.span("", listOf("shared-link", "gone.md"), true)?.let { it.holds to it.file?.path })
        assertEquals("shared/x.md", linked.followAt("", "shared-link/x.md").file?.path)
        assertEquals("shared/x.md", linked.followAt("docs", "to-shared").file?.path)
    }

    @Test
    fun `a path through a symlinked directory that leaves the repo, or is too long a chain, cannot be judged`() {
        fun link(path: String) = linked.link("", path)?.let { it.holds to it.file?.path }
        assertEquals(null, link("outside-link/x.md"))
        assertEquals(null, linked.span("", listOf("outside-link", "x.md"), true))
        assertEquals(null, linked.span("", listOf("outside-link", "…", "x.md"), true))
        assertEquals(null, link("web/a/x.md"))
        assertEquals(Followed(null, "a symlink that leaves the repo"), linked.followAt("", "outside-link/x.md"))
        assertEquals(Followed(null, "a chain of more than 4 symlinks"), linked.followAt("", "web/a/x.md"))
    }

    @Test
    fun `a path of more than the most segments is no reference, with symlinks or without`() {
        val deep = List(RepoPaths.MAX_SEGMENTS + 1) { "a" }
        val atBound = deep.drop(1)
        listOf(paths, linked).forEach { repo ->
            assertEquals(null, repo.link("", deep.joinToString("/")))
            assertEquals(null, repo.span("", deep + "b.kt", true))
            assertEquals(Followed(null), repo.follow(deep.joinToString("/")))
            assertEquals(Followed(null), repo.followAt("", deep.joinToString("/")))
        }
        assertEquals(false to null, paths.link("", atBound.joinToString("/"))?.let { it.holds to it.file?.path })
    }

    /** The seconds [block] took: the bounds below are generous, what they guard against took tens of seconds. */
    private fun seconds(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e9
    }

    @Test
    fun `a deep path is resolved in time linear in its depth, with symlinks or without`() {
        val names = List(RepoPaths.MAX_SEGMENTS) { "a" }
        val withLinks = RepoPaths(listOf(RepoFile("a/a/a/b.md", 1)), mapOf("a/a/a/c" to "b.md", "x/a" to "../a"))
        val took = seconds {
            repeat(5_000) {
                listOf(paths, withLinks).forEach { repo ->
                    repo.link("", names.joinToString("/"))
                    repo.span("", names + "b.kt", true)
                    repo.followAt("", names.joinToString("/"))
                }
            }
        }
        assertTrue(took < 30.0, "took $took s")
        assertEquals(true to null, withLinks.link("", "x/a/a/a/b.md")?.let { it.holds to it.file?.path })
    }

    @Test
    fun `an elision matches segment by segment, in time that does not blow up with the number of them`() {
        val deep = RepoPaths(listOf(RepoFile(List(40) { "a" }.joinToString("/") + "/b.kt", 1)))
        val adversarial = listOf("a") + List(30) { "…" } + "c.kt"
        val took = seconds {
            repeat(100) { assertEquals(false to null, deep.span("", adversarial, true)?.let { it.holds to it.file?.path }) }
        }
        assertTrue(took < 30.0, "took $took s")
        val found = listOf("a") + List(30) { "…" } + "b.kt"
        assertEquals(true to null, deep.span("", found, true)?.let { it.holds to it.file?.path })
    }

    @Test
    fun `an elision at the end names no file, consecutive ones are one, and the literals keep their order`() {
        val tree = RepoPaths(listOf("src/a/b/c/Main.kt", "src/Text.kt", "web/src/Text.kt").map { RepoFile(it, 1) })
        fun span(vararg segments: String) = tree.span("", segments.toList(), true)?.let { it.holds to it.file?.path }
        assertEquals(false to null, span("src", "…"))
        assertEquals(true to null, span("src", "…", "…", "Main.kt"))
        assertEquals(true to null, span("src", "…", "b", "…", "Main.kt"))
        assertEquals(false to null, span("src", "…", "c", "…", "b", "…", "Main.kt"))
        assertEquals(true to null, span("src", "…", "Text.kt"))
        assertEquals(false to null, span("src", "…", "src", "…", "Text.kt"))
        assertEquals(false to null, span("src", "a", "b", "c", "d", "e", "…", "Main.kt"), "shorter than the literals before the elision")
        val rootFile = RepoPaths(listOf(RepoFile("CLAUDE.md", 1)))
        assertEquals(false, rootFile.span("", listOf("CLAUDE.md", "…", "x.kt"), true)?.holds, "a file is no directory to elide in")
    }
}
