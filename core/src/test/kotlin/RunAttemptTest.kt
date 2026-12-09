package ch.nokillswit.anubis

import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunAttemptTest {
    private val at = Instant.parse("2026-12-08T10:00:00Z")

    private fun attempt(exitCode: Int = 0, note: String? = null) = RunAttempt(RunKind.DUE, at, at, exitCode, 0, null, note)

    @Test
    fun `an exit of 0 or 1 is no error, any other is`() {
        assertFalse(attempt(0).isError)
        assertFalse(attempt(1).isError, "1 is a normal FAIL verdict")
        listOf(2, 3, 75, 124, 137).forEach { assertTrue(attempt(it).isError, "$it") }
    }

    @Test
    fun `a run with trouble is an error whatever its exit code`() {
        assertTrue(attempt(1).copy(trouble = true).isError, "a FAIL with a refused report")
        assertTrue(attempt(0).copy(trouble = true).isError)
        assertFalse(attempt(1).copy(trouble = false, sweepHours = RunAttempt.SWEEP_OFF).isError)
    }

    @Test
    fun `a note is at most 200 characters`() {
        attempt(note = "x".repeat(RunAttempt.MAX_NOTE_LENGTH))
        assertFailsWith<IllegalArgumentException> { attempt(note = "x".repeat(RunAttempt.MAX_NOTE_LENGTH + 1)) }
    }

    @Test
    fun `a note is made one line, trimmed, and cut with an ellipsis, and a blank one is none`() {
        assertEquals("store: a b c", RunAttempt.noteOf("  store:\n a\t b \r\n c  "))
        assertNull(RunAttempt.noteOf(" \n\t"))
        assertEquals("x".repeat(200), RunAttempt.noteOf("x".repeat(200)))
        val cut = RunAttempt.noteOf("y".repeat(201))
        assertEquals(200, cut?.length)
        assertEquals("y".repeat(199) + "…", cut)
        // The cut never splits a surrogate pair: a pair that would straddle it goes whole.
        val emoji = RunAttempt.noteOf("z".repeat(198) + "\uD83D\uDE00" + "z".repeat(10))
        assertEquals("z".repeat(198) + "…", emoji)
        assertEquals(199, emoji?.length)
        val fits = RunAttempt.noteOf("z".repeat(197) + "\uD83D\uDE00" + "z".repeat(10))
        assertEquals("z".repeat(197) + "\uD83D\uDE00" + "…", fits)
    }
}
