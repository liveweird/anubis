package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.toadie.KtorToadie
import ch.nokillswit.anubis.toadie.NotOnPrivateNetworkException
import ch.nokillswit.anubis.toadie.PrivateNetworkDns
import ch.nokillswit.anubis.toadie.ToadieException
import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The bound on where a plain-http Toadie name may lead (`PrivateNetworkDns`), with the resolver in the test's hand: no network. */
class PrivateNetworkDnsTest {
    private fun addresses(vararg literals: String) = literals.map { InetAddress.getByName(it) }

    private fun dns(vararg answer: String) = PrivateNetworkDns { addresses(*answer) }

    private fun kept(vararg answer: String): List<InetAddress> = dns(*answer).lookup("toadie-app")

    @Test
    fun `a name keeps the addresses of a private network and only those, in the order they came`() {
        assertEquals(
            addresses("10.0.0.5", "172.16.0.1", "172.31.255.255", "192.168.1.1", "fd12:3456::1", "fc00::1"),
            kept(
                "8.8.8.8", "10.0.0.5", "172.16.0.1", "2001:4860::1", "172.31.255.255", "192.168.1.1", "fd12:3456::1", "172.32.0.1",
                "fc00::1",
            ),
        )
        assertEquals(addresses("10.1.2.3"), kept("::ffff:10.1.2.3"), "an IPv4 address in IPv6 dress is the IPv4 address")
    }

    @Test
    fun `a name that resolves to nothing private is refused, saying so and naming the name`() {
        listOf(
            "8.8.8.8", "127.0.0.1", "169.254.169.254", "172.15.255.255", "172.32.0.1", "192.167.0.1", "100.64.0.1", "0.0.0.0",
            "::1", "fe80::1", "fec0::1", "2001:db8::1", "fe00::1", "::ffff:8.8.8.8",
        ).forEach { address ->
            val refusal = assertFailsWith<NotOnPrivateNetworkException>(address) { dns(address, "1.1.1.1").lookup("toadie-app") }
            assertEquals(
                "toadie-app resolves to no private-network address (10/8, 172.16/12, 192.168/16, fc00::/7): " +
                    "it is not a container on a Docker network, so nothing is sent",
                refusal.message,
            )
            assertIs<UnknownHostException>(refusal)
        }
        assertFailsWith<NotOnPrivateNetworkException>("an empty answer") { dns().lookup("toadie-app") }
    }

    @Test
    fun `localhost stays allowed whatever it resolves to, and the system resolver's own failure is not hidden`() {
        assertEquals(addresses("127.0.0.1"), dns("127.0.0.1").lookup("localhost"))
        assertEquals(addresses("::1"), dns("::1").lookup("LocalHost"))
        val unknown = assertFailsWith<UnknownHostException> {
            PrivateNetworkDns { throw UnknownHostException("no such name") }.lookup("toadie-app")
        }
        assertEquals("no such name", unknown.message)
    }

    @Test
    fun `a call to a name that does not lead to a private network is not made, and the failure says why`() {
        val client = KtorToadie.httpClient(PrivateNetworkDns { addresses("127.0.0.1") })
        try {
            val toadie = KtorToadie(client, "secret-key", "http://toadie-app:8081")
            val refusal = assertFailsWith<ToadieException> { toadie.due(PackId("buildtime.v0")) }
            assertEquals(
                "Toadie at http://toadie-app:8081 could not be reached (toadie-app resolves to no private-network address " +
                    "(10/8, 172.16/12, 192.168/16, fc00::/7): it is not a container on a Docker network, so nothing is sent)",
                refusal.message,
            )
            assertTrue("secret-key" !in refusal.message.orEmpty())
        } finally {
            client.close()
        }
        val broken = KtorToadie.httpClient(Dns { throw UnknownHostException("no such name") })
        try {
            assertEquals(
                "Toadie at http://toadie-app:8081 could not be reached (UnknownHostException)",
                assertFailsWith<ToadieException> { KtorToadie(broken, "k", "http://toadie-app:8081").due(PackId("buildtime.v0")) }.message,
            )
        } finally {
            broken.close()
        }
    }

    @Test
    fun `plain http is bound to private addresses in any case of its scheme, and https keeps the system's DNS`() {
        assertIs<PrivateNetworkDns>(KtorToadie.dnsFor("http://toadie-app:8081"))
        assertIs<PrivateNetworkDns>(KtorToadie.dnsFor("HTTP://toadie-app:8081"))
        assertIs<PrivateNetworkDns>(KtorToadie.dnsFor("http://localhost:8081"))
        assertSame(Dns.SYSTEM, KtorToadie.dnsFor("https://toadie.example.com"))
        assertSame(Dns.SYSTEM, KtorToadie.dnsFor("HTTPS://toadie.example.com"))
    }
}
