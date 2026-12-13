package service

import kotlin.test.Test
import kotlin.test.assertEquals

class MainTest {
    @Test
    fun starts() {
        assertEquals("kotlin-service", listOf("kotlin", "service").joinToString("-"))
    }

    // A comment that names @Test declares nothing.
    @Test
    fun stops() {
        assertEquals(2, "@Test in a string".count { it == 't' })
    }
}
