package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.KotlinLexer
import ch.nokillswit.anubis.checks.ScriptCode
import ch.nokillswit.anubis.checks.TemplateFrames
import kotlin.test.Test
import kotlin.test.assertEquals

/** What is left of a file when only its code is: `ScriptCode.mask` for TypeScript and JavaScript, `KotlinLexing.code` for Kotlin. */
class ScriptCodeTest {
    private fun mask(text: String) = ScriptCode.mask(text)

    private fun kotlin(text: String) = KotlinLexer(text).lex().code()

    private fun blanks(n: Int) = " ".repeat(n)

    @Test
    fun `comments are blanked and their line breaks stay`() {
        assertEquals("a = 1 ${blanks(6)}\nb\n", mask("a = 1 // x{}\nb\n"))
        assertEquals("a ${blanks(9)} b", mask("a /* x{} */ b"))
        assertEquals("a ${blanks(4)}", mask("a // x"))
    }

    @Test
    fun `a block comment may span lines and an unclosed one runs to the end`() {
        assertEquals("a\n${blanks(2)}\n${blanks(2)}\nb", mask("a\n/*\n*/\nb"))
        assertEquals("a ${blanks(4)}\n${blanks(2)}", mask("a /* x\n y"))
    }

    @Test
    fun `strings keep their quotes and lose what is between them`() {
        assertEquals("a = '${blanks(5)}'; b = \"${blanks(4)}\"", mask("a = 'x{if}'; b = \"y}\\\"\""))
        assertEquals("a = '${blanks(2)}\nb", mask("a = 'xy\nb"))
        assertEquals("a = '${blanks(2)}", mask("a = 'x\\"))
    }

    @Test
    fun `a template keeps its backticks, loses its text and keeps the code of its expressions`() {
        assertEquals("`${blanks(6)}x${blanks(1)}`", mask("`a{b}\${x}`"))
        assertEquals("a = `${blanks(5)} x ${blanks(4)}`", mask("a = `abc\${ x }d\\n`"))
    }

    @Test
    fun `a template inside a template expression, and braces inside it, are told apart`() {
        assertEquals("`${blanks(2)}x ? `${blanks(2)}y${blanks(1)}` : ''${blanks(2)}`", mask("`\${x ? `\${y}` : '' }`"))
        assertEquals("f(`${blanks(2)}{ a: 1 }${blanks(1)}`)", mask("f(`\${{ a: 1 }}`)"))
    }

    @Test(timeout = LINEAR_TIME_MS)
    fun `a template nested deeper than the stack is text, and the scan does not fail`() {
        val deep = "`\${".repeat(TemplateFrames.MAX_FRAMES + 8) + "x" + "}`".repeat(TemplateFrames.MAX_FRAMES + 8)
        assertEquals(deep.length, mask(deep).length)
    }

    @Test
    fun `a slash starts a regular expression where an operand is expected and has its closing slash on the line`() {
        assertEquals("x = _${blanks(5)}g", mask("x = /[}{]/g"))
        assertEquals("f(_${blanks(3)})", mask("f(/a}/)"))
        assertEquals("return _${blanks(2)}", mask("return /}/"))
        assertEquals("_${blanks(2)}.test(x)", mask("/{/.test(x)"))
        assertEquals("x = _${blanks(6)}", mask("x = /[/]\\//"))
        assertEquals("x = _${blanks(5)}", mask("x = /a\\/b/"))
    }

    @Test(timeout = LINEAR_TIME_MS)
    fun `a regular expression that is never closed is looked for once on a line, however many slashes the line has`() {
        val line = "x = (" + "/[".repeat(400_000)
        assertEquals(line, mask(line))
        val lines = (1..20_000).joinToString("\n") { "x = (" + "/[".repeat(50) }
        assertEquals(lines, mask(lines))
        assertEquals("(/[ /x/", mask("(/[ /x/"))
        assertEquals("(/[ /x/\n(_${blanks(2)}", mask("(/[ /x/\n(/a/"))
    }

    @Test
    fun `a slash that follows an operand, or has no closing slash on its line, is a division`() {
        val divisions = listOf(
            "a / b / c", "x = (a) / 2 / 3", "x = / b\n/ c", "return / b", "returns / 2 / 3", "<a b={c}/> <d/>", "</div>", "x = /a\\",
            "x = /[a/", "x = /a\\\nb/",
        )
        divisions.forEach { assertEquals(it, mask(it)) }
    }

    private companion object {
        /**
         * What a linear scan of these inputs takes is well under a second; the inputs are sized so that a quadratic one takes
         * minutes (the old regular-expression look-ahead took 2 minutes on 400,000 pairs), so a regression fails here instead of
         * hanging the build.
         */
        const val LINEAR_TIME_MS = 10_000L
    }

    @Test
    fun `Kotlin code keeps only code, with the same offsets and line breaks`() {
        val text = "fun a() { // c\n  val s = \"x{\${y}z\" /* d */\n  val c = '}'\n}\n"
        val code = kotlin(text)
        assertEquals(text.length, code.length)
        assertEquals("fun a() { ${blanks(4)}\n  val s = \"${blanks(4)}y${blanks(11)}\n  val c = '${blanks(2)}\n}\n", code)
    }

    @Test
    fun `Kotlin raw strings, nested comments and annotations`() {
        assertEquals("val r = \"${blanks(2)}\n${blanks(5)}\n${blanks(3)}", kotlin("val r = \"\"\"\n  } x\n\"\"\""))
        assertEquals("a ${blanks(17)} b", kotlin("a /* x /* y */ z */ b"))
        assertEquals("@Suppress(\"${blanks(2)}) fun f()", kotlin("@Suppress(\"x\") fun f()"))
    }

    @Test
    fun `a Kotlin backtick name reads as one identifier and a lone backtick as a character`() {
        assertEquals("fun ${"_".repeat(10)}() = 1", kotlin("fun `a { if }`() = 1"))
        assertEquals("fun _ ", kotlin("fun ` "))
    }
}
