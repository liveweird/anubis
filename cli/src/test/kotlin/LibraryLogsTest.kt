package ch.nokillswit.anubis.cli

import java.util.logging.Level
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryLogsTest {
    @Test
    fun `a run turns off the loggers of the store's libraries, once`() {
        run(listOf("--version"), StringBuilder(), StringBuilder())
        LibraryLogs.silence()
        listOf("org.flywaydb", "io.netty", "reactor", "io.r2dbc").forEach {
            assertEquals(Level.OFF, Logger.getLogger(it).level, it)
        }
        assertEquals(Level.OFF, Logger.getLogger("org.flywaydb.core.FlywayExecutor").let { generateSequence(it) { l -> l.parent } }
            .firstNotNullOf { it.level })
    }
}
