package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.toadie.EvidenceLinks
import java.nio.file.Path

/**
 * Where the report app is, as a `--due` run learns it (M3-2b): the [links] its rows may carry as `evidenceUrl`, or none, and
 * whether the URL file was [wrong] (the run is then an `ERROR`, unless a result is a `FAIL`).
 */
internal class ReportLinks(val links: EvidenceLinks?, val wrong: Boolean) {
    companion object {
        /** Links are off: no run to report, or no URL file. */
        val OFF = ReportLinks(null, wrong = false)

        /**
         * The links the URL [file] gives through [stacks]: none when there is no file (links are off, the default, and nothing is
         * said), and, when the file is wrong, one `report:` note through [note] and no links either.
         */
        fun read(stacks: Stacks, file: Path, note: (String) -> Unit): ReportLinks = try {
            ReportLinks(stacks.reportUrl(file), wrong = false)
        } catch (e: IllegalArgumentException) {
            note("report: ${e.message}")
            ReportLinks(null, wrong = true)
        }
    }
}
