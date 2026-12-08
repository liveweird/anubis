package ch.nokillswit.anubis.toadie

import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException

/** Thrown when a name resolves, but to nothing a container network could have given it: the connection is never made. */
class NotOnPrivateNetworkException(message: String) : UnknownHostException(message)

/**
 * The DNS of the plain-http Toadie client (`ToadieUrl.onComposeNetwork`): a name that is not `localhost` keeps only the addresses
 * of a private network (IPv4 10/8, 172.16/12, 192.168/16; IPv6 `fc00::/7`, the unique local range), which is where a Docker
 * network puts a container. A name answered with public, loopback, link-local or any other address is
 * refused with a [NotOnPrivateNetworkException], so the report key (sent in clear over http) cannot be steered to a public host by a
 * resolver outside the container's networks. The bound is the address range, not who answered: on a hostile LAN a private
 * address is still a private address of this LAN (`.claude/docs/schedule.md`, "What bounds the path to Toadie").
 * `localhost` resolves to the machine itself and stays allowed (an address literal never reaches a DNS). [resolver] is the system's.
 */
internal class PrivateNetworkDns(private val resolver: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val answered = resolver.lookup(hostname)
        if (hostname.equals(LOCALHOST, ignoreCase = true)) return answered
        val private = answered.filter(::isPrivate)
        if (private.isEmpty()) {
            throw NotOnPrivateNetworkException(
                "$hostname resolves to no private-network address (10/8, 172.16/12, 192.168/16, fc00::/7): " +
                    "it is not a container on a Docker network, so nothing is sent",
            )
        }
        return private
    }

    /** An address is IPv4 or IPv6 (the JDK has no third kind), so what is not IPv4 is read as the IPv6 range check. */
    private fun isPrivate(address: InetAddress): Boolean =
        if (address is Inet4Address) address.isSiteLocalAddress else (address.address[0].toInt() and ULA_MASK) == ULA_PREFIX

    private companion object {
        const val LOCALHOST = "localhost"

        /** `fc00::/7`: the first seven bits are `1111110`. */
        const val ULA_MASK = 0xFE
        const val ULA_PREFIX = 0xFC
    }
}
