package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ScriptCode
import ch.nokillswit.anubis.checks.ScriptTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the script side of `pyramid-shape` reads from a test file: the tests it declares. */
class ScriptTestsTest {
    private fun count(text: String) = ScriptTests.count(ScriptCode.mask(text))

    @Test
    fun `a test is a call of a bare it or test, and an each is one`() {
        assertEquals(1, count("it(\"a\", () => {})"))
        assertEquals(1, count("test(\"a\", async ({ page }) => {})"))
        assertEquals(1, count("it.each([1, 2])(\"n %i\", () => {})"))
        assertEquals(1, count("test.each`\n  a | b\n  \${1} | \${2}\n`(\"adds\", ({ a, b }) => {})"))
        assertEquals(2, count("describe(\"g\", () => { it(\"a\", f); it(\"b\", f) })"))
        assertEquals(1, count("test(\"starts at offset zero\", f)"))
    }

    @Test
    fun `what only looks like a test call declares none`() {
        val none = listOf(
            "// it(\"x\")", "/* test(\"x\") */", "const s = \"it('x')\"", "const s = `test(\"x\")`", "t.test(\"sub\")",
            "suite.it(\"x\")", "test.describe(\"g\", () => {})", "test.beforeEach(() => {})", "test.step(\"s\")", "test.use({})",
            "describe.each([1])(\"g\", () => {})", "import { it, test } from \"vitest\"", "const test = base",
            "items(1)", "testing(1)", "attest(1)", "_test(1)", "\$it(1)", "it2(1)", "tests(1)", "at(1)", "text(1)",
            "const a = test", "const b = it", "",
        )
        none.forEach { assertEquals(0, count(it), it) }
    }

    @Test
    fun `the known errors are the ones the KDoc names`() {
        listOf("it.skip(\"x\")", "test.only(\"x\")", "it.todo(\"x\")", "test.fixme(\"x\")", "it.concurrent(\"x\")").forEach {
            assertEquals(0, count(it), it)
        }
        assertEquals(0, count("test (\"x\")"))
        assertEquals(0, count("it<T>(\"x\")"))
        assertEquals(2, count("function test(a) {}\ntest(1)\n"))
    }

    @Test
    fun `a long file is read in one pass`() {
        assertEquals(200_000, count("it(".repeat(200_000)))
    }
}
