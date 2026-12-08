package ch.nokillswit.anubis.git

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

/** git could not answer: the ref is unknown, the directory is not in a repository, git is missing or too slow. */
class GitException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** How long one git command may take by default. */
private const val TIMEOUT_SECONDS = 30L

/** How often a running command's output is measured against its byte limit. */
private const val POLL_MILLIS = 20L

/** What every variable git reads starts with. */
private const val GIT_PREFIX = "GIT_"

/** The environment variables that keep the user's and the system's git configuration out of a command. */
private const val NO_USER_CONFIG = "/dev/null"

/**
 * The one way Anubis runs git: a process per command, with a [timeout], in the [inherited] environment (the parent's by default)
 * minus every `GIT_*` variable of it (a `GIT_DIR`, `GIT_CONFIG_*`, `GIT_SSH_COMMAND` or `GIT_ASKPASS` of the caller must not
 * steer a command), plus [environment], the only way to set one.
 * The output goes to a file, not a pipe: a full pipe would stall git, and the time-out could never fire. Standard error stays
 * apart, so a warning never ends up inside the answer. The files of a command (output, errors, input) live in [scratch] and are
 * deleted when it ends, however it ends.
 */
class Git(
    private val executable: String = "git",
    private val timeout: Duration = Duration.ofSeconds(TIMEOUT_SECONDS),
    private val environment: Map<String, String> = emptyMap(),
    private val inherited: Map<String, String> = System.getenv(),
    private val scratch: Path = Path.of(System.getProperty("java.io.tmpdir")),
) {
    /** The output of `git -C [dir] [args]` as UTF-8; a malformed byte becomes U+FFFD, never an exception. */
    fun text(dir: Path, args: List<String>, timeout: Duration = this.timeout): String =
        String(capture(dir, args, Long.MAX_VALUE, timeout, null).bytes, Charsets.UTF_8)

    /**
     * The output as bytes; more than [maxBytes] of it is a [GitException] (git is stopped as soon as the limit is passed).
     * [input], when given, is what git reads on its standard input (an empty one ends it at once); without one git reads nothing.
     */
    fun bytes(dir: Path, args: List<String>, maxBytes: Long, input: ByteArray? = null): ByteArray {
        val captured = capture(dir, args, maxBytes, timeout, input)
        if (captured.truncated) throw GitException("git ${args.joinToString(" ")} printed more than $maxBytes bytes")
        return captured.bytes
    }

    /** The first [maxBytes] of the output (all of it when shorter); git is stopped once it has printed more. */
    fun head(dir: Path, args: List<String>, maxBytes: Long): ByteArray = capture(dir, args, maxBytes, timeout, null).bytes

    private class Captured(val bytes: ByteArray, val truncated: Boolean)

    private fun capture(dir: Path, args: List<String>, maxBytes: Long, timeout: Duration, input: ByteArray?): Captured {
        val output = Files.createTempFile(scratch, "anubis-git", ".out")
        val errors = Files.createTempFile(scratch, "anubis-git", ".err")
        var stdin: Path? = null
        try {
            if (input != null) {
                val file = Files.createTempFile(scratch, "anubis-git", ".in")
                stdin = file // before the write: a write that fails must still be cleaned up
                Files.write(file, input)
            }
            val process = start(listOf(executable, "-C", dir.toString()) + args, output, errors, stdin)
            if (!finish(process, output, maxBytes, timeout)) {
                throw GitException("git ${args.first()} did not finish in ${timeout.toMillis()} ms")
            }
            val size = Files.size(output)
            if (size > maxBytes) return Captured(read(output, maxBytes), true)
            if (process.exitValue() != 0) {
                val reason = String(Files.readAllBytes(errors), Charsets.UTF_8).lines().firstOrNull { it.isNotBlank() }.orEmpty()
                throw GitException("git ${args.joinToString(" ")} failed: $reason")
            }
            return Captured(read(output, maxBytes), false)
        } finally {
            Files.deleteIfExists(output)
            Files.deleteIfExists(errors)
            stdin?.let { Files.deleteIfExists(it) }
        }
    }

    private fun read(file: Path, maxBytes: Long): ByteArray =
        Files.newInputStream(file).use { it.readNBytes(minOf(Files.size(file), maxBytes).toInt()) }

    private fun start(command: List<String>, output: Path, errors: Path, input: Path?): Process = try {
        ProcessBuilder(command).redirectOutput(output.toFile()).redirectError(errors.toFile())
            .apply {
                if (input != null) redirectInput(input.toFile())
                environment().apply {
                    clear()
                    putAll(inherited.filterKeys { !it.startsWith(GIT_PREFIX) })
                    putAll(this@Git.environment)
                }
            }
            .start()
    } catch (e: IOException) {
        throw GitException("git cannot be started (${e.message})", e)
    }

    /**
     * True once git has exited, or has been stopped for printing more than [maxBytes]; false when it ran out of [timeout]
     * (and has been stopped).
     */
    private fun finish(process: Process, output: Path, maxBytes: Long, timeout: Duration): Boolean {
        val deadline = System.nanoTime() + timeout.toNanos()
        var exited = process.waitFor(POLL_MILLIS, TimeUnit.MILLISECONDS)
        while (!exited && Files.size(output) <= maxBytes && System.nanoTime() < deadline) {
            exited = process.waitFor(POLL_MILLIS, TimeUnit.MILLISECONDS)
        }
        if (!exited) process.destroyForcibly().waitFor()
        return exited || Files.size(output) > maxBytes
    }

    companion object {
        /**
         * A git that reads no user or system configuration, never prompts (no terminal prompt, an empty `GIT_ASKPASS` and
         * `SSH_ASKPASS`), checks every object it fetches (`fetch.fsckObjects`) and speaks only [protocols] (production: https; a test
         * with a `file://` remote adds `file`).
         */
        fun hermetic(
            timeout: Duration = Duration.ofSeconds(TIMEOUT_SECONDS),
            protocols: String = "https",
            inherited: Map<String, String> = System.getenv(),
            executable: String = "git",
        ): Git = Git(
            executable = executable,
            timeout = timeout,
            inherited = inherited,
            environment = mapOf(
                "GIT_CONFIG_GLOBAL" to NO_USER_CONFIG,
                "GIT_CONFIG_NOSYSTEM" to "1",
                "GIT_TERMINAL_PROMPT" to "0",
                "GIT_ALLOW_PROTOCOL" to protocols,
                "GIT_NO_LAZY_FETCH" to "1", // a local partial clone must not fetch blobs from its remote behind our back
                // No credential helper by program: an empty askpass is no askpass (the caller's own are stripped or overridden).
                "GIT_ASKPASS" to "",
                "SSH_ASKPASS" to "", // not a GIT_ variable, so the inherited one would reach git: it is overridden here
                // A fetched object that is malformed is refused when it arrives, not found later by a command that reads it.
                "GIT_CONFIG_COUNT" to "1",
                "GIT_CONFIG_KEY_0" to "fetch.fsckObjects",
                "GIT_CONFIG_VALUE_0" to "true",
            ),
        )
    }
}
