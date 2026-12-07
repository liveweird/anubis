package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.KotlinSuppressions
import ch.nokillswit.anubis.checks.KotlinTokens
import ch.nokillswit.anubis.checks.Suppression
import ch.nokillswit.anubis.checks.SuppressionKind
import ch.nokillswit.anubis.checks.TemplateFrames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val WHY = true
private const val BARE = false

/** What the Kotlin scanner reads as a suppression, and whether a comment says why it is there. */
class KotlinSuppressionsTest {
    private fun found(source: String): List<Pair<Int, Boolean>> = KotlinSuppressions.find(source).map { it.line to it.justified }

    private fun assertFinds(case: String, source: String, vararg want: Pair<Int, Boolean>) =
        assertEquals(want.toList(), found(source), case)

    private fun texts(source: String): List<String> = KotlinSuppressions.find(source).map { it.text }

    @Test
    fun `a mention in a comment, a string or a name is no suppression`() {
        assertFinds("a mention in a KDoc", "/** never add an uncommented @Suppress(\"x\") */\nfun f() {}\n")
        assertFinds("a mention in a line comment", "// @Suppress(\"x\") was here\nfun f() {}\n")
        assertFinds("a mention in a string", "val s = \"a justified @Suppress in SourceHttp\"\n")
        assertFinds(
            "a mention in a string with escaped quotes",
            "val s = \"a \\\"quoted\\\" @Suppress(\\\"x\\\")\"\n",
        )
        assertFinds(
            "a raw string that holds a fixture",
            "val s = \"\"\"\n    @Suppress(\"unused\")\n    @Suppress\n\"\"\".trimIndent()\n",
        )
        assertFinds("a mention after a template expression", "val s = \"\${m[\"k\"]} @Suppress(\\\"x\\\")\"\n")
        assertFinds("a mention in a nested block comment", "/* a /* b */ @Suppress(\"x\") */\nfun g() {}\n")
        assertFinds("another annotation", "@SuppressLint(\"NewApi\")\n@Deprecated(\"x\")\nfun f() {}\n")
        assertFinds("a label", "fun f() { listOf(1).forEach { return@forEach } }\n")
        assertFinds("a later name of a bracket list is missed", "@[Inject Suppress(\"x\")]\nval a = 1\n")
    }

    @Test
    fun `every form of the annotation is one suppression, however many rules it names`() {
        assertFinds("bare", "@Suppress(\"A\")\nfun f() {}\n", 1 to BARE)
        assertFinds("the file target", "@file:Suppress(\"MagicNumber\")\npackage a\n", 1 to BARE)
        assertFinds("a qualified name", "@kotlin.Suppress(\"A\")\nfun f() {}\n", 1 to BARE)
        assertFinds("SuppressWarnings", "@SuppressWarnings(\"unchecked\")\nfun f() {}\n", 1 to BARE)
        assertFinds("the first name of a bracket list", "@[Suppress(\"x\") Inject]\nval a = 1\n", 1 to BARE)
        assertFinds(
            "on a parameter, with a comment on its line",
            "fun f(@Suppress(\"UNUSED_PARAMETER\") x: Int) {} // kept for the signature\n",
            1 to WHY,
        )
        assertFinds("two on a line", "@Suppress(\"A\") @Suppress(\"B\") // both\n", 1 to WHY, 1 to WHY)
        assertFinds("several rule names are one suppression", "@Suppress(\"A\", \"B\", \"C\")\nfun f() {}\n", 1 to BARE)
    }

    @Test
    fun `a comment on the line, or alone on the line above or below, says why`() {
        assertFinds("a comment on the line", "@Suppress(\"A\") // why\nfun f() {}\n", 1 to WHY)
        assertFinds("a block comment before it on the line", "/* why */ @Suppress(\"A\")\nfun f() {}\n", 1 to WHY)
        assertFinds("a block comment that ends on the line", "/* why\n */ @Suppress(\"A\")\n", 2 to WHY)
        assertFinds("a comment line above", "// why\n@Suppress(\"A\")\nfun f() {}\n", 2 to WHY)
        assertFinds("a KDoc above", "/**\n * why\n */\n@Suppress(\"A\")\nfun f() {}\n", 4 to WHY)
        assertFinds("a comment line below", "@Suppress(\"A\")\n// why\nfun f() {}\n", 1 to WHY)
        assertFinds("a comment-only line below, code above", "val a = 1\n@Suppress(\"A\")\n/* why */\nfun f() {}\n", 2 to WHY)
        assertFinds("no final newline", "@Suppress(\"A\") // why", 1 to WHY)
    }

    @Test
    fun `a blank line, or code with a comment, between does not say why`() {
        assertFinds("a blank line between", "// why\n\n@Suppress(\"A\")\nfun f() {}\n", 3 to BARE)
        assertFinds("code with a trailing comment above", "val x = 1 // other\n@Suppress(\"A\")\nfun f() {}\n", 2 to BARE)
        assertFinds("code with a trailing comment below", "@Suppress(\"A\")\nfun f() {} // other\n", 1 to BARE)
        assertFinds("a block comment without its end", "/* open\n@Suppress(\"A\")\n")
        assertFinds("an empty file", "")
    }

    @Test
    fun `backtick names and character literals keep the lexer in step`() {
        assertFinds("a backtick name with a quote and slashes", "fun `a \"quoted // name` () {}\n@Suppress(\"A\")\nfun g() {}\n", 2 to BARE)
        assertFinds("a backtick without its pair", "val a = 1 ` 2\n@Suppress(\"A\")\n", 2 to BARE)
        assertFinds("a backtick at the end of the file", "val a = 1 `")
        assertFinds("a quote as a char", "val q = '\"'\n@Suppress(\"A\")\nfun g() {}\n", 2 to BARE)
        assertFinds("an escaped quote as a char", "val q = '\\''\nval d = '\"'\n@Suppress(\"A\")\nfun g() {}\n", 3 to BARE)
        assertFinds("a unicode escape as a char", "val q = '\\u0022'\n@Suppress(\"A\")\n", 2 to BARE)
        assertFinds("a lone quote at the end of a line", "val q = '\n'x' \n@Suppress(\"A\") // y\n", 3 to WHY)
        assertFinds("an escaped quote at the end of a line", "val q = '\\\n'\n@Suppress(\"A\")\n", 3 to BARE)
    }

    @Test
    fun `an escaped character literal closes within nine characters on its line, else the quote is one character of code`() {
        assertEquals(8, KotlinTokens.charEnd("'\\u0022' x", 0))
        assertEquals(1, KotlinTokens.charEnd("'\\abcdefgh' x", 0))
        assertEquals(1, KotlinTokens.charEnd("'\\ab\ncd'", 0))
        assertEquals(1, KotlinTokens.charEnd("'\\ab", 0))
        assertEquals(1, KotlinTokens.charEnd("'\\", 0))
        assertEquals(3, KotlinTokens.charEnd("'x'", 0))
        assertEquals(1, KotlinTokens.charEnd("''", 0))
        assertFinds("a quote that closes too far", "val q = '\\abcdefgh' \"\n@Suppress(\"A\")\n", 2 to BARE)
    }

    @Test
    fun `strings, raw strings and template expressions keep the lexer in step`() {
        assertFinds("a comment opener in a string", "val u = \"http://x/*\"\n@Suppress(\"A\")\nfun g() {}\n", 2 to BARE)
        assertFinds(
            "a comment opener in a template expression",
            "val s = \"\${glob(\"/*\")} x\"\n@Suppress(\"A\")\nfun g() {}\n",
            2 to BARE,
        )
        assertFinds(
            "braces in a template expression",
            "val s = \"\${run { if (a) { 1 } else { 2 } }} /*\"\n@Suppress(\"A\")\n",
            2 to BARE,
        )
        assertFinds("a template expression over several lines", "val s = \"\${\n  f(\"/*\")\n}\"\n@Suppress(\"A\")\n", 4 to BARE)
        assertFinds(
            "a raw string in a raw string's template",
            "val s = \"\"\"\${\"\\\"\\\"\\\"\"} @Suppress(\"x\") \"\"\"\n@Suppress(\"A\") // y\n",
            2 to WHY,
        )
        assertFinds(
            "a template expression in a raw string, braces and all",
            "val s = \"\"\"\${mapOf(1 to { 2 })} /*\"\"\"\n@Suppress(\"A\")\n",
            2 to BARE,
        )
        assertFinds("the dollar idiom in a raw string", "val s = \"\"\"\${'\$'}{x} @Suppress(\"no\")\"\"\"\n@Suppress(\"A\")\n", 2 to BARE)
        assertFinds("a raw string that ends in four quotes", "val s = \"\"\"a\"\"\"\"\n@Suppress(\"A\")\n", 2 to BARE)
        assertFinds("a raw string that ends the file", "val s = \"\"\"a\"\"\"")
        assertFinds("a raw string without its end", "val s = \"\"\"a\n@Suppress(\"A\")\n")
    }

    @Test
    fun `a string that is not closed ends with its line, and a backslash at the end of a line escapes nothing`() {
        assertFinds("a string without its end heals at the line end", "val s = \"oops\n@Suppress(\"A\")\nfun g() {}\n", 2 to BARE)
        assertFinds("a backslash at the end of a line", "val s = \"oops\\\n@Suppress(\"A\")\nfun g() {}\n", 2 to BARE)
        assertFinds("a backslash at the end of the file", "val s = \"oops\\")
        assertFinds("an escaped quote does not end the string", "val s = \"a\\\"b\" // x\n@Suppress(\"A\")\n", 2 to BARE)
    }

    @Test
    fun `template expressions are followed to a depth of 32, deeper ones are text`() {
        val deep = "val s = \"" + "\${\"".repeat(40) + "x" + "\"}".repeat(40) + "\"\n@Suppress(\"A\")\n"
        assertFinds("templates deeper than the stack", deep, 2 to BARE)
        val frames = TemplateFrames.MAX_FRAMES
        val ok = "val s = \"" + "\${\"".repeat(frames) + "x" + "\"}".repeat(frames) + "\"\n@Suppress(\"A\")\n"
        assertFinds("templates exactly as deep as the stack", ok, 2 to BARE)
        val rawDeep = "val s = " + "\"\"\"\${".repeat(40) + "1" + "}\"\"\"".repeat(40) + "\n@Suppress(\"A\")\n"
        assertFinds("raw templates deeper than the stack", rawDeep, 2 to BARE)
    }

    @Test
    fun `the text shown names the annotation, through its first closing parenthesis within 100 characters on its line`() {
        assertEquals(listOf("@Suppress(\"A\", \"B\")"), texts("@Suppress(\"A\", \"B\") fun f() {}\n"))
        assertEquals(listOf("@file:Suppress(\"MagicNumber\")"), texts("@file:Suppress(\"MagicNumber\")\npackage a\n"))
        assertEquals(listOf("@Suppress"), texts("@Suppress\nfun f() {}\n"))
        assertEquals(listOf("@Suppress"), texts("@Suppress(\n  \"A\",\n)\nfun f() {}\n"))
        assertEquals(listOf("@Suppress"), texts("@Suppress("))
        val long = "@Suppress(" + "\"RuleName\", ".repeat(20) + ")"
        assertEquals(listOf("@Suppress"), texts(long))
        val exactly = "@Suppress(" + "x".repeat(Suppression.MAX_TEXT_CHARS - "@Suppress()".length) + ")"
        assertEquals(listOf(exactly), texts(exactly))
        val tooLong = "@" + "a.".repeat(60) + "Suppress"
        assertEquals(listOf(tooLong.take(Suppression.MAX_TEXT_CHARS)), texts(tooLong))
        assertEquals(KotlinTokens.ANNOTATION_REACH, Suppression.MAX_TEXT_CHARS)
    }

    @Test
    fun `the text shown is one line, a lone carriage return or control character becomes a space`() {
        assertEquals(listOf("@Suppress(\"a b\")"), texts("@Suppress(\"a\rb\")\n"))
        assertEquals(listOf("@Suppress(\"a b c\")"), texts("@Suppress(\"a\u0007b\tc\")\n"))
        assertEquals("a b", Suppression.shown("  a\u2028b \r\n"))
        assertEquals("", Suppression.shown(" \r "))
    }

    @Test
    fun `a suppression is a value with its line, kind, text and flag`() {
        val suppression = KotlinSuppressions.find("@Suppress(\"A\") // why\n").single()
        assertEquals(Suppression(1, SuppressionKind.KOTLIN, "@Suppress(\"A\")", true), suppression)
        assertEquals(Suppression(1, SuppressionKind.KOTLIN, "@Suppress(\"A\")", true).hashCode(), suppression.hashCode())
        assertTrue(suppression.toString().contains("@Suppress"))
        assertEquals(suppression.copy(justified = false), Suppression(1, SuppressionKind.KOTLIN, "@Suppress(\"A\")", false))
        assertEquals(listOf("kotlin_suppress", "eslint_disable", "ts_directive"), SuppressionKind.entries.map { it.measurement })
    }

    @Test
    fun `the template stack opens to a depth of 32 and closes the braces of an expression before the expression`() {
        val frames = TemplateFrames()
        assertTrue(!frames.isOpen)
        frames.open(raw = true)
        frames.deepen()
        assertEquals(null, frames.closeBrace())
        assertEquals(true, frames.closeBrace())
        assertTrue(!frames.isOpen)
        repeat(TemplateFrames.MAX_FRAMES) { frames.open(raw = false) }
        assertTrue(!frames.canOpen)
        assertEquals(false, frames.closeBrace())
        assertTrue(frames.canOpen)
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
            "quotes" to "'".repeat(half),
            "backticks" to "` ".repeat(half / 2),
            "annotations" to "@Suppress(\"A\") ".repeat(half / 15),
            "unclosed annotations" to "@Suppress( ".repeat(half / 11),
            "template openers" to "\"\${".repeat(half / 3),
            "raw template openers" to "\"\"\"\${".repeat(half / 6),
            "comment openers" to "/*".repeat(half / 2),
            "closed comments" to "/**/".repeat(half / 4),
            "escaped characters" to "'\\".repeat(half / 2),
            "braces after templates" to "\"\${" + "{".repeat(half) + "}".repeat(half),
        )
        val counts = HashMap<String, Int>()
        val took = seconds { worst.forEach { (name, text) -> counts[name] = onSmallStack { KotlinSuppressions.find(text).size } } }
        assertTrue(took < 30.0, "took $took s")
        assertEquals(half / 15, counts.getValue("annotations"))
        assertEquals(half / 11, counts.getValue("unclosed annotations"))
        assertEquals(0, counts.getValue("quotes"))
        assertEquals(0, counts.getValue("comment openers"))
    }

    @Test
    fun `a file of many lines and the same file twice give the same answer`() {
        val source = (1..20_000).joinToString("\n") { "// why $it\n@Suppress(\"A$it\")\nfun f$it() {}\n" }
        val first = onSmallStack { KotlinSuppressions.find(source) }
        assertEquals(20_000, first.size)
        assertTrue(first.all { it.justified })
        assertEquals(first, KotlinSuppressions.find(source))
    }
}
