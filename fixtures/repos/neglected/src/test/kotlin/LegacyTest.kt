import kotlin.test.Test
import kotlin.test.assertEquals

class LegacyTest {
    @Test
    fun `nothing to import is zero`() {
        assertEquals(0, importEverything(emptyList()))
    }
}
