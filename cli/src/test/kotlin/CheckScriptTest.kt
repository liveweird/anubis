package ch.nokillswit.anubis.cli

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `scripts/check.sh` (0.43.0): `anubis try` in a one-off container of the runner's image, over the stub `docker` of
 * [ScheduleScriptBase] (its own `build` and `run`) and a real `git` for the host-side checks of a path.
 */
class CheckScriptTest : ScheduleScriptBase() {
    private val image = "anubis-check-runner:latest"

    /** A PATH with the stub `docker` and the system's real `git` (the stub `git` of the base answers every `rev-parse` with a hash). */
    private val checkBin = Files.createDirectories(tmp.resolve("check-bin")).also {
        Files.createSymbolicLink(it.resolve("docker"), stubBin.resolve("docker"))
    }
    private val checkPath = "$checkBin:${System.getenv("PATH")}"

    private fun git(dir: Path, vararg args: String) {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString()) + args).redirectErrorStream(true).apply {
            environment()["GIT_CONFIG_GLOBAL"] = "/dev/null"
            environment()["GIT_CONFIG_NOSYSTEM"] = "1"
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0, "git ${args.toList()}: $output")
    }

    private fun repoAt(name: String): Path = Files.createDirectories(tmp.resolve(name)).also { git(it, "init", "-q", "-b", "main") }

    private fun check(vararg args: String, extra: Map<String, String> = emptyMap(), path: String = checkPath): Result {
        val out = tmp.resolve("check-out.txt").toFile()
        val err = tmp.resolve("check-err.txt").toFile()
        val process = ProcessBuilder("bash", "scripts/check.sh", *args).directory(repo).redirectOutput(out).redirectError(err).apply {
            environment().apply {
                keys.filter { it.startsWith("ANUBIS_") || it.startsWith("STUB_") }.forEach { remove(it) }
                put("HOME", home.toString())
                put("PATH", path)
                putAll(extra)
            }
        }.start()
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "check.sh ${args.toList()} did not finish")
        return Result(process.exitValue(), out.readText(), err.readText()).also { outputs += it.out + it.err }
    }

    private fun refused(result: Result, message: String) {
        assertEquals(2, result.code, result.out + result.err)
        assertEquals("check: $message\n", result.err)
        assertEquals("", result.out)
        assertEquals(emptyList(), calls(), "nothing reaches docker")
    }

    /** The `docker run` call's arguments up to and including the image, and what follows it. */
    private fun run() = calls().single { it.first == "run" }.args

    @Test
    fun `a call that is not a pack or check id and a target is refused with the usage line, exit 2, before any docker call`() {
        listOf(emptyArray(), arrayOf("tests.v1"), arrayOf("tests.v1", ".", "extra")).forEach {
            val result = check(*it)
            assertEquals(2, result.code)
            assertEquals("usage: scripts/check.sh <pack|check> <path|https URL>\n", result.err)
            assertEquals("", result.out)
        }
        val path = repoAt("widgets").toString()
        listOf("", "Tests.v1", ".tests", "-x", "tests v1", "tests;rm").forEach {
            refused(check(it, path), "'$it' is not a pack or check id (lowercase letters, digits, . and -)")
        }
        assertEquals(emptyList(), calls())
    }

    @Test
    fun `a target that is not an https URL or a git work tree is refused, whatever it looks like`() {
        listOf(
            "ssh://git@github.com/acme/widgets", "http://github.com/acme/widgets", "file:///etc", "git@github.com:acme/widgets.git",
        ).forEach {
            refused(check("tests.v1", it), "only an https:// URL or a path is supported, not '$it'")
        }
        refused(check("tests.v1", "https://github.com/acme/wid gets"), "the URL holds a space or a control character")
        val missing = tmp.resolve("missing").toString()
        refused(check("tests.v1", missing), "$missing is not a directory")
        val file = Files.writeString(tmp.resolve("a-file"), "x").toString()
        refused(check("tests.v1", file), "$file is not a directory")
        val plain = Files.createDirectories(tmp.resolve("plain")).toString()
        refused(check("tests.v1", plain, extra = mapOf("GIT_CEILING_DIRECTORIES" to tmp.toString())), "$plain is not in a git work tree")
    }

    @Test
    fun `a mount that cannot be carried is refused, a linked worktree, a name or a path a mount would split`() {
        val main = repoAt("main-checkout")
        git(main, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "--allow-empty", "-m", "first")
        val linked = tmp.resolve("linked")
        git(main, "worktree", "add", "-q", linked.toString())
        refused(
            check("tests.v1", linked.toString()),
            "${linked.toRealPath()} is a linked worktree or a submodule (its git directory is outside what a mount carries): " +
                "check its main checkout, or its https URL",
        )
        val odd = repoAt("odd name")
        refused(
            check("tests.v1", odd.toString()),
            "the repo's directory name 'odd name' is not one that can be mounted (letters, digits, . _ -)",
        )
        val colon = tmp.resolve("with:colon")
        Files.createDirectories(colon.resolve("widgets"))
        git(colon.resolve("widgets"), "init", "-q")
        val widgets = colon.resolve("widgets")
        refused(check("tests.v1", widgets.toString()), "the repo's path ($widgets) holds a ':', which a mount cannot carry")
        // A relative token file that exists (the script's cwd is the repo root) is refused before anything runs.
        val relative = mapOf("ANUBIS_GITHUB_TOKEN_FILE" to "build.gradle.kts")
        refused(check("tests.v1", main.toString(), extra = relative), "the GitHub token file must be an absolute path")
        val bare = Files.createDirectories(tmp.resolve("bare-bin"))
        listOf("id", "dirname", "basename", "ls", "git").forEach { tool ->
            val real = listOf("/usr/bin", "/bin").map { Path.of("$it/$tool") }.first { Files.exists(it) }
            Files.createSymbolicLink(bare.resolve(tool), real)
        }
        refused(check("tests.v1", main.toString(), path = bare.toString()), "docker is not on the PATH")
    }

    @Test
    fun `a path is built into the image and mounted read-only at its name, a subdirectory by its top level, in a bounded container`() {
        val top = repoAt("widgets").toRealPath()
        val sub = Files.createDirectories(top.resolve("src/deep"))
        val result = check("docs.v2", sub.toString())
        assertEquals(0, result.code, result.err)

        val c = calls()
        assertEquals(listOf("build", "run"), c.map { it.first }, c.map { it.line() }.toString())
        val build = c[0].args
        assertEquals(listOf("build", "--target", "runner", "--tag", image), build.take(5))
        assertEquals(listOf("ANUBIS_VERSION=$version", "ANUBIS_REVISION", "ANUBIS_DIRTY"), build.filter { it.startsWith("ANUBIS_") }.map {
            if (it.startsWith("ANUBIS_VERSION")) it else it.substringBefore('=')
        })
        assertEquals("$repo", build.last())

        val args = c[1].args
        val uid = "${id("-u")}:${id("-g")}"
        val expected = listOf(
            "run", "--rm", "--user", uid, "--read-only", "--tmpfs", "/tmp:size=256m",
            "--ulimit", "fsize=1073741824", "--cap-drop", "ALL",
            "--security-opt", "no-new-privileges:true", "--memory", "1g", "--pids-limit", "256", "--dns-search", ".",
            "--dns-option", "ndots:0", "--env", "ANUBIS_WORKSPACE=/tmp/workspace",
            "--volume", "$token:/run/secrets/github.token:ro", "--env", "ANUBIS_GITHUB_TOKEN_FILE=/run/secrets/github.token",
            "--volume", "$top:/repos/widgets:ro",
            "--entrypoint", "/app/bin/anubis", image, "try", "docs.v2", "--repo", "/repos/widgets",
        )
        assertEquals(expected, args)
        // Nothing of the stores, Toadie or the report key; the default network only; nothing published.
        val given = args.joinToString(" ")
        listOf("--network", "toadie", "STORE_URL", "TOADIE", "report.key", "--publish", "-p ", "--privileged").forEach {
            assertFalse(it in given, "the container is given $it: $given")
        }
        assertEquals(
            "check: reads the committed HEAD of $top (uncommitted changes are not seen); " +
                "checks that read CI from GitHub need the repo's https URL\nstub image build output\n",
            result.err,
        )
        assertEquals("stub run: ${args.joinToString(" ")}\n", result.out, "stdout is the container's, build output is on stderr")
        assertFalse("stub image build output" in result.out)
    }

    @Test
    fun `a URL is passed as it is, with no mount of a repo`() {
        val result = check("tests.v1", "https://github.com/liveweird/toadie")
        assertEquals(0, result.code, result.err)
        assertEquals(
            "check: reads https://github.com/liveweird/toadie as pushed (a shallow fetch of its default branch)\nstub image build output\n",
            result.err,
        )
        val args = run()
        assertEquals(listOf("try", "tests.v1", "--repo", "https://github.com/liveweird/toadie"), args.takeLast(4))
        assertEquals(listOf("$token:/run/secrets/github.token:ro"), args.filterIndexed { i, _ -> i > 0 && args[i - 1] == "--volume" })
        assertFalse(args.any { it.contains("/repos/") })
    }

    @Test
    fun `the token is mounted read-only when its file exists, not otherwise, and its content never reaches the output`() {
        val url = "https://github.com/acme/widgets"
        val own = Files.writeString(tmp.resolve("other.token"), "OTHER-TOKEN-CONTENT")
        Files.setPosixFilePermissions(own, PosixFilePermissions.fromString("rw-------"))
        val result = check("tests.v1", url, extra = mapOf("ANUBIS_GITHUB_TOKEN_FILE" to own.toString()))
        assertEquals(0, result.code, result.err)
        assertTrue("$own:/run/secrets/github.token:ro" in run())
        assertTrue("ANUBIS_GITHUB_TOKEN_FILE=/run/secrets/github.token" in run())
        assertFalse("OTHER-TOKEN-CONTENT" in result.out + result.err)

        Files.deleteIfExists(callsFile)
        Files.delete(token)
        val without = check("tests.v1", url)
        assertEquals(0, without.code, without.err)
        assertFalse(run().any { it.contains("github.token") || it.contains("secrets") }, run().toString())
        assertEquals(
            "check: no GitHub token file ($token): GitHub-based checks run unauthenticated (60 requests an hour) and may not measure\n" +
                "check: reads $url as pushed (a shallow fetch of its default branch)\nstub image build output\n",
            without.err,
        )
    }

    @Test
    fun `a token file its group or others can read is refused before anything is built`() {
        val loose = Files.writeString(tmp.resolve("loose.token"), "LOOSE-TOKEN-CONTENT")
        Files.setPosixFilePermissions(loose, PosixFilePermissions.fromString("rw-r--r--"))
        val result = check("tests.v1", "https://github.com/acme/widgets", extra = mapOf("ANUBIS_GITHUB_TOKEN_FILE" to loose.toString()))
        assertEquals(2, result.code)
        assertEquals("check: the GitHub token file $loose can be reached by its group or others: chmod 600 it\n", result.err)
        assertFalse("LOOSE-TOKEN-CONTENT" in result.out + result.err)
        assertFalse(Files.exists(callsFile), "docker was called")
    }

    @Test
    fun `the container's exit code is the script's, and an image that does not build stops it with exit 3 and nothing run`() {
        listOf("0", "1", "2", "3").forEach { exit ->
            Files.deleteIfExists(callsFile)
            val result = check("tests.v1", "https://github.com/acme/widgets", extra = mapOf("STUB_RUN_EXIT" to exit))
            assertEquals(exit.toInt(), result.code, result.err)
        }
        Files.deleteIfExists(callsFile)
        val unbuilt = check("tests.v1", "https://github.com/acme/widgets", extra = mapOf("STUB_IMAGE_BUILD_EXIT" to "1"))
        assertEquals(3, unbuilt.code)
        assertEquals("", unbuilt.out)
        assertTrue(unbuilt.err.endsWith("check: the image did not build\n"), unbuilt.err)
        assertEquals(listOf("build"), calls().map { it.first })
    }
}
