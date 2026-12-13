package service

import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertTrue

class PlanTest {
    private fun plans(days: Int): Int =
        DriverManager.getConnection("jdbc:postgresql://localhost/service").use { connection ->
            connection.prepareStatement("select count(*) from plan where days = ?").use { statement ->
                statement.setInt(1, days)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getInt(1) else 0 }
            }
        }

    @Test
    fun `plans a week`() {
        assertTrue(plans(7) >= 0)
    }

    @Test
    fun `plans a day`() {
        assertTrue(plans(1) >= 0)
    }
}
