package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.TestFiles
import ch.nokillswit.anubis.checks.TestLayer
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which files `pyramid-shape` reads as tests, and the layer of the tests in each. */
class TestFilesTest {
    private val harness = "io.ktor.server.testing.testApplication"

    private fun kotlin(tests: Int, vararg imports: String) =
        imports.joinToString("") { "import $it\n" } + "class T {\n" + (1..tests).joinToString("") { "    @Test fun t$it() {}\n" } + "}\n"

    @Test
    fun `a test file is Kotlin in a test source set, or a script named test or spec`() {
        val tests = listOf(
            "server/src/test/kotlin/ATest.kt", "src/integrationTest/kotlin/B.kt", "src/testFixtures/kotlin/Support.kt",
            "web/src/App.test.tsx", "e2e/tests/login.spec.ts", "e2e/scripts/check.test.mjs", "checker/test/b.test.ts",
        )
        val others = listOf(
            "src/main/kotlin/A.kt", "test/B.kt", "web/src/App.tsx", "web/src/test/setup.ts", "web/src/__tests__/c.ts",
            "e2e/playwright.config.ts", "e2e/perf/home.perf.ts", "cypress/e2e/login.cy.ts", "spec.ts", "a.test.md", "README.md",
            "Makefile",
        )
        tests.forEach { assertEquals(true, TestFiles.isTestFile(it), it) }
        others.forEach { assertEquals(false, TestFiles.isTestFile(it), it) }
    }

    @Test
    fun `a Kotlin test file is integration when its code names a harness, else unit`() {
        val path = "src/test/kotlin/ATest.kt"
        val plain = TestFiles.shape(path, kotlin(2), emptyList())
        assertEquals(TestLayer.UNIT to 2, plain.layer to plain.tests)
        val named = TestFiles.shape(path, kotlin(2, harness), emptyList())
        assertEquals(TestLayer.INTEGRATION to 2, named.layer to named.tests)
        val helper = TestFiles.shape(path, kotlin(0, harness), emptyList())
        assertEquals(TestLayer.INTEGRATION to 0, helper.layer to helper.tests)
    }

    @Test
    fun `a script test file is end-to-end when it is a spec under a directory with an e2e config, else unit`() {
        fun shape(file: String, dirs: List<String>) = TestFiles.shape(file, "test(\"a\", f)\n", dirs).let { it.layer to it.tests }
        assertEquals(TestLayer.E2E to 1, shape("e2e/tests/a.spec.ts", listOf("e2e")))
        assertEquals(TestLayer.UNIT to 1, shape("e2e/tests/a.spec.ts", emptyList()))
        assertEquals(TestLayer.UNIT to 1, shape("web/src/a.spec.ts", listOf("e2e")))
        assertEquals(TestLayer.UNIT to 1, shape("e2e/scripts/a.test.mjs", listOf("e2e")))
        assertEquals(TestLayer.UNIT to 1, shape("e2efoo/a.spec.ts", listOf("e2e")))
        assertEquals(TestLayer.E2E to 1, shape("e2e/visual/tests/a.spec.ts", listOf("web", "e2e/visual")))
        assertEquals(TestLayer.E2E to 1, shape("a.spec.ts", listOf(".")))
        assertEquals(TestLayer.E2E to 1, shape("src/x.spec.ts", listOf(".")))
    }

    @Test
    fun `under a directory is under its whole name, and everything is under the root`() {
        assertEquals(true, TestFiles.isUnder("e2e/a.ts", "e2e"))
        assertEquals(true, TestFiles.isUnder("e2e/a.ts", "."))
        assertEquals(false, TestFiles.isUnder("e2e2/a.ts", "e2e"))
        assertEquals(false, TestFiles.isUnder("a.ts", "e2e"))
    }
}
