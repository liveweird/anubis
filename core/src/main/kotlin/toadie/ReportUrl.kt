package ch.nokillswit.anubis.toadie

import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Verdict
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Where the report app is, for the `evidenceUrl` of a 6.9 row (DESIGN.md §10.1): the one line of `~/.config/anubis/report.url`.
 * What goes into a row must pass Toadie's own test for an evidence link and Hammurabi's rule for showing one (an https URL whose
 * host is a DNS name with a dot, ASCII only, no credentials), so the base is held to the stricter of the two, and to what
 * `java.net.URI` calls a host (the last label starts with a letter: never an address, never `anubis.8091`).
 */
object ReportUrl {
    /** The longest `evidenceUrl` Toadie accepts. */
    const val MAX_LENGTH = 2000

    private const val MAX_FILE_BYTES = 1024L
    private const val MAX_HOST = 253
    private const val MAX_LABEL = 63
    private const val MAX_PORT = 65_535
    private val BASE = Regex("^https://([^/:@?#]+)(?::([0-9]{1,5}))?/?$", RegexOption.IGNORE_CASE)
    private val LABEL = Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?")
    private const val REFUSAL =
        "the report URL must be https://host.name[:port], a DNS name with a dot, without credentials, path, query or fragment"

    /**
     * [raw] as a base URL without a trailing `/`, its host in lower case; anything that is not `https://host.name[:port][/]` is
     * refused with an [IllegalArgumentException] that never repeats [raw] (a mistyped credential would end up in a log).
     */
    fun parse(raw: String): String {
        val match = BASE.matchEntire(raw.trim())?.takeIf { match -> match.value.all { it in '!'..'~' } }
        require(match != null) { REFUSAL }
        val host = match.groupValues[1].lowercase()
        val port = match.groupValues[2].takeIf { it.isNotEmpty() }?.toInt()
        val base = "https://$host" + if (port == null) "" else ":$port"
        require(javaHost(base) == host && isDnsName(host) && (port == null || port in 1..MAX_PORT)) { REFUSAL }
        return base
    }

    /**
     * The host `java.net.URI` finds in [base], or null: Toadie reads an `evidenceUrl` with it, and `java.net.URI` takes an
     * authority whose last label starts with a digit (`anubis.8091`) for a registry name, which has no host, so every link on such
     * a base would be refused as `INVALID`.
     */
    private fun javaHost(base: String): String? = try {
        URI("$base/").host
    } catch (_: URISyntaxException) {
        null
    }

    /**
     * The links of the report URL in [file], or null when there is no such file (links are off, the default). A file that cannot
     * be read, is large or does not hold one valid URL is refused with an [IllegalArgumentException] naming the file, never
     * quoting its content.
     */
    fun read(file: Path): EvidenceLinks? {
        if (Files.notExists(file)) return null
        val content = try {
            require(Files.size(file) <= MAX_FILE_BYTES) {
                "the report URL file $file is larger than $MAX_FILE_BYTES bytes: it is not one URL"
            }
            Files.readString(file)
        } catch (e: IOException) {
            // A file that is not valid UTF-8 is a MalformedInputException, an IOException too.
            throw IllegalArgumentException("the report URL file $file cannot be read (${e.javaClass.simpleName})", e)
        }
        return try {
            EvidenceLinks(content)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("the report URL file $file: ${e.message}", e)
        }
    }

    private fun isDnsName(host: String): Boolean {
        val labels = host.split('.')
        return host.length <= MAX_HOST && '.' in host && labels.all { it.length <= MAX_LABEL && LABEL.matches(it) } &&
            labels.last().first().isLetter()
    }
}

/**
 * The evidence link of a result (M3-2): `<base>/runs/<run id>#<repo name>/<pack id>`, the page of the run in the report app and the
 * card of the repo and pack on it (the card's `id` is `<repo name>/<pack id>`). The run id is percent-encoded as a path segment, the
 * repo name as a URI component (a pack id is already `[a-z0-9._-]`). [base] is parsed by [ReportUrl.parse].
 */
class EvidenceLinks(base: String) {
    private val base = ReportUrl.parse(base)

    /**
     * The link of [result] in the run [runId], or null for a result that does not apply (a `NOT_APPLICABLE` row carries no link,
     * A-CR-1) or whose link would be longer than Toadie accepts.
     */
    fun of(runId: RunId, result: PackResult): String? {
        if (result.verdict == Verdict.NOT_APPLICABLE) return null
        val url = "$base/runs/${encode(runId.value)}#${encode(result.repo.name)}/${result.pack.value}"
        return url.takeIf { it.length <= ReportUrl.MAX_LENGTH }
    }

    /** [text] with every byte but an unreserved character (RFC 3986) as `%XX`, which is safe in a path segment and a fragment. */
    private fun encode(text: String): String = buildString {
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val char = byte.toInt().toChar()
            if (byte >= 0 && (char.isLetterOrDigit() || char in "-._~")) append(char) else append('%').append("%02X".format(byte))
        }
    }
}
