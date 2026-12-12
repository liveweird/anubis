package ch.nokillswit.anubis.model

/** How a check measures (DESIGN.md §6): tool first, LLM last. */
enum class CheckKind { TOOL, SCRIPT, LLM }

/**
 * What a check runs against: the [repo] and, for a check that reads its files, the [source] of its tree and facts (M2-1). The
 * source is lazy and shared by every check of the repo in a run; a check that does not read the repo never opens it. Where a
 * run has no workspace the source is [RepoSource.None], which throws when used.
 */
data class CheckContext(val repo: RepoRef, val source: RepoSource = RepoSource.None)

/**
 * One executable unit (DESIGN.md C1): it yields measurements and findings, never a verdict. A check is idempotent and read-only
 * against the repo. It reports a failure to measure by returning an outcome with an [CheckOutcome.error] (or by throwing); the
 * runtime turns either into an `ERROR`, never a `FAIL`.
 */
interface Check {
    val id: CheckId
    val kind: CheckKind

    /**
     * The measurements this check reports whenever it measures: the ones a pack may put a threshold on (`anubis validate`
     * refuses any other). A check may report more (per-job durations, say), for trends and findings only.
     */
    val measures: Set<String>

    fun run(context: CheckContext): CheckOutcome
}

/**
 * A check that reads the repo's files (`context.source`) whatever the packs say about applicability. A run opens the repo's
 * workspace (M2-1) only when a pack of the repo has an `appliesTo` or one of its checks is a [ReadsRepo]; a check that does not
 * read the repo never causes it to be opened.
 */
interface ReadsRepo

/** Who measured: the tool and its version, or (for an `llm` check) the model and the prompt version. */
data class Provenance(val source: String, val version: String)

/** What one run of a check yields (DESIGN.md §6 `CheckOutcome`). */
data class CheckOutcome(
    val measurements: List<Measurement>,
    val findings: List<Finding> = emptyList(),
    val provenance: Provenance? = null,
    /** Set when the check could not measure; its measurements are then ignored. One line. */
    val error: String? = null,
) {
    init {
        require(measurements.map { it.name }.toSet().size == measurements.size) { "a check outcome names a measurement twice" }
        require(error == null || (error.isNotBlank() && error.lines().size == 1)) { "a check error is one non-blank line" }
    }

    companion object {
        /**
         * The outcome of a check that could not measure. The [reason] often names a file of the repo, so it is made plain here
         * ([plainText]), as a finding is: a path with an escape sequence in it never reaches a terminal, a log or the store raw.
         */
        fun failed(reason: String, provenance: Provenance? = null) =
            CheckOutcome(emptyList(), provenance = provenance, error = plainText(reason))
    }
}
