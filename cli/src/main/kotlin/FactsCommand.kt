package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.facts.FactDetector
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.oneLine
import ch.nokillswit.anubis.report.FactsReport
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required

/**
 * `anubis facts --repo <path|url>` (DESIGN.md M2-1): prints what the fact detector finds in a repo: its traits, languages, build,
 * packages, specs, docs and CI. A repo that cannot be read exits with [ExitCode.ERROR] and a one-line message; nothing is
 * stored or reported. An https repo is fetched into the workspace, a local one is read at HEAD (or as a directory).
 */
internal class FactsCommand(private val environment: Environment) : CoreCliktCommand(name = "facts") {
    private val repo by option("--repo", metavar = "PATH|URL", help = "the repo to read").repoRef().required()

    override fun help(context: Context) = "Print the facts the detector finds in one repo: traits, languages, build, docs and CI."

    override fun run() {
        val facts = try {
            FactDetector.detect(setUp { environment.workspace() }.open(repo))
        } catch (e: RepoUnreadable) {
            throw CliktError("anubis: ${e.oneLine()}", e, statusCode = ExitCode.ERROR)
        }
        echo(FactsReport.render(repo, facts), trailingNewline = false)
    }
}
