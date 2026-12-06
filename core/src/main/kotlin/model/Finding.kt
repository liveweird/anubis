package ch.nokillswit.anubis.model

/** How much a finding matters; LLM findings of [MEDIUM] or higher are re-verified before they count (DESIGN.md §4.4). */
enum class Severity { LOW, MEDIUM, HIGH }

/**
 * A located observation (DESIGN.md C3): it explains a measurement, it is never the verdict. [path] is relative to the repo,
 * [line] is 1-based when the finding points at one, and [message] is one line.
 */
data class Finding(val path: String, val line: Int?, val severity: Severity, val message: String) {
    init {
        require(path.isNotBlank()) { "a finding needs a path" }
        require(line == null || line >= 1) { "a finding's line is 1-based" }
        require(message.isNotBlank() && message.lines().size == 1) { "a finding's message is one non-blank line" }
    }

    override fun toString(): String = if (line == null) "$path: $message" else "$path:$line: $message"
}
