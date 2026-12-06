package ch.nokillswit.anubis.checks

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** A budgets file that does not follow the shape; [reason] says where. */
class InvalidBudgets(val reason: String, cause: Throwable? = null) : IllegalArgumentException(reason, cause)

/** One CI job's time budget in seconds: what it should take ([target]) and the hard ceiling ([alarm]). */
data class Budget(val target: Double?, val alarm: Double)

/**
 * A repo's declared time budgets, `scripts/timings/budgets.json` (the family's one place for them, read by its own
 * `ci-times.mjs`): the `budgets.ci` rows by job name, and the trend [window], the number of recent runs a median is taken over.
 */
data class Budgets(val window: Int, val ci: Map<String, Budget>) {
    companion object {
        const val PATH = "scripts/timings/budgets.json"
        const val DEFAULT_WINDOW = 5
        /** No larger than the runs `CiDurations` fetches per workflow, so a window is never silently cut short. */
        private const val MAX_WINDOW = 20

        /** The budgets in [text]; a file that does not follow the shape is refused with [InvalidBudgets]. */
        fun parse(text: String): Budgets {
            val root = try {
                Json.parseToJsonElement(text)
            } catch (e: SerializationException) {
                throw InvalidBudgets("$PATH is not valid JSON", e)
            }
            val window = root.member("trend")?.member("window")?.let(::window) ?: DEFAULT_WINDOW
            val rows = root.member("budgets")?.member("ci") as? JsonObject ?: refuse("it has no budgets.ci object")
            val ci = rows.filterKeys { !it.startsWith("_") }.mapValues { (job, row) ->
                val alarm = row.seconds("alarm") ?: refuse("budgets.ci.$job has no alarm in seconds")
                Budget(row.seconds("target"), alarm)
            }
            return Budgets(window, ci)
        }

        private fun window(value: JsonElement): Int =
            (value as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in 1..MAX_WINDOW }
                ?: refuse("trend.window must be a whole number from 1 to $MAX_WINDOW")

        private fun JsonElement.member(name: String): JsonElement? = (this as? JsonObject)?.get(name)

        private fun JsonElement.seconds(name: String): Double? =
            (member(name) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() && it > 0 }

        private fun refuse(reason: String): Nothing = throw InvalidBudgets("$PATH: $reason")
    }
}
