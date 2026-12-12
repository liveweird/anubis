package ch.nokillswit.anubis.github

import ch.nokillswit.anubis.http.boundedBytes
import ch.nokillswit.anubis.http.describeBound
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.http.isSuccess
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * The one other host Anubis reads from (DESIGN.md Q11): GitHub's storage for workflow artifacts. A download of an artifact is
 * answered by GitHub with a redirect to a read-only, single-blob address that lives about ten minutes; [read] fetches only that
 * address, and only when its whole text is [ADDRESS]: https, the results storage account (`productionresultssa` and one to four
 * digits) at its own host, no user and no port (the path starts right after the host, so there is no `@` or `:` between them), and
 * printable ASCII, at most 8 KiB. The text is matched whole, so no URL parser is ever asked what its host is.
 *
 * The [client] is a client of its own, never given the token and following no redirect, so a second redirect is a refusal. The
 * address is a secret for its minutes: it is never put in a message, a finding or a log, only the host is named, and a failure of
 * the request is reported without its cause (a library's own message carries the address). The request spends the caller's budget.
 */
internal class ArtifactStorage(private val client: HttpClient, private val spend: () -> Unit) {
    /** The bytes at [location] (a redirect's `Location`, or null when it had none), at most [maxBytes]. */
    fun read(location: String?, maxBytes: Int): ByteArray {
        val address = location?.takeIf { it.length <= MAX_LOCATION_LENGTH && ADDRESS.matches(it) }
            ?: throw GitHubException("GitHub sent the artifact download to an address Anubis does not read from (only $HOST_FORM)")
        val host = address.substringAfter("://").substringBefore('/').lowercase()
        return try {
            fetch(address, host, maxBytes)
        } catch (ignored: IOException) {
            // No cause, on purpose: its message would carry the signed address.
            throw GitHubException("$host could not be reached (${ignored.javaClass.simpleName})")
        }
    }

    private fun fetch(address: String, host: String, maxBytes: Int): ByteArray = runBlocking {
        spend()
        // Read inside execute, so the bound applies before the body is in memory.
        client.prepareRequest(address) { header("User-Agent", KtorGitHub.USER_AGENT) }.execute { response ->
            if (!response.status.isSuccess()) throw GitHubException("$host answered ${response.status.value} for the artifact")
            response.boundedBytes(maxBytes) ?: throw GitHubException("$host sent an artifact over the ${describeBound(maxBytes)} bound")
        }
    }
}

private const val MAX_LOCATION_LENGTH = 8 * 1024
private const val HOST_FORM = "productionresultssa<digits>.blob.core.windows.net"
private val ADDRESS = Regex("(?i)https://productionresultssa[0-9]{1,4}\\.blob\\.core\\.windows\\.net/[!-~]*")
