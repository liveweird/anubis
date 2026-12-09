package ch.nokillswit.anubis.cli

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/** `ops/schedule/anubis-due`'s git floor (0.28.0): a git older than 2.43.0, or one whose version is not read, is refused with exit 78. */
class DueGitFloorTest : DueLoopBase() {
    private fun gitSays(version: String?, code: Int = 0): Map<String, String> =
        mapOf("STUB_GIT_VERSION" to (version ?: ""), "STUB_GIT_EXIT" to "$code")

    @Test
    fun `a git at the floor or above is accepted, whichever way it prints its version, by the loop and by once`() {
        listOf(
            "git version 2.43.0", "git version 2.43.1", "git version 2.56.1", "git version 2.44.0-rc1", "git version 3.0.0",
            "git version 10.0.0", "git version 2.43", "git version 2.43.0.windows.1", "git version 2.43.0 (Apple Git-154)",
            "git version 02.043.000",
        ).forEach { version ->
            val (code, text) = once(env = gitSays(version))
            assertEquals(0, code, "$version: $text")
        }
        val loop = start(env = gitSays("git version 2.43.0") + mapOf("ANUBIS_DUE_FIRST_DELAY" to "100"))
        await("the banner") { loop.text().contains("anubis-due started") }
        loop.process.destroy()
        assertEquals(0, finish(loop))
        assertEquals(10, callLines().count { it.startsWith("timeout ") })
    }

    @Test
    fun `a git older than the floor is refused with exit 78 before anything runs, by the loop and by once`() {
        listOf(
            "git version 2.42.9" to "2.42.9", "git version 2.39.5 (Apple Git-154)" to "2.39.5", "git version 1.99.99" to "1.99.99",
            "git version 2.9" to "2.9.0", "git version 0.1.0" to "0.1.0",
        ).forEach { (version, shown) ->
            val expected = "anubis-due: git $shown is older than the floor 2.43.0; refusing to run\n"
            val single = start("once", env = gitSays(version))
            assertEquals(78, finish(single), version)
            assertEquals(expected, single.errors(), version)
            assertEquals("", single.text(), version)
            val loop = start(env = gitSays(version))
            assertEquals(78, finish(loop), version)
            assertEquals(expected, loop.errors(), version)
            assertEquals("", loop.text(), "the loop did not even start: $version")
        }
        assertEquals(emptyList(), callLines())
        assertEquals(emptyList(), leftovers(), "no lock was made")
    }

    @Test
    fun `a git whose version is not read is refused too, with a message of its own, and nothing runs`() {
        listOf<Pair<String?, String>>(
            "not git at all" to "not git at all", "git version" to "git version", "git version x.y.z" to "git version x.y.z",
            "git version 2.x" to "git version 2.x", "git version 2.1234567890.0" to "git version 2.1234567890.0",
            null to "nothing", "xgit version 2.50.0" to "xgit version 2.50.0",
        ).forEach { (version, shown) ->
            val expected = "anubis-due: cannot read git's version (git --version said: $shown); refusing to run\n"
            val single = start("once", env = gitSays(version))
            assertEquals(78, finish(single), "$version")
            assertEquals(expected, single.errors(), "$version")
            val loop = start(env = gitSays(version))
            assertEquals(78, finish(loop), "$version")
            assertEquals(expected, loop.errors(), "$version")
        }
        // A git that fails, or that is not there, is the same.
        val failing = start("once", env = gitSays("git version 2.50.0", code = 1))
        assertEquals(78, finish(failing))
        assertEquals("anubis-due: cannot read git's version (git --version said: nothing); refusing to run\n", failing.errors())
        assertEquals(emptyList(), callLines())
    }

    @Test
    fun `no git on the PATH is refused as an unread version, and a version with odd bytes is shown cut and printable`() {
        val bare = Files.createDirectories(tmp.resolve("bare-path"))
        listOf("dirname").forEach { Files.createSymbolicLink(bare.resolve(it), Path.of("/usr/bin/$it")) }
        val run = start("once", env = mapOf("PATH" to bare.toString()))
        assertEquals(78, finish(run))
        assertEquals("anubis-due: cannot read git's version (git --version said: nothing); refusing to run\n", run.errors())

        val odd = start("once", env = gitSays("git version ${"\u0007"}" + "x".repeat(200)))
        assertEquals(78, finish(odd))
        val said = odd.errors().substringAfter("said: ").substringBefore("); refusing")
        assertEquals("git version ?" + "x".repeat(67), said)
    }

    @Test
    fun `a bad setting is still exit 64, and the git is asked only after the settings are read`() {
        val (code, _) = once(env = gitSays("git version 1.0.0") + mapOf("ANUBIS_DUE_MAX_SECONDS" to "0"))
        assertEquals(64, code)
        val usage = start("now", env = gitSays("git version 1.0.0"))
        assertEquals(64, finish(usage))
    }
}
