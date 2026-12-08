package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.manifest.PackSkeleton
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.convert
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.option
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** `anubis new pack <id> [--packs DIR]` (DESIGN.md §6.1, the authoring loop): writes the skeleton of something new to author. */
internal class NewCommand(environment: Environment) : CoreCliktCommand(name = "new") {
    init {
        subcommands(NewPackCommand(environment))
    }

    override fun help(context: Context) = "Write the skeleton of something new to author: a pack manifest."

    override fun run() = Unit
}

/**
 * `anubis new pack <id>`: writes `<packs>/<name>/v<N>/pack.yaml` ([PackSkeleton]), `incubating`, never over an existing file. A new
 * name gets a manifest with no checks yet (`anubis validate` refuses it until it lists one); a name that has versions gets its
 * newest version's checks, thresholds and `appliesTo`, and only as its next version. Exits 0 when written, 2 when it refuses, 3
 * when it cannot set up the catalog or write the file.
 */
internal class NewPackCommand(private val environment: Environment) : CoreCliktCommand(name = "pack") {
    private val pack by argument("ID", help = "the new pack: a name, then its version (tests.v1, docs.v2)").convert { raw ->
        val id = PackId.parse(raw) ?: fail(PackSkeleton.notVersioned(raw))
        id to (PackManifests.pathOf(id) ?: fail(PackSkeleton.notVersioned(raw)))
    }

    private val packsDir by option("--packs", metavar = "DIR", help = "the packs directory (default: packs)")
        .convert { Path.of(it) }
        .default(Path.of("packs"))

    override fun help(context: Context) =
        "Write the skeleton of a pack manifest: incubating, starting from the pack's newest version when it has one; never overwrites."

    override fun run() {
        val (id, path) = pack
        val target = packsDir.resolve(path)
        if (Files.exists(target)) throw UsageError("$target exists already: anubis new never overwrites a manifest")
        val checks = setUp { environment.catalog.checks }
        val skeleton = skeletonOf(id, validPacks(packsDir, checks), checks)
        write(target, skeleton.text)
        val from = skeleton.from
        if (from == null) {
            echo("wrote $target: $id, incubating, with no checks yet")
            echo(
                "it is refused until it lists a check and a threshold, and a build with it under packs/ fails: " +
                    "edit it, then run anubis validate --packs $packsDir",
            )
        } else {
            echo("wrote $target: $id, incubating, with the checks and thresholds of $from")
            echo(
                "say what changed in its changelog, then run anubis validate --packs $packsDir and " +
                    "anubis try $id --repo <path|url> --packs $packsDir",
            )
        }
    }

    private fun skeletonOf(id: PackId, packs: List<Pack>, checks: List<Check>): PackSkeleton = try {
        PackSkeleton.of(id, packs, checks)
    } catch (expected: IllegalArgumentException) {
        throw UsageError(expected.message)
    }

    private fun write(target: Path, text: String) {
        try {
            Files.createDirectories(target.parent)
            Files.writeString(target, text, StandardOpenOption.CREATE_NEW)
        } catch (e: IOException) {
            throw CliktError("anubis: cannot write $target: ${e.message}", e, statusCode = ExitCode.ERROR)
        }
    }
}
