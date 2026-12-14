package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.model.CheckId

/**
 * "How to comply" with each check Anubis ships: what the check reads in an assessed repo, what to change to keep its measurements
 * within a pack's bars, and when it cannot measure. A text is Markdown written for a developer or a coding agent in the ASSESSED
 * repo (the pack page of the report app shows it, the run report links to it and `anubis try` prints it after a failure).
 *
 * The texts are the jar's resources `guidance/<check id>.markdown`, with an `index` of the ids that `core/build.gradle.kts` writes (a
 * jar cannot be listed), read once. The extension is `.markdown` and not `.md` on purpose: `doc-references` and `doc-targets` read
 * every own `*.md` of a repo, Anubis's own included, and these texts name paths of the assessed repo (`scripts/timings/budgets.json`)
 * that would read as Anubis's own broken references.
 */
object CheckGuidance {
    /** The most bytes a text may have: it is shown on a page and printed in a terminal, so it stays a page of its own. */
    const val MAX_BYTES = 3_000

    private const val INDEX = "index"
    private const val EXTENSION = ".markdown"

    private val shipped: Map<CheckId, String> by lazy { load(::resource) }

    /** The text for the check [id], or null when Anubis ships none. */
    fun of(id: CheckId): String? = shipped[id]

    /** The ids of the checks a text is shipped for, sorted. */
    fun ids(): List<CheckId> = shipped.keys.sortedBy { it.value }

    /** A file of the jar's `guidance/`, or null. */
    internal fun resource(name: String): String? = CheckGuidance::class.java.getResource("/guidance/$name")?.readText()

    /** Every text [resource] holds, by the ids its index lists; an id without a text, or one that is no check id, is refused. */
    internal fun load(resource: (String) -> String?): Map<CheckId, String> {
        val index = checkNotNull(resource(INDEX)) { "the check guidance index is missing from the jar" }
        return index.lines().filter { it.isNotBlank() }.associate { name ->
            val id = requireNotNull(CheckId.parse(name)) { "'$name' in the check guidance index is not a check id" }
            id to checkNotNull(resource("$name$EXTENSION")) { "the check guidance for $name is missing from the jar" }
        }
    }
}
