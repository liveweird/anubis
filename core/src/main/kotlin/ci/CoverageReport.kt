package ch.nokillswit.anubis.ci

/** One kind of coverage of a whole project: [covered] of [total] units (lines, branches). */
class Coverage(val covered: Long, val total: Long) {
    /** The share covered, in percent, or null when there is nothing to cover (0 of 0 is not 100%, it is not measured). */
    val pct: Double? get() = if (total > 0) covered * PERCENT / total else null

    private companion object {
        const val PERCENT = 100.0
    }
}

/** The whole-project coverage a report states; null: the report does not state that kind. */
class CoverageReport(val lines: Coverage?, val branches: Coverage?)
