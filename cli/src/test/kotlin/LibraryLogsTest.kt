package ch.nokillswit.anubis.cli

import java.util.logging.Level
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LibraryLogsTest {
    private val names = listOf("org.flywaydb", "io.netty", "reactor", "io.r2dbc", "org.postgresql")

    @Test
    fun `a command turns off the loggers of the store's libraries, and a second one finds them off`() {
        val loggers = names.map { Logger.getLogger(it) }
        loggers.forEach { it.level = null }
        assertNull(loggers.first().level)

        run(listOf("--version"), StringBuilder(), StringBuilder())
        loggers.forEach { assertEquals(Level.OFF, it.level, it.name) }
        // Below them, a library's own logger inherits OFF.
        val executor = Logger.getLogger("org.flywaydb.core.FlywayExecutor")
        assertEquals(Level.OFF, generateSequence(executor) { it.parent }.firstNotNullOf { it.level })

        run(listOf("--version"), StringBuilder(), StringBuilder())
        loggers.forEach { assertEquals(Level.OFF, it.level, it.name) }
    }
}
