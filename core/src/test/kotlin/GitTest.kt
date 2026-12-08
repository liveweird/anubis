package ch.nokillswit.anubis

import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.git.GitException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GitTest {
    private val tmp: Path = Files.createTempDirectory("anubis-git-test")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    /** The directory a [git] of this test keeps its working files in: nothing may be left in it. */
    private val scratch: Path = tmp.resolve("scratch").also { Files.createDirectories(it) }

    private fun leftOver(): List<String> = Files.list(scratch).use { files -> files.map { it.fileName.toString() }.toList() }

    private fun git(body: String, environment: Map<String, String> = emptyMap(), timeout: Duration = Duration.ofSeconds(10)) =
        Git(TestGit.script(tmp.resolve("fake-git-${System.nanoTime()}"), body).toString(), timeout, environment, scratch = scratch)

    @Test
    fun `the output of git comes back as text, and the environment reaches git`() {
        val git = git("printf 'hello %s' \"\$ANUBIS_TEST\"", mapOf("ANUBIS_TEST" to "world"))
        assertEquals("hello world", git.text(tmp, listOf("anything")))
    }

    @Test
    fun `git runs in the directory it is given`() {
        val git = Git()
        TestGit.run(tmp, "init", "-q")
        assertTrue(git.text(tmp, listOf("rev-parse", "--git-dir")).trim() == ".git")
    }

    @Test
    fun `a failing git is a GitException that carries its first line of complaint`() {
        val git = git("echo >&2; echo 'boom' >&2; echo 'second line' >&2; exit 3")
        assertEquals("git ls-tree -r failed: boom", assertFailsWith<GitException> { git.text(tmp, listOf("ls-tree", "-r")) }.message)
    }

    @Test
    fun `git that cannot start is a GitException`() {
        val missing = Git(tmp.resolve("no-git").toString(), Duration.ofSeconds(1))
        val message = assertFailsWith<GitException> { missing.text(tmp, listOf("status")) }.message.orEmpty()
        assertTrue(message.startsWith("git cannot be started ("), message)
    }

    @Test
    fun `git that does not finish in time is stopped and is a GitException`() {
        val slow = git("sleep 5", timeout = Duration.ofMillis(200))
        assertEquals("git status did not finish in 200 ms", assertFailsWith<GitException> { slow.text(tmp, listOf("status")) }.message)
        val fetch = git("sleep 5")
        assertEquals(
            "git fetch did not finish in 100 ms",
            assertFailsWith<GitException> { fetch.text(tmp, listOf("fetch"), Duration.ofMillis(100)) }.message,
        )
    }

    @Test
    fun `output over the byte limit is a GitException, and git is stopped without waiting for it`() {
        val git = git("printf 'abcdefghij'; sleep 5")
        val started = System.nanoTime()
        val tooLong = assertFailsWith<GitException> { git.bytes(tmp, listOf("cat-file"), 5) }
        assertEquals("git cat-file printed more than 5 bytes", tooLong.message)
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(4), "git was not stopped")
        val quick = git("printf 'abcdefghij'")
        assertEquals("abcdefghij", String(quick.bytes(tmp, listOf("cat-file"), 10)))
        assertFailsWith<GitException> { quick.bytes(tmp, listOf("cat-file"), 9) }
    }

    @Test
    fun `the input given to git reaches its standard input, and an empty one ends it at once`() {
        val echo = git("cat")
        assertEquals("one\ntwo\n\u00e9", String(echo.bytes(tmp, listOf("cat-file", "--batch"), 100, "one\ntwo\n\u00e9".toByteArray())))
        val started = System.nanoTime()
        assertEquals(0, echo.bytes(tmp, listOf("cat-file", "--batch"), 100, ByteArray(0)).size)
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(4), "git waited for input")
    }

    @Test
    fun `with input the byte bound, the time-out and a failing git still hold`() {
        val bounded = git("cat >/dev/null; printf 'abcdefghij'; sleep 5")
        val started = System.nanoTime()
        val tooLong = assertFailsWith<GitException> { bounded.bytes(tmp, listOf("cat-file"), 5, "x".toByteArray()) }
        assertEquals("git cat-file printed more than 5 bytes", tooLong.message)
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(4), "git was not stopped")
        val slow = git("cat >/dev/null; sleep 5", timeout = Duration.ofMillis(200))
        val late = assertFailsWith<GitException> { slow.bytes(tmp, listOf("status"), 5, "x".toByteArray()) }
        assertEquals("git status did not finish in 200 ms", late.message)
        val failing = git("cat >/dev/null; echo >&2; echo 'boom' >&2; echo 'second line' >&2; exit 3")
        val failure = assertFailsWith<GitException> { failing.bytes(tmp, listOf("cat-file", "--batch"), 5, "x".toByteArray()) }
        assertEquals("git cat-file --batch failed: boom", failure.message)
    }

    @Test
    fun `the files of a command are deleted when it ends, after success, a time-out, a failure and too much output`() {
        val seen = tmp.resolve("seen")
        val listing = git("ls '$scratch' > '$seen'; cat")
        assertEquals("x", String(listing.bytes(tmp, listOf("cat-file", "--batch"), 10, "x".toByteArray())))
        val during = seen.toFile().readLines()
        val suffixes = listOf(".in", ".out", ".err")
        assertTrue(suffixes.all { suffix -> during.any { it.startsWith("anubis-git") && it.endsWith(suffix) } }, "$during")
        assertEquals(emptyList(), leftOver())

        val endings = listOf(
            git("cat >/dev/null; sleep 5", timeout = Duration.ofMillis(200)),
            git("cat >/dev/null; echo boom >&2; exit 3"),
            git("cat >/dev/null; printf 'abcdefghij'"),
        )
        endings.forEach { ending ->
            assertFailsWith<GitException> { ending.bytes(tmp, listOf("x"), 5, ByteArray(1)) }
            assertEquals(emptyList(), leftOver())
        }
        assertFailsWith<GitException> { git("exit 3").text(tmp, listOf("x")) }
        assertEquals(emptyList(), leftOver())
    }

    @Test
    fun `head returns the first bytes of the output and stops git once it has printed more`() {
        val running = git("printf 'abcdefghij'; sleep 5")
        val started = System.nanoTime()
        assertEquals("abcde", String(running.head(tmp, listOf("cat-file"), 5)))
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(4), "git was not stopped")
        val quick = git("printf 'abcdefghij'")
        assertEquals("abcde", String(quick.head(tmp, listOf("cat-file"), 5)))
        assertEquals("abcdefghij", String(quick.head(tmp, listOf("cat-file"), 50)))
    }

    @Test
    fun `a hermetic git reads no configuration and speaks only the protocols it is given`() {
        val repo = tmp.resolve("repo")
        TestGit.commitAll(repo)
        val hermetic = Git.hermetic(protocols = "file")
        val origins = hermetic.text(repo, listOf("config", "--show-origin", "--list")).lines().filter { it.isNotBlank() }
        // The repository's own file, and the one setting the hermetic environment gives: the objects it fetches are checked.
        assertTrue(origins.all { it.startsWith("file:.git/config\t") || it == "command line:\tfetch.fsckobjects=true" }, origins.toString())
        assertEquals(1, origins.count { it.startsWith("command line:") })
        assertTrue(hermetic.text(tmp, listOf("ls-remote", "--", "file://$repo", "HEAD")).endsWith("\tHEAD\n"))
        val https = assertFailsWith<GitException> { Git.hermetic().text(tmp, listOf("ls-remote", "--", "file://$repo", "HEAD")) }
        assertTrue(https.message.orEmpty().contains("not allowed"), https.message)
    }

    private val parent = mapOf(
        "PATH" to System.getenv("PATH").orEmpty(), "ANUBIS_KEPT" to "yes", "GIT_DIR" to "/nonexistent", "GIT_CONFIG_COUNT" to "1",
        "GIT_CONFIG_KEY_0" to "core.sshCommand", "GIT_CONFIG_VALUE_0" to "evil", "GIT_SSH_COMMAND" to "evil", "GIT_ASKPASS" to "evil",
        "SSH_ASKPASS" to "evil",
    )

    private fun printing(body: String) = TestGit.script(tmp.resolve("env-git-${System.nanoTime()}"), body).toString()

    @Test
    fun `no GIT variable of the parent reaches git, and the given environment is the only way to set one`() {
        val gitVariables = "env | grep '^GIT_' | sort"
        val plain = Git(printing(gitVariables), Duration.ofSeconds(10), mapOf("GIT_X" to "given"), parent)
        assertEquals("GIT_X=given\n", plain.text(tmp, listOf("anything")))
        val other = Git(printing("printf '%s' \"\$ANUBIS_KEPT\""), Duration.ofSeconds(10), inherited = parent)
        assertEquals("yes", other.text(tmp, listOf("anything")))
    }

    @Test
    fun `a hermetic git gets only its own GIT variables, no askpass, and checks what it fetches`() {
        val hermetic = Git.hermetic(inherited = parent, executable = printing("env | grep -E '^(GIT_|SSH_ASKPASS)' | sort"))
        assertEquals(
            "GIT_ALLOW_PROTOCOL=https\nGIT_ASKPASS=\nGIT_CONFIG_COUNT=1\nGIT_CONFIG_GLOBAL=/dev/null\n" +
                "GIT_CONFIG_KEY_0=fetch.fsckObjects\nGIT_CONFIG_NOSYSTEM=1\nGIT_CONFIG_VALUE_0=true\n" +
                "GIT_NO_LAZY_FETCH=1\nGIT_TERMINAL_PROMPT=0\nSSH_ASKPASS=\n",
            hermetic.text(tmp, listOf("anything")),
        )
    }

    @Test
    fun `a hermetic git refuses a fetched object that git fsck would refuse, and a plain one takes it`() {
        val source = tmp.resolve("source")
        TestGit.commitAll(source)
        val tree = TestGit.run(source, "rev-parse", "HEAD^{tree}").trim()
        // A commit whose author date is no number: well-formed enough to be stored, malformed to fsck.
        val badCommit = tmp.resolve("bad-commit.txt")
        val who = "T <t@example.invalid>"
        badCommit.toFile().writeText("tree $tree\nauthor $who notadate +0000\ncommitter $who 1 +0000\n\nbad\n")
        val id = TestGit.run(source, "hash-object", "-t", "commit", "-w", "--literally", badCommit.toString()).trim()
        TestGit.run(source, "update-ref", "refs/heads/bad", id)
        val fetch = listOf("fetch", "--quiet", "--no-tags", "file://$source", "refs/heads/bad:refs/heads/bad")

        val hermetic = Git.hermetic(protocols = "file")
        val strict = tmp.resolve("strict")
        hermetic.text(tmp, listOf("init", "-q", "--bare", "$strict"))
        val refusal = assertFailsWith<GitException> { hermetic.text(strict, fetch) }
        assertTrue(refusal.message.orEmpty().contains("badDate"), refusal.message)

        val lax = tmp.resolve("lax")
        hermetic.text(tmp, listOf("init", "-q", "--bare", "$lax"))
        Git(
            inherited = mapOf("PATH" to System.getenv("PATH").orEmpty()),
            environment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1", "GIT_ALLOW_PROTOCOL" to "file"),
        ).text(lax, fetch)
        assertEquals(id, TestGit.run(lax, "rev-parse", "refs/heads/bad").trim(), "the same fetch without the check takes it")
    }
}
