package ch.nokillswit.anubis

import ch.nokillswit.anubis.toadie.KtorToadie
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import java.net.URISyntaxException

/** A `conformance/v1` fixture, verbatim (`core/src/test/resources/conformance-contract/v1/`). */
fun fixture(name: String): String =
    File(System.getProperty("repo.root"), "core/src/test/resources/conformance-contract/v1/$name").readText()

/**
 * Anubis's in-process fake Toadie for 6.8 and 6.9 (DESIGN.md M1-5: Toadie has no runner-side fake). It holds entities and
 * rules, answers due work from them (or from a fixture), judges every result row by the contract's row statuses, and keeps
 * the request-level order of 6.9: a key bound to check ids gets `403` for a foreign check id before the row-count `400`, and one
 * answer for every rule outside its reach (T-CR-13). [boundCheckIds] null is an unbound key, which is told more.
 */
class FakeToadie(
    private val key: String = "report-key",
    private val boundCheckIds: Set<String>?,
    private val entities: List<Entity> = emptyList(),
    private val rules: Map<String, Rule> = emptyMap(),
    /** "Now" for the `checkedAt` bounds, epoch milliseconds. */
    private val now: Long = 1_795_900_000_000L + HOUR,
) {
    data class Entity(val id: Long, val blueprint: String, val identifier: String, val repository: String?)

    /** [otherCheckIds] are those of the rule's overrides and of its records, closed ones included: within a bound key's reach too. */
    data class Rule(
        val checkId: String,
        val scope: Set<Long>,
        val active: Boolean = true,
        val manual: Set<Long> = emptySet(),
        val otherCheckIds: Set<String> = emptySet(),
    )

    /** A raw 6.8 answer per check id, which replaces the one built from the rules (the `due.json` fixture). */
    val dueAnswers = mutableMapOf<String, String>()

    /** Every request body received, in order. */
    val bodies = mutableListOf<String>()

    /** The stored results: (rule, entity id) to the run ids that reported them. */
    val stored = mutableMapOf<Pair<String, Long>, MutableList<String>>()

    val engine = MockEngine { request ->
        val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
        bodies += body
        when {
            request.headers["Authorization"] != "Bearer $key" -> problem(HttpStatusCode.Unauthorized, "The key is missing or unknown.")
            request.method == HttpMethod.Get && request.url.encodedPath == "/integration/conformance/v1/due" -> due(request)
            request.method == HttpMethod.Post && request.url.encodedPath == "/integration/conformance/v1/results" -> results(body)
            else -> problem(HttpStatusCode.NotFound, "Not found.")
        }
    }

    fun client(): KtorToadie = KtorToadie(HttpClient(engine), key, BASE)

    private fun MockRequestHandleScope.due(request: HttpRequestData): HttpResponseData {
        val checkId = request.url.parameters["checkId"]
        return when {
            checkId == null -> problem(HttpStatusCode.BadRequest, "checkId is required.")
            isForeign(checkId) -> problem(HttpStatusCode.Forbidden, "The key is not bound to this check id.")
            else -> json(dueAnswers[checkId] ?: dueFromRules(checkId))
        }
    }

    private fun isForeign(checkId: String) = boundCheckIds != null && checkId !in boundCheckIds

    /** The records of active rules with [checkId] whose entities are automated and have no result yet. */
    private fun dueFromRules(checkId: String): String {
        val items = buildJsonArray {
            rules.filter { (_, rule) -> rule.active && rule.checkId == checkId }.forEach { (ruleKey, rule) ->
                entities.filter { it.id in rule.scope && it.id !in rule.manual && (ruleKey to it.id) !in stored }.forEach { entity ->
                    add(
                        buildJsonObject {
                            put("rule", ruleKey)
                            put("entity", entityJson(entity, withRepository = true))
                            put("reason", "UNKNOWN")
                        },
                    )
                }
            }
        }
        return buildJsonObject { put("items", items) }.toString()
    }

    private fun MockRequestHandleScope.results(body: String): HttpResponseData {
        val request = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
        val rows = request?.get("results") as? JsonArray
        val runId = (request?.get("runId") as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when {
            rows == null || runId == null -> problem(HttpStatusCode.BadRequest, "The body cannot be read.")
            rows.any { row -> row.text("checkId")?.let(::isForeign) ?: false } ->
                problem(HttpStatusCode.Forbidden, "A row names a check id this key is not bound to.")
            rows.size !in 1..MAX_ROWS -> problem(HttpStatusCode.BadRequest, "A report carries 1 to 200 rows.")
            else -> {
                val answers = rows.mapIndexed { index, row -> judge(index, runId, row) }
                json(buildJsonObject { put("results", JsonArray(answers)) }.toString())
            }
        }
    }

    /** One row's answer: its status, the entity it resolved to when stored, and Toadie's fixed sentence for the status. */
    private fun judge(index: Int, runId: String, row: JsonElement): JsonObject {
        val (status, resolved) = statusOf(runId, row)
        return buildJsonObject {
            put("index", index)
            put("status", if (status == OUT_OF_REACH) "MODE_MISMATCH" else status)
            put("entity", resolved?.let { entityJson(it, withRepository = false) } ?: JsonNull)
            DETAILS[status]?.let { put("detail", it) }
        }
    }

    /** The row's status, in the order a real Toadie finds the problem. */
    private fun statusOf(runId: String, row: JsonElement): Pair<String, Entity?> {
        val ruleKey = row.text("rule")
        val rule = rules[ruleKey]
        val entity = row.member("entity") as? JsonObject
        return when {
            ruleKey == null || entity == null || entity.size != 1 || !rowIsValid(row) -> "INVALID" to null
            boundCheckIds != null && !isWithinReach(rule, row.text("checkId")) -> OUT_OF_REACH to null
            rule == null -> "UNKNOWN_RULE" to null
            !rule.active -> "RULE_NOT_ACTIVE" to null
            else -> store(runId, ruleKey, rule, row, resolve(entity))
        }
    }

    /** T-CR-13: whether [rule] uses [checkId], as its own, an override's or a record's. A rule that was never pushed uses none. */
    private fun isWithinReach(rule: Rule?, checkId: String?) = rule != null && (checkId == rule.checkId || checkId in rule.otherCheckIds)

    /** Stores the result of a resolved row unless its scope, mode or check id says otherwise, or it is a retry. */
    private fun store(runId: String, ruleKey: String, rule: Rule, row: JsonElement, match: Any): Pair<String, Entity?> = when {
        match !is Entity -> "$match" to null
        match.id !in rule.scope -> "NOT_IN_SCOPE" to null
        match.id in rule.manual || row.text("checkId") != rule.checkId -> "MODE_MISMATCH" to null
        stored[ruleKey to match.id]?.contains(runId) == true -> "DUPLICATE" to match
        else -> {
            stored.getOrPut(ruleKey to match.id) { mutableListOf() } += runId
            "ACCEPTED" to match
        }
    }

    private fun rowIsValid(row: JsonElement): Boolean {
        val verdict = row.text("verdict")
        val checkedAt = (row.member("checkedAt") as? JsonPrimitive)?.longOrNull
        val message = row.text("message")
        val evidence = row.member("evidenceUrl")?.takeUnless { it is JsonNull }
        return verdict in setOf("PASS", "FAIL", "ERROR", "NOT_APPLICABLE") &&
            checkedAt != null && checkedAt in (now - THIRTY_DAYS)..(now + FIVE_MINUTES) &&
            (message == null || (message.length <= MAX_MESSAGE && message.none { it.isISOControl() })) &&
            (evidence == null || isEvidenceUrl((evidence as? JsonPrimitive)?.takeIf { it.isString }?.content))
    }

    /**
     * Toadie's own test of an `evidenceUrl` (`requireWebUrl` with `asciiOnly`, https only): an absolute https URL of at most 2000
     * printable ASCII characters with a host, no userinfo (an empty one included) and a port of at most 65535.
     */
    private fun isEvidenceUrl(url: String?): Boolean {
        if (url == null || url.length > MAX_EVIDENCE_URL || !url.all { it.code in 0x21..0x7E }) return false
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            null
        }
        return uri != null && uri.isAbsolute && uri.scheme.lowercase() == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            uri.port <= MAX_PORT
    }

    /** The entity a row names, by id or by repository, or the status when zero or several match. */
    private fun resolve(entity: JsonObject): Any {
        val id = (entity["id"] as? JsonPrimitive)?.longOrNull
        val repository = entity.text("repository")
        val matches = when {
            id != null -> entities.filter { it.id == id }
            repository != null -> entities.filter { it.repository == repository }
            else -> emptyList()
        }
        return when (matches.size) {
            0 -> "UNKNOWN_ENTITY"
            1 -> matches.single()
            else -> "AMBIGUOUS_ENTITY"
        }
    }

    private fun entityJson(entity: Entity, withRepository: Boolean) = buildJsonObject {
        put("id", entity.id)
        put("blueprint", entity.blueprint)
        put("identifier", entity.identifier)
        if (withRepository) put("repository", entity.repository?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun JsonElement.member(name: String): JsonElement? = (this as? JsonObject)?.get(name)

    private fun JsonElement.text(name: String): String? = (member(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun MockRequestHandleScope.json(body: String) =
        respond(body, HttpStatusCode.OK, headersOf("Content-Type", "application/json"))

    private fun MockRequestHandleScope.problem(status: HttpStatusCode, detail: String) =
        respond(
            buildJsonObject {
                put("title", status.description)
                put("status", status.value)
                put("detail", detail)
            }.toString(),
            status,
            headersOf("Content-Type", "application/problem+json"),
        )

    companion object {
        const val BASE = "https://toadie.test"
        private const val MAX_ROWS = 200

        /** Not a status of its own: a `MODE_MISMATCH` with the detail of a rule outside a bound key's reach (T-CR-13). */
        private const val OUT_OF_REACH = "OUT_OF_REACH"
        private val DETAILS = mapOf(
            "INVALID" to "The row's shape is wrong.",
            "UNKNOWN_RULE" to "No rule with that key has been pushed.",
            "RULE_NOT_ACTIVE" to "The rule is not active.",
            "UNKNOWN_ENTITY" to "The entity cannot be resolved.",
            "AMBIGUOUS_ENTITY" to "The entity cannot be resolved.",
            "NOT_IN_SCOPE" to "The entity is not in the rule's scope.",
            "MODE_MISMATCH" to "The entity's mode or check id differs.",
            OUT_OF_REACH to "No rule with that key uses this check id.",
            "DUPLICATE" to "Already stored for this run.",
        )
        private const val MAX_MESSAGE = 500
        private const val MAX_EVIDENCE_URL = 2000
        private const val MAX_PORT = 65_535
        private const val HOUR = 3_600_000L
        private const val FIVE_MINUTES = 300_000L
        private const val THIRTY_DAYS = 30L * 24 * HOUR
    }
}
