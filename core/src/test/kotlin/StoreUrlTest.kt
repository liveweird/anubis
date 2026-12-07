package ch.nokillswit.anubis

import ch.nokillswit.anubis.store.StoreUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StoreUrlTest {
    @Test
    fun `the default store is the loopback address on 5441`() {
        assertEquals("jdbc:postgresql://127.0.0.1:5441/anubis", StoreUrl.DEFAULT.jdbc)
        assertEquals("r2dbc:postgresql://127.0.0.1:5441/anubis", StoreUrl.DEFAULT.r2dbc)
        assertEquals("jdbc:postgresql://127.0.0.1:5441/anubis", StoreUrl.DEFAULT.toString())
    }

    @Test
    fun `a local jdbc address parses, with the host lowercased and the port normalized`() {
        val parsed = StoreUrl.parse(" jdbc:postgresql://LocalHost:05441/anubis_verify ")
        assertEquals("jdbc:postgresql://localhost:5441/anubis_verify", parsed.jdbc)
        assertEquals(StoreUrl.DEFAULT, StoreUrl.parse("jdbc:postgresql://127.0.0.1:5441/anubis"))
    }

    @Test
    fun `anything but a local Postgres address without credentials or options is refused`() {
        listOf(
            "",
            "postgresql://localhost:5441/anubis",
            "jdbc:postgresql://db.example.org:5441/anubis",
            "jdbc:postgresql://localhost/anubis",
            "jdbc:postgresql://user:secret@localhost:5441/anubis",
            "jdbc:postgresql://localhost:5441/anubis?user=a&password=b",
            "jdbc:postgresql://localhost:5441/anubis;password=b",
            "jdbc:postgresql://localhost:5441/",
            "jdbc:postgresql://localhost:5441/a-b",
            "jdbc:postgresql://localhost:5441/anubis/more",
            "jdbc:mysql://localhost:3306/anubis",
        ).forEach { raw ->
            val refused = assertFailsWith<IllegalArgumentException>(raw) { StoreUrl.parse(raw) }
            assertEquals(false, "secret" in refused.message.orEmpty())
        }
    }

    @Test
    fun `a port outside 1 to 65535 is refused`() {
        assertFailsWith<IllegalArgumentException> { StoreUrl.parse("jdbc:postgresql://localhost:0/anubis") }
        assertFailsWith<IllegalArgumentException> { StoreUrl.parse("jdbc:postgresql://localhost:65536/anubis") }
        assertEquals("jdbc:postgresql://localhost:65535/anubis", StoreUrl.parse("jdbc:postgresql://localhost:65535/anubis").jdbc)
    }
}
