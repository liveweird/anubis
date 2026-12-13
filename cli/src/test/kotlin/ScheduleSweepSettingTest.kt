package ch.nokillswit.anubis.cli

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** `scripts/schedule.sh`'s `ANUBIS_SCHEDULE_SWEEP_HOURS`: the daily sweep's setting, checked by the loop's own rule and forwarded. */
class ScheduleSweepSettingTest : ScheduleScriptBase() {
    private val message = "schedule: ANUBIS_SCHEDULE_SWEEP_HOURS must be off or a whole number of hours, at least 1 (nine digits at most)\n"

    @Test
    fun `anything but off or a whole number of hours, at least 1, is refused with exit 1 before any docker call`() {
        listOf("soon", "0", "000", "-1", "1.5", "2h", "OFF", "1234567890", " ").forEach { value ->
            Files.deleteIfExists(callsFile)
            val result = schedule("up", extra = mapOf("ANUBIS_SCHEDULE_SWEEP_HOURS" to value))
            assertEquals(1, result.code, "'$value': ${result.out}${result.err}")
            assertEquals(message, result.err, "'$value'")
            assertEquals("", result.out, "'$value'")
            assertEquals(emptyList(), calls(), "'$value': nothing was asked of docker")
        }
    }

    @Test
    fun `the loop's own accepted values pass and compose gets them as given, 24 without one`() {
        listOf("off", "1", "6", "24", "012", "999999999").forEach { value ->
            Files.deleteIfExists(callsFile)
            val result = schedule("up", extra = mapOf("ANUBIS_SCHEDULE_SWEEP_HOURS" to value))
            assertEquals(0, result.code, "'$value': ${result.err}")
            assertEquals(value, composeCalls().single().env["ANUBIS_SCHEDULE_SWEEP_HOURS"], "'$value'")
        }
        Files.deleteIfExists(callsFile)
        assertEquals(0, schedule("up").code)
        assertEquals("24", composeCalls().single().env["ANUBIS_SCHEDULE_SWEEP_HOURS"])
    }

    @Test
    fun `every command checks it, so a bad value never reaches a running runner's status or down`() {
        listOf(listOf("status"), listOf("down"), listOf("run-now")).forEach { args ->
            Files.deleteIfExists(callsFile)
            val result = schedule(*args.toTypedArray(), extra = mapOf("ANUBIS_SCHEDULE_SWEEP_HOURS" to "0"))
            assertEquals(1, result.code, "$args: ${result.out}${result.err}")
            assertEquals(message, result.err, "$args")
            assertEquals(emptyList(), calls(), "$args")
        }
    }
}
