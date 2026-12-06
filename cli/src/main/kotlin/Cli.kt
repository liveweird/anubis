package ch.nokillswit.anubis.cli

import java.util.Properties

internal val USAGE = """
    usage: anubis <command>

    Commands:
      help, --help     print this text
      --version        print the version

    The run, try and validate commands arrive with M1-3 (DESIGN.md §6.1, §11).
""".trimIndent()

/** The version baked in at build time (`cli/build.gradle.kts` expands `anubis.properties`). */
internal fun appVersion(resource: String = "/anubis.properties"): String {
    val properties = Properties()
    val stream = checkNotNull(ExitCode::class.java.getResourceAsStream(resource)) { "$resource is missing" }
    stream.use { properties.load(it) }
    return checkNotNull(properties.getProperty("version")) { "$resource has no version" }
}

/** Runs one command line and returns its exit code; output goes to [out], diagnostics to [err]. */
fun run(args: List<String>, out: Appendable, err: Appendable): Int =
    when (args.singleOrNull() ?: if (args.isEmpty()) "help" else null) {
        "help", "--help" -> {
            out.appendLine(USAGE)
            ExitCode.OK
        }
        "--version" -> {
            out.appendLine("anubis ${appVersion()}")
            ExitCode.OK
        }
        else -> {
            err.appendLine("anubis: unknown command line: ${args.joinToString(" ")}")
            err.appendLine(USAGE)
            ExitCode.USAGE
        }
    }
