package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.toadie.EvidenceLinks

/**
 * Where the report app is, as a `--due` run learns it (M3-2b): the [links] its rows may carry as `evidenceUrl`, or none, and
 * whether the URL was [wrong] (the run is then an `ERROR`, unless a result is a `FAIL`).
 */
internal class ReportLinks(val links: EvidenceLinks?, val wrong: Boolean) {
    companion object {
        /** Links are off: no run to report, or no report URL. */
        val OFF = ReportLinks(null, wrong = false)

        /**
         * The links the report [url] gives: none when there is none (links are off, the default, and nothing is said), and, when it
         * is wrong, one `report:` note through [note] and no links either (the message never repeats the value).
         */
        fun of(url: String?, note: (String) -> Unit): ReportLinks = try {
            if (url == null) OFF else ReportLinks(EvidenceLinks(url), wrong = false)
        } catch (e: IllegalArgumentException) {
            note("report: ${e.message}")
            ReportLinks(null, wrong = true)
        }
    }
}
