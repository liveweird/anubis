package ch.nokillswit.anubis

import ch.nokillswit.anubis.toadie.ToadieUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ToadieUrlTest {
    @Test
    fun `the Toadie URL is https, or http on this machine, without credentials, query or fragment`() {
        assertEquals("http://localhost:8081", ToadieUrl.parse("http://localhost:8081/"))
        assertEquals("http://127.0.0.1:18081", ToadieUrl.parse(" http://127.0.0.1:18081 "))
        assertEquals("https://toadie.example.com/base", ToadieUrl.parse("https://toadie.example.com/base/"))
        assertEquals("HTTPS://toadie.example.com", ToadieUrl.parse("HTTPS://toadie.example.com"))
        val shape = "the Toadie URL must be scheme://host[:port][/path], without credentials, query or fragment"
        mapOf(
            "http://toadie.example.com" to "the Toadie URL must be https, or http on localhost or 127.0.0.1",
            "ftp://localhost" to "the Toadie URL must be https, or http on localhost or 127.0.0.1",
            "https://user:pw@toadie.example.com" to shape,
            "https://toadie.example.com?x=1" to shape,
            "https://toadie.example.com#x" to shape,
            "localhost:8081" to shape,
            "http://local host" to "'http://local host' is not a URL",
            "//toadie.example.com" to "the Toadie URL must be https, or http on localhost or 127.0.0.1",
            "http://[::1]:8081" to "the Toadie URL must be https, or http on localhost or 127.0.0.1",
            "http://localhost.:8081" to "the Toadie URL must be https, or http on localhost or 127.0.0.1",
            "http://%6Cocalhost:8081" to shape,
        ).forEach { (raw, message) ->
            assertEquals(message, assertFailsWith<IllegalArgumentException> { ToadieUrl.parse(raw) }.message, raw)
        }
    }

    @Test
    fun `a runner on a compose network may name Toadie by one single-label host over http`() {
        assertEquals("http://toadie-app:8081", ToadieUrl.onComposeNetwork("http://toadie-app:8081"))
        assertEquals("http://toadie-app:8081", ToadieUrl.onComposeNetwork(" http://toadie-app:8081/ "))
        assertEquals("http://localhost:8081", ToadieUrl.onComposeNetwork("http://localhost:8081/"))
        assertEquals("http://127.0.0.1:18081", ToadieUrl.onComposeNetwork("http://127.0.0.1:18081"))
        assertEquals("https://toadie.example.com/base", ToadieUrl.onComposeNetwork("https://toadie.example.com/base/"))
        assertEquals("http://${"a".repeat(63)}:8081", ToadieUrl.onComposeNetwork("http://${"a".repeat(63)}:8081"))
        val shape = "the Toadie URL must be scheme://host[:port][/path], without credentials, query or fragment"
        val scheme = "the Toadie URL must be https, or http on localhost, 127.0.0.1 or one single-label host"
        mapOf(
            "http://toadie.example.com" to scheme,
            "http://10.0.0.5:8081" to scheme,
            "http://toadie_app:8081" to shape,
            "http://1toadie:8081" to scheme,
            "http://${"a".repeat(64)}:8081" to scheme,
            "ftp://toadie-app" to scheme,
            "http://user:pw@toadie-app:8081" to shape,
            "http://toadie-app:8081?x=1" to shape,
            "http://toadie-app:8081#x" to shape,
            "toadie-app:8081" to shape,
            "http://toadie app" to "'http://toadie app' is not a URL",
            // Spellings of a host that are not the single label itself: an IPv6 literal, a trailing dot, a percent-encoded name.
            "http://[::1]:8081" to scheme,
            "http://[fd00::5]:8081" to scheme,
            "http://toadie-app.:8081" to scheme,
            "http://localhost.:8081" to scheme,
            "http://toadie%2Dapp:8081" to shape,
            "http://%74oadie-app:8081" to shape,
            "http://toadie-app%00:8081" to shape,
        ).forEach { (raw, message) ->
            assertEquals(message, assertFailsWith<IllegalArgumentException> { ToadieUrl.onComposeNetwork(raw) }.message, raw)
        }
        assertEquals(
            "the Toadie URL must be https, or http on localhost or 127.0.0.1",
            assertFailsWith<IllegalArgumentException> { ToadieUrl.parse("http://toadie-app:8081") }.message,
        )
    }
}
