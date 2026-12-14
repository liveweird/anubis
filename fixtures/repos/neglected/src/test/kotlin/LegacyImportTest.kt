import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

class LegacyImportTest {
    private fun stored(prefix: String): List<String> =
        DriverManager.getConnection("jdbc:postgresql://localhost/legacy").use { connection ->
            connection.prepareStatement("select name from legacy_rows where name like ?").use { statement ->
                statement.setString(1, "$prefix%")
                statement.executeQuery().use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
            }
        }

    @Test
    fun `the stored k1 rows are imported`() {
        assertEquals(stored("k1").size, importEverything(stored("k1")))
    }

    @Test
    fun `the stored k2 rows are imported`() {
        assertEquals(2 * stored("k2").size, importEverything(stored("k2")))
    }

    @Test
    fun `no stored row is no import`() {
        assertEquals(0, importEverything(stored("none")))
    }
}
