package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.manifest.GitException
import ch.nokillswit.anubis.manifest.GitPacks
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.manifest.PackValidator
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.option
import java.nio.file.Files
import java.nio.file.Path

/**
 * `anubis validate [--packs DIR] [--since REF]` (DESIGN.md §6.1): checks every pack manifest ([PackValidator]) and prints one
 * line per problem. With `--since` (the last release's tag) it also enforces the material-change rule against that release;
 * CI runs it so. Exits 0 when valid, 1 ([ExitCode.FAIL]) with problems, 3 when git cannot answer.
 */
internal class ValidateCommand(private val environment: Environment) : CoreCliktCommand(name = "validate") {
    private val packsDir by option("--packs", metavar = "DIR", help = "the packs directory (default: packs)")
        .convert { Path.of(it) }
        .default(Path.of("packs"))

    private val since by option("--since", metavar = "REF", help = "the last release's git tag: its packs must not change materially")
        .convert { ref -> if (ref.isBlank() || ref.startsWith("-")) fail("'$ref' is not a git ref") else ref }

    override fun help(context: Context) =
        "Check the pack manifests: schema, place, changelog, checks and measurements; with --since, the material-change rule."

    override fun run() {
        if (!Files.isDirectory(packsDir)) throw UsageError("--packs $packsDir is not a directory")
        val checks = setUp { environment.catalog.checks }
        val dir = packsDir.toRealPath() // a link to the packs directory is read as the directory itself
        val packs = PackManifests.fromDirectory(dir)
        val released = since?.let { ref ->
            try {
                PackValidator.Released(GitPacks().read(dir, ref), ref)
            } catch (e: GitException) {
                throw CliktError("anubis: ${e.message}", e, statusCode = ExitCode.ERROR)
            }
        }
        val problems = PackValidator.problems(packs, checks, released)
        problems.forEach { echo(it) }
        val verdict = if (problems.isEmpty()) "valid" else "${problems.size} problem(s)"
        val rule = if (since == null) "the material-change rule not checked (no --since)" else "compared with $since"
        echo("${packs.packs.size} pack(s) in $packsDir: $verdict; $rule")
        if (problems.isNotEmpty()) throw ProgramResult(ExitCode.FAIL)
    }
}
