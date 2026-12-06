package ch.nokillswit.anubis.cli

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CliTest {
    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err)
        return Result(code, out.toString(), err.toString())
    }

    @Test
    fun `no arguments, help and --help print the usage and succeed`() {
        listOf(arrayOf(), arrayOf("help"), arrayOf("--help")).forEach { args ->
            val result = anubis(*args)
            assertEquals(ExitCode.OK, result.code)
            assertEquals(USAGE + "\n", result.out)
            assertEquals("", result.err)
        }
    }

    @Test
    fun `--version prints the version the build declares`() {
        val declared = Regex("""^version = "([^"]+)"$""", RegexOption.MULTILINE)
            .find(File(System.getProperty("repo.root"), "build.gradle.kts").readText())
            ?.groupValues?.get(1)
        val result = anubis("--version")
        assertEquals(ExitCode.OK, result.code)
        assertEquals("anubis $declared\n", result.out)
    }

    @Test
    fun `a missing or version-less properties resource fails loudly instead of printing a blank version`() {
        assertEquals("/no-such.properties is missing", assertFailsWith<IllegalStateException> { appVersion("/no-such.properties") }.message)
        assertEquals(
            "/no-version.properties has no version",
            assertFailsWith<IllegalStateException> { appVersion("/no-version.properties") }.message,
        )
    }

    @Test
    fun `an unknown command line is a usage error on stderr`() {
        listOf(arrayOf("frobnicate"), arrayOf("help", "extra")).forEach { args ->
            val result = anubis(*args)
            assertEquals(ExitCode.USAGE, result.code)
            assertEquals("", result.out)
            assertTrue(result.err.startsWith("anubis: unknown command line: ${args.joinToString(" ")}\n"), result.err)
            assertTrue(result.err.contains(USAGE))
        }
    }
}
