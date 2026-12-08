package ch.nokillswit.anubis.server

import kotlin.system.exitProcess

/** The usage-error exit code: the configuration was refused (the same code the CLI uses for a usage error). */
private const val EXIT_USAGE = 2

/** The process entry point: it reads the environment and the keystore, names what is wrong with it in one line, or serves until stopped. */
fun main() {
    // The environment and the keystore are both configuration: either refusal is one line and a usage exit, before anything listens.
    val server = try {
        val config = AppConfig.fromEnv(System.getenv())
        Server.create(config, Server.openHistory(config))
    } catch (e: ConfigException) {
        System.err.println("anubis server: ${e.message}")
        exitProcess(EXIT_USAGE)
    }
    server.start(wait = true)
}
