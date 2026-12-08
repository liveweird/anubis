package ch.nokillswit.anubis.cli

import java.util.logging.Level
import java.util.logging.Logger

/**
 * The libraries under the store log to java.util.logging when SLF4J has no backend (the launcher picks SLF4J's no-op one):
 * Flyway's INFO lines on every migrate check, Netty's warning that macOS's native DNS resolver is missing. A run's stderr is a
 * report and the runner's container log reads it, so their loggers are turned off; their failures still reach the run as exceptions.
 */
internal object LibraryLogs {
    /** JUL holds loggers weakly, so a level set on one nobody keeps would be lost with it: these stay referenced here. */
    private val silenced: List<Logger> by lazy {
        listOf("org.flywaydb", "io.netty", "reactor", "io.r2dbc", "org.postgresql").map { Logger.getLogger(it) }
    }

    /** Sets every library logger to OFF, each time, so nothing that reset a level in between undoes it. */
    fun silence() {
        silenced.forEach { it.level = Level.OFF }
    }
}
