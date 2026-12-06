package ch.nokillswit.anubis.manifest

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

/** git could not answer: the ref is unknown, the directory is not in a repository, or git is missing. */
class GitException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** How long one git command may take by default. */
private const val TIMEOUT_SECONDS = 30L

/** The pack manifests as a released version had them: read from git, never from a checkout. */
class GitPacks(private val executable: String = "git", private val timeout: Duration = Duration.ofSeconds(TIMEOUT_SECONDS)) {
    /**
     * The manifests under [packs] (a directory in a git work tree) as they were at [ref], a tag such as `v0.6.0`. A ref before
     * the directory existed has none.
     */
    fun read(packs: Path, ref: String): PackSet {
        require(ref.isNotBlank() && !ref.startsWith("-")) { "'$ref' is not a git ref" }
        val parent = packs.toAbsolutePath().normalize().parent
        val name = packs.toAbsolutePath().normalize().fileName.toString()
        // Paths are relative to the parent directory: `ls-tree` lists them so, and `<ref>:./<path>` reads them so.
        // -z: names come raw, NUL-separated (without it, git quotes unusual ones and they would not match).
        val listing = git(parent, "ls-tree", "-r", "-z", "--name-only", ref, "--", "$name/")
        val paths = listing.split('\u0000').filter { it.endsWith("/${PackManifests.FILE}") }.map { it.removePrefix("$name/") }
        return PackManifests.read(paths) { path -> git(parent, "show", "$ref:./$name/$path") }
    }

    private fun git(dir: Path, vararg args: String): String {
        // The output goes to a file, not a pipe: a full pipe would stall git, and the time-out could never fire.
        // Standard error apart, so a warning never ends up inside a manifest.
        val output = Files.createTempFile("anubis-git", ".out")
        val errors = Files.createTempFile("anubis-git", ".err")
        try {
            val exit = finish(start(listOf(executable, "-C", dir.toString()) + args, output, errors), args.first())
            if (exit != 0) {
                val reason = text(errors).lines().firstOrNull { it.isNotBlank() }.orEmpty()
                throw GitException("git ${args.joinToString(" ")} failed: $reason")
            }
            return text(output)
        } finally {
            Files.deleteIfExists(output)
            Files.deleteIfExists(errors)
        }
    }

    /** A file's bytes as UTF-8; a malformed byte becomes U+FFFD (and the manifest then fails to read), never an exception. */
    private fun text(file: Path) = String(Files.readAllBytes(file), Charsets.UTF_8)

    private fun start(command: List<String>, output: Path, errors: Path): Process = try {
        ProcessBuilder(command).redirectOutput(output.toFile()).redirectError(errors.toFile()).start()
    } catch (e: IOException) {
        throw GitException("git cannot be started (${e.message})", e)
    }

    /** The exit code, once git has finished within the time-out. */
    private fun finish(process: Process, command: String): Int {
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            throw GitException("git $command did not finish in ${timeout.toMillis()} ms")
        }
        return process.exitValue()
    }
}
