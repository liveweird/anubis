package ch.nokillswit.anubis.cli

import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.PrintHelpMessage
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.versionOption
import java.util.Properties

/** The version baked in at build time (`cli/build.gradle.kts` expands `anubis.properties`). */
internal fun appVersion(resource: String = "/anubis.properties"): String {
    val properties = Properties()
    val stream = checkNotNull(ExitCode::class.java.getResourceAsStream(resource)) { "$resource is missing" }
    stream.use { properties.load(it) }
    return checkNotNull(properties.getProperty("version")) { "$resource has no version" }
}

/** The root command: `anubis <command>`. */
internal class AnubisCommand(environment: Environment, version: String) : CoreCliktCommand(name = "anubis") {
    init {
        versionOption(version, names = setOf("--version"), message = { "anubis $it" })
        subcommands(
            RunCommand(environment, version),
            BaselineCommand(environment),
            StoreCommand(environment),
            NewCommand(environment),
            TryCommand(environment, version),
            ValidateCommand(environment),
            FactsCommand(environment),
        )
    }

    override fun help(context: Context) =
        "Assesses project quality across repos: runs packs of checks and reports a verdict per pack and repo (DESIGN.md)."

    override fun run() = Unit
}

/**
 * Runs one command line and returns its exit code ([ExitCode]); output goes to [out], diagnostics and usage errors to [err].
 * Every usage error, a missing command included, exits with [ExitCode.USAGE]. Anything else that escapes — a bug, a crash in a
 * reporter — exits with [ExitCode.ERROR], never with the JVM's 1, which a caller would read as a `FAIL`.
 */
fun run(args: List<String>, out: Appendable, err: Appendable, environment: Environment = Environment.production()): Int =
    // runCatching on purpose: this is the process boundary, and an Error must not reach the JVM's exit code 1 either.
    runCatching { parseAndRun(args, out, err, environment) }.getOrElse { crash ->
        err.append("anubis: internal error: ${crash.javaClass.name}: ${crash.message}\n")
        ExitCode.ERROR
    }

private fun parseAndRun(args: List<String>, out: Appendable, err: Appendable, environment: Environment): Int {
    LibraryLogs.silence()
    val command = AnubisCommand(environment, appVersion()).context {
        echoMessage = { _, message, trailingNewline, toErr ->
            val target = if (toErr) err else out
            target.append(message.toString())
            if (trailingNewline) target.append('\n')
        }
    }
    return try {
        command.parse(args)
        ExitCode.OK
    } catch (e: PrintHelpMessage) {
        command.echoFormattedHelp(e)
        if (e.error) ExitCode.USAGE else ExitCode.OK
    } catch (e: UsageError) {
        command.echoFormattedHelp(e)
        ExitCode.USAGE
    } catch (e: CliktError) {
        command.echoFormattedHelp(e)
        e.statusCode
    }
}
