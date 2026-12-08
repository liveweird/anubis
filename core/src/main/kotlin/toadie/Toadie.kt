package ch.nokillswit.anubis.toadie

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Verdict
import java.net.URI
import java.net.URISyntaxException
import java.time.Instant

/** The entity a due item names (6.8): Toadie's [id], its identity, and its canonical repository address, if it has one. */
data class DueEntity(val id: Long, val blueprint: String, val identifier: String, val repository: String?)

/** One record 6.8 says is due: the [rule] key (an ADR key such as `ADR-0042`), the entity, and why (`STALE`, `RECHECK`, …). */
data class DueItem(val rule: String, val entity: DueEntity, val reason: String)

/** How a result row names its entity (6.2): by Toadie's id, the form to use for anything that came from 6.8. */
sealed interface EntityRef {
    data class ById(val id: Long) : EntityRef

    data class ByRepository(val repository: String) : EntityRef
}

/** One row of a 6.9 report. The verdict is any of the contract's: `PASS`, `FAIL`, `ERROR` or `NOT_APPLICABLE` (A-CR-1). */
data class ResultRow(
    val rule: String,
    val checkId: PackId,
    val entity: EntityRef,
    val verdict: Verdict,
    val checkedAt: Instant,
    val evidenceUrl: String? = null,
    val message: String? = null,
)

/** What Toadie made of a row (6.9 "Row statuses"), grouped the way a runner acts on it. */
enum class RowStatus(val handling: Handling) {
    ACCEPTED(Handling.STORED),
    DUPLICATE(Handling.STORED),
    NOT_IN_SCOPE(Handling.SKIPPED),
    RULE_NOT_ACTIVE(Handling.SKIPPED),
    MODE_MISMATCH(Handling.SKIPPED),
    UNKNOWN_RULE(Handling.REFUSED),
    UNKNOWN_ENTITY(Handling.REFUSED),
    AMBIGUOUS_ENTITY(Handling.REFUSED),
    INVALID(Handling.REFUSED),

    /** A status this client does not know (a newer contract): never taken for success. */
    UNRECOGNISED(Handling.REFUSED),
    ;

    /**
     * [STORED]: the result is in Toadie (a `DUPLICATE` is a safe retry). [SKIPPED]: the scope, the rule's state or an override
     * changed between the poll and the report; logged, not an error (DESIGN.md §4.0). [REFUSED]: the row was wrong.
     */
    enum class Handling { STORED, SKIPPED, REFUSED }

    companion object {
        fun of(name: String): RowStatus = entries.firstOrNull { it.name == name && it != UNRECOGNISED } ?: UNRECOGNISED
    }
}

/** Toadie's answer to one row, in request order; [detail] is Toadie's fixed sentence for a row that is not `ACCEPTED`. */
data class RowOutcome(val index: Int, val status: RowStatus, val detail: String?)

/**
 * Toadie refused a request or could not be reached; the message never carries the key. [status] is the HTTP status of a refusal
 * (403: the key is not bound to the check id), null when there was no answer to read one from.
 */
class ToadieException(message: String, cause: Throwable? = null, val status: Int? = null) : RuntimeException(message, cause)

/**
 * The runner's side of `conformance/v1` (6.8, 6.9): Toadie never calls out, so this is all there is (DESIGN.md §4.0). Every call
 * blocks; a refused request throws [ToadieException].
 */
interface Toadie {
    /** The records of active automated rules with [checkId] that are due, oldest result first; [limit] is 1–200. */
    fun due(checkId: PackId, limit: Int = MAX_ROWS): List<DueItem>

    /** Reports 1–200 [rows] under one [runId]; the outcomes come back in row order. */
    fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome>

    companion object {
        /** The most rows 6.8 returns and 6.9 accepts in one request. */
        const val MAX_ROWS = 200
    }
}

/**
 * Where Toadie is: https, or http for a stack on this machine only (Toadie's own `report.sh` rule). [onComposeNetwork] also lets
 * a runner in a container name Toadie's container on a shared compose network.
 */
object ToadieUrl {
    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1")

    /** One DNS label, the rule of `StoreUrl.onComposeNetwork`: a compose service name, never a dotted name or an address. */
    private val COMPOSE_HOST = Regex("[a-z][a-z0-9-]{0,62}")

    /** [raw] as a base URL without a trailing `/`; anything else is refused with an [IllegalArgumentException]. */
    fun parse(raw: String): String =
        check(raw, "the Toadie URL must be https, or http on localhost or 127.0.0.1") { it in LOCAL_HOSTS }

    /**
     * [raw] as [parse] has it, and plain http is also allowed to one single-label host (`toadie-app`): the name of a container on
     * a compose network both stacks share. A dotted name or an address is still refused.
     */
    fun onComposeNetwork(raw: String): String =
        check(raw, "the Toadie URL must be https, or http on localhost, 127.0.0.1 or one single-label host") {
            it in LOCAL_HOSTS || COMPOSE_HOST.matches(it)
        }

    private fun check(raw: String, schemeRefusal: String, httpHost: (String) -> Boolean): String {
        val uri = try {
            URI(raw.trim())
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("'$raw' is not a URL", e)
        }
        val host = uri.host?.lowercase()
        require(host != null && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
            "the Toadie URL must be scheme://host[:port][/path], without credentials, query or fragment"
        }
        val scheme = uri.scheme?.lowercase()
        require(scheme == "https" || (scheme == "http" && httpHost(host))) { schemeRefusal }
        return uri.toString().trimEnd('/')
    }
}
