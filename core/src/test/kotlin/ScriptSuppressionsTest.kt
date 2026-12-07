package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ScriptComments
import ch.nokillswit.anubis.checks.ScriptSuppressions
import ch.nokillswit.anubis.checks.Suppression
import ch.nokillswit.anubis.checks.SuppressionKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val WHY = true
private const val BARE = false

/** What the TypeScript and JavaScript scanner reads as a suppression, and whether a comment says why it is there. */
class ScriptSuppressionsTest {
    private fun found(source: String): List<Pair<Int, Boolean>> = ScriptSuppressions.find(source).map { it.line to it.justified }

    private fun assertFinds(case: String, source: String, vararg want: Pair<Int, Boolean>) =
        assertEquals(want.toList(), found(source), case)

    private fun texts(source: String): List<String> = ScriptSuppressions.find(source).map { it.text }

    @Test
    fun `a closer, a mention, a name in a string or a longer word is no suppression`() {
        assertFinds("a closer", "/* eslint-enable no-console */\n")
        assertFinds("a mention inside a comment", "// idiom. No inline eslint-disable without a comment.\n")
        assertFinds("a name in a config string", "{ ignore: ['eslint-enable', 'eslint-disable'] },\n")
        assertFinds("a longer word", "// eslint-disable-nextline foo\n// eslint-disabled\n// @ts-ignored\n")
        assertFinds("a host name", "const u = \"https://eslint-disable.example\"\n")
        assertFinds("inline configuration", "/* eslint no-console: \"off\" */\n/* eslint-env node */\n/* global x */\n")
        assertFinds("a directive on a later line of its comment is missed", "/*\n eslint-disable no-console\n*/\n")
        assertFinds("a slash at the end of a line", "a /\n/")
        assertFinds("an empty file", "")
    }

    @Test
    fun `an ESLint directive says why with dashes and text after them`() {
        assertFinds("next-line with a reason", "// eslint-disable-next-line no-console -- debugging aid\nconsole.log(1)\n", 1 to WHY)
        assertFinds("next-line bare", "const a = 1\n// eslint-disable-next-line no-console\nconsole.log(1)\n", 2 to BARE)
        assertFinds("the line form", "foo() // eslint-disable-line no-console\n", 1 to BARE)
        assertFinds("dashes with nothing after", "code()\n// eslint-disable-next-line no-console --\ncode()\n", 2 to BARE)
        assertFinds("a block without spaces", "/*eslint-disable*/\ncode()\n", 1 to BARE)
        assertFinds("all rules, bare", "/* eslint-disable */\ncode()\n", 1 to BARE)
        assertFinds(
            "a pair around code",
            "/* eslint-disable no-console -- the CLI prints */\nconsole.log(1)\n/* eslint-enable no-console */\n",
            1 to WHY,
        )
    }

    @Test
    fun `a TypeScript directive says why with any text beyond blanks, dashes and colons`() {
        assertFinds("ts-expect-error with text", "// @ts-expect-error cells are read-only\nx.y = 1\n", 1 to WHY)
        assertFinds("ts-expect-error with dashes and text", "// @ts-expect-error -- simulating happy-dom\nx.y = 1\n", 1 to WHY)
        assertFinds("ts-expect-error with a colon and text", "// @ts-expect-error: the type is wrong upstream\n", 1 to WHY)
        assertFinds("ts dashes only", "code()\n// @ts-expect-error --\n", 2 to BARE)
        assertFinds("ts-ignore bare", "foo()\n// @ts-ignore\nx.y = 1\n", 2 to BARE)
        assertFinds("ts-nocheck", "// @ts-nocheck\nexport {}\n", 1 to BARE)
        assertFinds("ts-ignore in a JSDoc opener", "/** @ts-ignore */\n", 1 to BARE)
        assertFinds("a triple slash", "/// @ts-ignore\n", 1 to BARE)
        assertFinds("no final newline", "// @ts-ignore", 1 to BARE)
    }

    @Test
    fun `a comment line directly above or below, without a directive, says why`() {
        assertFinds(
            "a block with its reason on the line below",
            "/* eslint-disable react-refresh/only-export-components */\n// -- helpers live here on purpose\nimport x from \"y\"\n",
            1 to WHY,
        )
        assertFinds(
            "a comment line above",
            "// created once on purpose\n// eslint-disable-next-line react-hooks/exhaustive-deps\n}, [])\n",
            2 to WHY,
        )
        assertFinds("a JSDoc line above", "/**\n * why\n */\n// eslint-disable-next-line a\n", 4 to WHY)
        assertFinds("a JSX comment", "<div>\n  {/* eslint-disable-next-line jsx-a11y/x -- decorative */}\n</div>\n", 2 to WHY)
        assertFinds("a JSX comment line above", "{/* why */}\n{/* eslint-disable-next-line jsx-a11y/x */}\n", 2 to WHY)
        assertFinds(
            "a line of code that starts with a star reads as a comment (the known error)",
            "/* eslint-disable no-console */\n * factor\n",
            1 to WHY,
        )
    }

    @Test
    fun `directives and closers do not explain each other, and a blank line explains nothing`() {
        assertFinds(
            "directives do not explain each other",
            "// eslint-disable-next-line a\n// eslint-disable-next-line b\ncode()\n",
            1 to BARE,
            2 to BARE,
        )
        assertFinds(
            "a closer above explains nothing",
            "/* eslint-enable no-console */\n// eslint-disable-next-line no-alert\nalert(1)\n",
            2 to BARE,
        )
        assertFinds("a closer below explains nothing", "// eslint-disable-next-line no-alert\n/* eslint-enable no-console */\n", 1 to BARE)
        assertFinds("a blank line between", "// why\n\n// eslint-disable-next-line a\n\n", 3 to BARE)
        assertFinds("a whitespace-only line is no comment", "  \t\n// eslint-disable-next-line a\n \t \n", 2 to BARE)
        assertFinds("an indented comment above", "\t  // why\n// eslint-disable-next-line a\n", 2 to WHY)
    }

    @Test
    fun `the scan of a line reads each comment that opens on it`() {
        assertFinds("a line comment holds one directive", "// eslint-disable-line a // eslint-disable-line b\n", 1 to BARE)
        assertFinds("two blocks on a line", "/* eslint-disable a */ /* eslint-disable b -- why */\n", 1 to BARE, 1 to WHY)
        assertFinds("a block, then a line comment", "/* eslint-disable a */ foo() // eslint-disable-line b -- why\n", 1 to BARE, 1 to WHY)
        assertFinds("a block without its end", "/* eslint-disable a -- the whole file\n", 1 to WHY)
        assertFinds("the reason is not read past the block's end", "/* eslint-disable a */ x -- y\n", 1 to BARE)
        assertFinds("after a URL in a string", "fetch(\"http://x\") // eslint-disable-line no-console -- demo\n", 1 to WHY)
        assertFinds("a commented-out directive counts", "code()\n// // eslint-disable-next-line no-console\ncode()\n", 2 to BARE)
        assertFinds("a directive in a string counts (the known error)", "const s = '// eslint-disable-next-line x'\n", 1 to BARE)
        assertFinds("a marker after tabs and stars", "/**\t@ts-ignore\ncode()\n/**\t* @ts-ignore\n", 1 to BARE)
        assertFinds("a marker ending in a colon or a star", "// eslint-disable: x\n/* @ts-ignore*/\n", 1 to BARE, 2 to BARE)
        assertFinds("a lone slash star is no opener", "x = a / *b\n/ * eslint-disable\n")
    }

    @Test
    fun `a carriage return ends no line, the one before the newline is dropped`() {
        assertFinds("CRLF", "// eslint-disable-next-line no-console -- why\r\ncode()\r\n", 1 to WHY)
        assertFinds("CRLF, bare", "// @ts-ignore\r\ncode()\r\n", 1 to BARE)
        assertEquals(listOf("@ts-ignore a b"), texts("// @ts-ignore a\rb\n"))
    }

    @Test
    fun `the text shown is the marker and the rest of the comment, trimmed, one line and at most 100 characters`() {
        val shown = "eslint-disable-next-line no-console -- debugging aid"
        assertEquals(listOf(shown), texts("  // $shown  \n"))
        assertEquals(listOf("eslint-disable a"), texts("/* eslint-disable a */\n"))
        assertEquals(listOf("@ts-ignore"), texts("// @ts-ignore\n"))
        val long = "// @ts-expect-error " + "word ".repeat(100)
        assertEquals((("@ts-expect-error " + "word ".repeat(100)).take(Suppression.MAX_TEXT_CHARS)), texts(long).single())
        assertEquals(SuppressionKind.ESLINT, ScriptSuppressions.find("// eslint-disable-line\n").single().kind)
        assertEquals(SuppressionKind.TS, ScriptSuppressions.find("// @ts-nocheck\n").single().kind)
    }

    @Test
    fun `a line is split into its directives, closers included, and an ordinary line has none`() {
        val line = ScriptComments.directivesIn("/* eslint-enable a */ /* @ts-ignore why */")
        assertEquals(listOf("eslint-enable", "@ts-ignore"), line.map { it.marker })
        assertNull(line[0].kind)
        assertEquals(SuppressionKind.TS, line[1].kind)
        assertEquals(" a ", line[0].rest)
        assertEquals(" why ", line[1].rest)
        assertEquals(emptyList(), ScriptComments.directivesIn("const a = b / c * d"))
        assertEquals(emptyList(), ScriptComments.directivesIn(""))
        assertEquals(emptyList(), ScriptComments.directivesIn("/"))
        assertTrue(ScriptComments.isCommentShaped("  \t{/* x */}"))
        assertTrue(!ScriptComments.isCommentShaped("code() // x"))
        assertTrue(!ScriptComments.isCommentShaped("   "))
    }

    private fun seconds(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e9
    }

    /** Runs [block] on a thread with [kib] KiB of stack (the smallest a CI runner may give a thread), and rethrows what it threw. */
    private fun <T> onSmallStack(kib: Int = 64, block: () -> T): T {
        var result: Result<T>? = null
        val thread = Thread(null, { result = runCatching(block) }, "small-stack", kib * 1024L)
        thread.start()
        thread.join()
        return checkNotNull(result).getOrThrow()
    }

    @Test
    fun `the worst inputs, half a megabyte on one line, are read in no time and on a small stack`() {
        val half = 512 * 1024
        val worst = mapOf(
            "block directives" to "/* eslint-disable a */ ".repeat(half / 23),
            "unclosed blocks" to "/* eslint-disable ".repeat(half / 18),
            "slashes" to "/".repeat(half),
            "line of line comments" to "// eslint-disable-linex ".repeat(half / 24),
            "stars" to "/*".repeat(half / 2),
            "directive lines between long lines" to ("x".repeat(4096) + "\n" + "/* eslint-disable a */ ".repeat(100) + "\n").repeat(60),
            "many short lines" to "// @ts-ignore\n".repeat(half / 14),
        )
        val counts = HashMap<String, Int>()
        val took = seconds { worst.forEach { (name, text) -> counts[name] = onSmallStack { ScriptSuppressions.find(text).size } } }
        assertTrue(took < 30.0, "took $took s")
        assertEquals(half / 23, counts.getValue("block directives"))
        assertEquals(1, counts.getValue("unclosed blocks"))
        assertEquals(0, counts.getValue("slashes"))
        assertEquals(0, counts.getValue("line of line comments"))
        assertEquals(6000, counts.getValue("directive lines between long lines"))
        assertEquals(half / 14, counts.getValue("many short lines"))
    }

    @Test
    fun `two runs over the same text give the same answer`() {
        val source = (1..5_000).joinToString("\n") { "// why $it\n// eslint-disable-next-line a$it\ncode()" }
        val first = ScriptSuppressions.find(source)
        assertEquals(5_000, first.size)
        assertTrue(first.all { it.justified })
        assertEquals(first, ScriptSuppressions.find(source))
    }
}
