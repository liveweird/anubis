package ch.nokillswit.anubis.server

import kotlin.system.exitProcess

/** The usage-error exit code: the configuration was refused (the same code the CLI uses for a usage error). */
private const val EXIT_USAGE = 2

/** The process entry point: it reads the environment, names what is wrong with it in one line, or serves until stopped. */
fun main() {
    val config = try {
        AppConfig.fromEnv(System.getenv())
    } catch (e: ConfigException) {
        System.err.println("anubis server: ${e.message}")
        exitProcess(EXIT_USAGE)
    }
    Server.create(config, Server.openHistory(config)).start(wait = true)
}
