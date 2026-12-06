package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.CheckId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CheckIdTest {
    @Test
    fun `pack and check ids that follow the contract grammar parse`() {
        listOf("tests.v1", "buildtime.v0", "doc.links-resolve", "suppressions_count", "0", "a".repeat(64)).forEach {
            assertEquals(it, CheckId.of(it).value)
            assertEquals(it, CheckId.parse(it).toString())
        }
    }

    @Test
    fun `ids that break the grammar are refused`() {
        listOf("", "Tests.v1", ".tests", "-tests", "_tests", "tests v1", "tests/v1", "tëst", "a".repeat(65)).forEach {
            assertNull(CheckId.parse(it), "'$it' should not parse")
        }
    }

    @Test
    fun `of names the grammar when it refuses`() {
        val error = assertFailsWith<IllegalArgumentException> { CheckId.of("Tests.v1") }
        assertEquals("a check id must match ^[a-z0-9][a-z0-9._-]{0,63}$ (conformance/v1 §5.1)", error.message)
    }
}
