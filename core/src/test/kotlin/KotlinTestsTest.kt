package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.KotlinLexer
import ch.nokillswit.anubis.checks.KotlinTests
import ch.nokillswit.anubis.checks.KotlinTokens
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the Kotlin side of `pyramid-shape` reads from a test file: the tests it declares, and the harness it names. */
class KotlinTestsTest {
    private fun count(text: String) = KotlinTests.count(KotlinLexer(text).lex().code())

    private fun names(text: String) = KotlinTests.namesHarness(KotlinLexer(text).lex().code())

    @Test
    fun `a test is an annotation named Test in code, however it is qualified`() {
        assertEquals(1, count("@Test fun a() {}"))
        assertEquals(1, count("@kotlin.test.Test fun a() {}"))
        assertEquals(1, count("@org.junit.jupiter.api.Test fun a() {}"))
        assertEquals(1, count("@Test(timeout = 5) fun a() {}"))
        assertEquals(4, count("@ParameterizedTest @RepeatedTest(3) @TestFactory @TestTemplate fun a() {}"))
        assertEquals(
            3,
            count("class A {\n    @Test\n    fun `a b`() {}\n\n    @Test\n    fun `c @Test d`() {}\n\n    @Test fun `e`() {}\n}\n"),
        )
    }

    @Test
    fun `what only looks like a test declares none`() {
        val none = listOf(
            "// @Test", "/* @Test */", "/** @Test */", "val s = \"@Test\"", "val s = \"\"\" @Test \"\"\"", "fun `a @Test name`() {}",
            "@BeforeTest fun a() {}", "@AfterTest fun a() {}", "@TestOnly fun a() {}", "@Tests fun a() {}", "@MyTest fun a() {}",
            "@Suppress(\"x\") fun a() {}", "val n = this@Outer.name", "val a = 1 @", "",
        )
        none.forEach { assertEquals(0, count(it), it) }
    }

    @Test
    fun `the known errors are the ones the KDoc names`() {
        assertEquals(1, count("@[Test Ignore] fun a() {}"))
        assertEquals(0, count("@[Inject Test] fun a() {}"))
        assertEquals(1, count("@Ignore @Test fun a() {}"))
        assertEquals(1, count("fun a() = run { return@Test }"))
    }

    @Test
    fun `a file names a harness in an import or written out, never in a comment or a string`() {
        KotlinTests.HARNESSES.forEach { name ->
            val import = if (name.endsWith(".")) "import ${name}X" else "import $name"
            assertEquals(true, names("$import\n"), import)
        }
        assertEquals(true, names("val s = java.net.ServerSocket(0)"))
        assertEquals(false, names("// import java.sql.Connection"))
        assertEquals(false, names("val s = \"org.testcontainers.containers\""))
        listOf("java.net.URI", "io.ktor.server.application.Application", "io.ktor.client.HttpClient", "kotlin.test.Test").forEach {
            assertEquals(false, names("import $it\n"), it)
        }
        assertEquals(true, names("import java.sql.SQLException\n"))
    }

    @Test
    fun `the harness list is the one DESIGN names`() {
        assertEquals(
            listOf(
                "io.ktor.server.testing.", "io.ktor.server.engine.", "io.ktor.server.netty.", "io.ktor.server.cio.",
                "org.testcontainers.",
                "java.sql.", "javax.sql.", "io.r2dbc.", "org.jetbrains.exposed.", "org.flywaydb.", "org.postgresql.",
                "com.zaxxer.hikari.",
                "com.github.tomakehurst.wiremock.", "org.wiremock.", "okhttp3.mockwebserver.", "com.sun.net.httpserver.",
                "java.net.ServerSocket", "java.net.http.",
                "org.apache.kafka.",
            ),
            KotlinTests.HARNESSES,
        )
    }

    @Test
    fun `an annotation's simple name is its last segment`() {
        listOf("kotlin.test.Test" to "Test", "file:Suppress" to "Suppress", "[Test" to "Test", "Test" to "Test", "a." to "").forEach {
            assertEquals(it.second, KotlinTokens.simpleName(it.first, 0, it.first.length), it.first)
        }
    }
}
