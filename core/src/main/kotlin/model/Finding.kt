package ch.nokillswit.anubis.model

/** How much a finding matters; LLM findings of [MEDIUM] or higher are re-verified before they count (DESIGN.md §4.4). */
enum class Severity { LOW, MEDIUM, HIGH }

/**
 * A located observation (DESIGN.md C3): it explains a measurement, it is never the verdict. [path] is relative to the repo,
 * [line] is 1-based when the finding points at one, and [message] is one line.
 *
 * A finding carries text a repo holds (a path, a package name, a `uses:`), and goes on to a report, a terminal and a store, so it
 * is made plain when it is built, whoever builds it: every control character (C0 including NUL and ESC, DEL, C1, and the Unicode
 * line and paragraph separators) becomes a space, and a message longer than [MAX_MESSAGE] characters is cut, with an ellipsis.
 */
@ConsistentCopyVisibility
data class Finding private constructor(val path: String, val line: Int?, val severity: Severity, val message: String) {
    init {
        require(path.isNotBlank()) { "a finding needs a path" }
        require(line == null || line >= 1) { "a finding's line is 1-based" }
        require(message.isNotBlank()) { "a finding's message is not blank" }
    }

    override fun toString(): String = if (line == null) "$path: $message" else "$path:$line: $message"

    companion object {
        /** The longest message a finding keeps, as long as the one a report row keeps. */
        const val MAX_MESSAGE = 500

        private val LINE_BREAKS = setOf(' ', ' ')

        /** The finding at [path] and [line], its [path] and [message] made plain (see [Finding]). */
        operator fun invoke(path: String, line: Int?, severity: Severity, message: String): Finding =
            Finding(plain(path), line, severity, plain(clamp(message)))

        private fun plain(text: String): String = text.map { if (it.isISOControl() || it in LINE_BREAKS) ' ' else it }.joinToString("")

        /** Never splits a surrogate pair: a lone half is not text. Cut first, so that making it plain costs the limit, not the input. */
        private fun clamp(text: String): String {
            if (text.length <= MAX_MESSAGE) return text
            val cut = if (text[MAX_MESSAGE - 2].isHighSurrogate()) MAX_MESSAGE - 2 else MAX_MESSAGE - 1
            return text.take(cut) + "…"
        }
    }
}
