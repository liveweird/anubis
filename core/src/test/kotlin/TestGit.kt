package ch.nokillswit.anubis

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText
import kotlin.test.assertTrue

/** Real git for the tests, in a temporary directory, with the user's and the system's git configuration kept out of it. */
object TestGit {
    private val environment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1")
    private const val SECONDS = 30L

    /** Runs `git -C dir args`, fails the test unless it succeeds, and returns what it printed. */
    fun run(dir: Path, vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString()) + args)
            .redirectErrorStream(true)
            .apply { environment().putAll(environment) }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(SECONDS, TimeUnit.SECONDS) && process.exitValue() == 0, "git ${args.toList()}: $output")
        return output
    }

    /** A repository in [dir] (made if need be) with everything in it committed; the commit's id. */
    fun commitAll(dir: Path, message: String = "snapshot"): String {
        Files.createDirectories(dir)
        if (!Files.exists(dir.resolve(".git"))) run(dir, "init", "-q", "-b", "main")
        run(dir, "add", "-A")
        run(dir, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "--allow-empty", "-m", message)
        return run(dir, "rev-parse", "HEAD").trim()
    }

    /** An executable shell script at [path]. */
    fun script(path: Path, body: String): Path {
        path.writeText("#!/bin/sh\n$body\n")
        path.toFile().setExecutable(true)
        return path
    }

    /** A copy of the fixture repo [name] (`fixtures/repos/<name>`) in [into]. */
    fun copyFixture(name: String, into: Path): Path {
        val source = fixture(name)
        source.toFile().copyRecursively(into.toFile(), overwrite = true)
        return into
    }

    /** The fixture repo [name], read through `repo.root`. */
    fun fixture(name: String): Path = Path.of(System.getProperty("repo.root"), "fixtures", "repos", name)
}
