package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.IgnoreBounds
import ch.nokillswit.anubis.checks.IgnoreRules
import ch.nokillswit.anubis.checks.IgnoredDir
import ch.nokillswit.anubis.checks.UnreadableManifest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a commit's `.gitignore` files say about a directory, held against real git (DESIGN.md M2-6d, rules R1 to R7). */
class IgnoreRulesTest {
    private fun rules(files: Map<String, String>, bounds: IgnoreBounds = IgnoreBounds()) = IgnoreRules(MemoryTree(files), bounds)

    private fun ignored(files: Map<String, String>, dir: String) = rules(files).firstIgnored(dir.split('/'))

    private fun ignored(gitignore: String, dir: String) = ignored(mapOf(".gitignore" to gitignore), dir)

    private val root = """
        # a comment
        build/
        out
        *.log
        logs/
        /top/
        docs/api/
        **/cache/
        a/**/z/
        gen/**
        !keep/
        keep/
        !kept/
        temp*
        ?x
        !**/src/**/build/
        .vscode/*
        trail/${"   "}
        *.ntvs*
    """.trimIndent() + "\n"

    private val web = "coverage\n!build/\n/src/gen/\nnested/deep\n"
    private val sub = "!logs/\n"
    private val layout = mapOf(".gitignore" to root, "web/.gitignore" to web, "web/sub/.gitignore" to sub)

    private val ignoredProbes = listOf(
        "build", "a/build", "out", "x/out", "a.log", "x/y/b.log", "logs", "x/logs", "top", "docs/api", "cache", "x/cache", "x/y/cache",
        "a/z", "a/b/z", "a/b/c/z", "gen/x", "gen/x/y", "keep", "x/keep", "temp", "temporary", "x/temp1", "ax", ".vscode/x",
        ".vscode/x/y", "trail", "x/trail", "a.ntvsx", "web/coverage", "web/x/coverage", "web/src/gen", "web/nested/deep", "web/logs",
        "web/sub/out",
    )
    private val keptProbes = listOf(
        "src/build", "a/src/main/build", "x/top", "x/docs/api", "docs", "b/a/z", "a", "gen", "kept", "tem", "abx", "x", ".vscode",
        "coverage", "web/build", "web/a/build", "src/gen", "web/x/src/gen", "web/x/nested/deep", "web/sub/logs", "web/sub/x/logs", "web",
    )

    @Test
    fun `the directories of three files are ignored or not as git says`() {
        val rules = rules(layout)
        for (dir in ignoredProbes) assertTrue(rules.firstIgnored(dir.split('/')) != null, "$dir is ignored")
        for (dir in keptProbes) assertNull(rules.firstIgnored(dir.split('/')), "$dir is not ignored")
    }

    @Test
    fun `the answer names the directory, the file and the line that decided`() {
        val rules = rules(layout)
        fun at(dir: String) = rules.firstIgnored(dir.split('/'))
        assertEquals(IgnoredDir("build", ".gitignore", 2), at("build"))
        assertEquals(IgnoredDir("keep", ".gitignore", 12), at("keep"))
        assertEquals(IgnoredDir("trail", ".gitignore", 18), at("trail"))
        assertEquals(IgnoredDir("web/coverage", "web/.gitignore", 1), at("web/coverage"))
        assertEquals(IgnoredDir("web/src/gen", "web/.gitignore", 3), at("web/src/gen"))
        assertEquals(IgnoredDir("web/sub/out", ".gitignore", 3), at("web/sub/out"))
        assertEquals(IgnoredDir("gen/x", ".gitignore", 10), at("gen/x/y"))
    }

    private fun gitIgnores(repo: Path, probes: List<String>): Map<String, Boolean> {
        probes.forEach { Files.createDirectories(repo.resolve(it)) }
        val output = TestGit.run(
            repo, "-c", "core.ignorecase=false", "-c", "core.excludesFile=/dev/null", "check-ignore", "-v", "-n", "--no-index", "--",
            *probes.toTypedArray(),
        )
        return output.lines().filter { it.isNotEmpty() }.associate { line ->
            val (source, path) = line.split('\t', limit = 2)
            val pattern = source.split(':', limit = 3)[2]
            path to (pattern.isNotEmpty() && !pattern.startsWith("!"))
        }
    }

    private fun repoWith(files: Map<String, String>): Path {
        val repo = Files.createTempDirectory("anubis-ignore")
        TestGit.run(repo, "init", "-q", "-b", "main")
        files.forEach { (path, text) ->
            Files.createDirectories(repo.resolve(path).parent)
            Files.writeString(repo.resolve(path), text)
        }
        return repo
    }

    @Test
    fun `on the three files git ignores exactly the directories Anubis does`() {
        val repo = repoWith(layout)
        try {
            val probes = ignoredProbes + keptProbes
            val git = gitIgnores(repo, probes)
            assertEquals(probes.size, git.size)
            val rules = rules(layout)
            for (dir in probes) assertEquals(git.getValue(dir), rules.firstIgnored(dir.split('/')) != null, dir)
            assertEquals(ignoredProbes.toSet(), git.filterValues { it }.keys)
        } finally {
            repo.toFile().deleteRecursively()
        }
    }

    /** A `.gitignore` [text], the directory it is asked about, what Anubis says and what git says (true is ignored). */
    private class Row(val text: String, val dir: String, val anubis: Boolean, val git: Boolean)

    /** Anubis may say not ignored where git says ignored (the strict side), never the reverse. */
    private val strict = listOf(
        Row("[Bb]in/\n", "bin", false, true),
        Row("foo**bar/\n", "fooXbar", false, true),
        Row("es\\cape/\n", "escape", false, true),
        Row("**\n", "anything", false, true),
        Row("***/x/\n", "a/x", false, true),
        Row("kept/\n![x]yz/\n", "kept", false, true),
        Row("kept/\n!\n", "kept", false, true),
        Row("**/\n", "anydir", false, true),
        Row("a//b/\n", "a/b", false, false),
        Row("//top/\n", "top", false, false),
        Row("/\n", "x", false, false),
        Row("!\n", "x", false, false),
        Row("﻿bomdir/\n", "bomdir", true, true),
        Row("crlf/\r\n", "crlf", true, true),
        Row("sp/  \n", "sp", true, true),
        Row("  lead/\n", "lead", false, false),
        Row("#hash/\n", "#hash", false, false),
        Row("x/**/**/y/\n", "x/y", true, true),
        Row("x/**/**/y/\n", "x/a/b/y", true, true),
        Row("deep/**/\n", "deep/a", true, true),
        Row("deep/**/\n", "deep", false, false),
        Row("/**\n", "top2", true, true),
        Row("a/*/c/\n", "a/b/c", true, true),
        Row("a/*/c/\n", "a/c", false, false),
        Row("a/*/c/\n", "a/b/b/c", false, false),
        Row("last\n", "last", true, true),
        Row("nolf", "nolf", true, true),
        Row("keep/\n!keep/\n", "keep", false, false),
        Row("!keep2/\nkeep2/\n", "keep2", true, true),
        Row("tab/\t\n", "tab", false, false),
    )

    /** Single-file and further cases on which Anubis and git agree. */
    private val agreed = listOf(
        Row("*cache\n", ".cache", true, true),
        Row("*cache\n", "web/.eslintcache", true, true),
        Row("?x\n", ".x", true, true),
        Row("/top/\n!/top/sub/\n", "top/sub", true, true),
        Row("Build/\n", "build", false, false),
        Row("build/\n", "Build", false, false),
        Row("a/b/\n", "a/b", true, true),
        Row("a/b/\n", "x/a/b", false, false),
        Row("*/b/\n", "a/b", true, true),
        Row("*/b/\n", "b", false, false),
        Row("*/b/\n", "x/a/b", false, false),
        Row("/*\n!/keep/\n", "other", true, true),
        Row("/*\n!/keep/\n", "keep", false, false),
        Row("/*\n!/keep/\n", "keep/sub", false, false),
        Row("**/src/**/out/\n", "a/src/out", true, true),
        Row("**/src/**/out/\n", "src/b/c/out", true, true),
        Row("**/src/**/out/\n", "out", false, false),
        Row("out/\n!**/src/**/out/\n", "web/out", true, true),
        Row("out/\n!**/src/**/out/\n", "web/src/out", false, false),
        Row("!**/src/**/out/\nout/\n", "web/src/out", true, true),
        Row("dir.d/\n", "dir.d", true, true),
        Row("*.d/\n", "conf.d", true, true),
        Row("x/y\n", "x/y", true, true),
        Row("x/y\n", "z/x/y", false, false),
    )

    @Test
    fun `Anubis says ignored only where git does, on the strict and the agreed cases, each alone in a directory of its own`() {
        val rows = strict + agreed
        val repo = repoWith(rows.withIndex().associate { (i, row) -> "r%02d/.gitignore".format(i) to row.text })
        try {
            val probes = rows.withIndex().map { (i, row) -> "r%02d/${row.dir}".format(i) }
            val git = gitIgnores(repo, probes)
            for ((i, row) in rows.withIndex()) {
                val files = mapOf("r%02d/.gitignore".format(i) to row.text)
                val anubis = rules(files).firstIgnored(probes[i].split('/')) != null
                assertEquals(row.anubis, anubis, "Anubis on ${row.text.trim()} for ${row.dir}")
                assertEquals(row.git, git.getValue(probes[i]), "git on ${row.text.trim()} for ${row.dir}")
                assertTrue(!anubis || git.getValue(probes[i]), "Anubis ignores ${row.dir} and git does not")
            }
            for (row in agreed) assertEquals(row.anubis, row.git)
        } finally {
            repo.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the last line decides within a file, and a deeper file decides over a shallower one`() {
        assertNull(ignored("out/\n!out/\n", "out"))
        assertTrue(ignored("!out/\nout/\n", "out") != null)
        assertNull(ignored(mapOf(".gitignore" to "logs/\n", "web/.gitignore" to "!logs/\n"), "web/logs"))
        assertTrue(ignored(mapOf(".gitignore" to "logs/\n", "web/.gitignore" to "!logs/\n"), "logs") != null)
        assertTrue(ignored(mapOf(".gitignore" to "!logs/\n", "web/.gitignore" to "logs/\n"), "web/logs") != null)
    }

    @Test
    fun `a negated line that is not understood takes everything back, a positive one is passed over`() {
        assertNull(ignored("kept/\n![x]yz/\n", "kept"))
        assertNull(ignored("kept/\n!\n", "kept"))
        assertTrue(ignored("![x]yz/\nkept/\n", "kept") != null)
        assertNull(ignored("[Bb]in/\n", "bin"))
        assertTrue(ignored("kept/\n[Bb]in/\n", "kept") != null)
    }

    @Test
    fun `a text is read through its BOM, CRLF, trailing spaces, comments and blank lines`() {
        assertEquals(IgnoredDir("bomdir", ".gitignore", 1), ignored("﻿bomdir/\n", "bomdir"))
        assertEquals(IgnoredDir("crlf", ".gitignore", 3), ignored("# c\r\n\r\ncrlf/\r\n", "crlf"))
        assertEquals(IgnoredDir("sp", ".gitignore", 2), ignored("\nsp/   \n", "sp"))
        assertNull(ignored("  lead/\n", "lead"))
        assertEquals(IgnoredDir("last", ".gitignore", 2), ignored("#\nlast", "last"))
    }

    @Test
    fun `the first ignored prefix is the answer, and nothing below it is taken back`() {
        val files = mapOf(".gitignore" to "/web/gen/\n!/web/gen/keep/\nbuild/\n")
        assertEquals(IgnoredDir("web/gen", ".gitignore", 1), ignored(files, "web/gen/keep/x"))
        assertEquals(IgnoredDir("build", ".gitignore", 3), ignored(files, "build/web/gen"))
        assertNull(ignored(files, "web/src"))
    }

    @Test
    fun `a path git cannot be compared on is never ignored`() {
        val files = mapOf(".gitignore" to "*\n")
        assertTrue(ignored(files, "x") != null)
        assertNull(rules(files).firstIgnored(emptyList()))
        assertNull(ignored(files, "a/./b"))
        assertNull(ignored(files, "a/../b"))
        assertNull(ignored(files, "a b/c"))
        assertNull(ignored(files, "café/c"))
    }

    @Test
    fun `a gitignore that is a symlink is not read`() {
        val tree = MemoryTree(mapOf("README.md" to "x"), links = mapOf(".gitignore" to "real-ignore"))
        assertNull(IgnoreRules(tree).firstIgnored(listOf("out")))
        assertEquals(0, tree.reads)
    }

    @Test
    fun `a gitignore over its bound, or all of them over theirs, is an error with its reason`() {
        val big = mapOf(".gitignore" to "out/\n".repeat(4))
        val one = assertFailsWith<UnreadableManifest> { rules(big, IgnoreBounds(maxBytes = 10)).firstIgnored(listOf("out")) }
        assertEquals(".gitignore is 20 bytes, over the 10 bytes read", one.reason)
        val two = mapOf(".gitignore" to "out/\n".repeat(2), "web/.gitignore" to "dist/\n".repeat(2))
        val all = assertFailsWith<UnreadableManifest> { rules(two, IgnoreBounds(maxTotalBytes = 15)).firstIgnored(listOf("web", "x")) }
        assertEquals("the .gitignore files read are over 15 bytes in all", all.reason)
        assertNull(rules(two, IgnoreBounds(maxTotalBytes = 100)).firstIgnored(listOf("web", "x")))
    }

    @Test
    fun `a gitignore off the way is never read and one on the way is read once`() {
        val tree = MemoryTree(mapOf(".gitignore" to "out/\n", "web/.gitignore" to "dist/\n", "docs/.gitignore" to "x".repeat(100_000)))
        val rules = IgnoreRules(tree)
        assertTrue(rules.firstIgnored(listOf("web", "dist")) != null)
        assertTrue(rules.firstIgnored(listOf("web", "dist", "x")) != null)
        assertTrue(rules.firstIgnored(listOf("web", "other")) == null)
        assertTrue(rules.firstIgnored(listOf("out")) != null)
        assertEquals(2, tree.reads)
    }

    @Test
    fun `a thousand lines of stars against thousand-character names are decided at once, on a small stack`() {
        val gitignore = "*a*a*a*a*a*a*a*a*b/\n".repeat(1000) + "a/**/a/**/a/**/a/**/b/\n".repeat(1000)
        val long = "a".repeat(1000)
        var answer: IgnoredDir? = IgnoredDir("", "", 0)
        val start = System.nanoTime()
        val thread = Thread(null, { answer = ignored(gitignore, "$long/$long/$long") }, "small-stack", 64 * 1024L)
        thread.start()
        thread.join()
        assertNull(answer)
        assertTrue((System.nanoTime() - start) / 1e9 < 30.0)
    }
}
