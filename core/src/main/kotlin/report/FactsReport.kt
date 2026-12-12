package ch.nokillswit.anubis.report

import ch.nokillswit.anubis.model.RepoFacts
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.plainText

/**
 * The facts of a repo as plain text (`anubis facts`): what the fact detector found, one line per kind, in the words a pack's
 * `appliesTo` and a check's evidence rules use. Lists are as the detector sorted them; "none" says an empty one. A path of the
 * repo is printed plain ([plainText]): an escape sequence in a file's name never reaches the terminal.
 */
object FactsReport {
    private const val LABEL_WIDTH = 10

    fun render(repo: RepoRef, facts: RepoFacts): String = buildString {
        appendLine("${repo.name}  facts")
        row("traits", list(facts.traits.map { it.id }.sorted()))
        row("languages", list(facts.languages.entries.sortedBy { it.key.id }.map { "${it.key.id} ${it.value}" }))
        row("gradle", "modules ${list(facts.gradle.modules)}; version catalog ${facts.gradle.versionCatalog ?: "none"}")
        row("npm", list(facts.npm.map { "${it.dir} (lockfile ${it.lockfile ?: "none"}, ${it.dependencies.size} dependencies)" }))
        row("openapi", list(facts.openApiSpecs))
        row("e2e", list(facts.e2e))
        val docs = facts.docs
        row(
            "docs",
            "CLAUDE.md ${yesNo(docs.claudeMd)}, README.md ${yesNo(docs.readme)}, .claude/docs ${list(docs.claudeDocs)}, " +
                "${docs.markdownFiles} markdown file(s)",
        )
        val ci = facts.ci
        row("ci", "workflows ${list(ci.workflows)}; budgets ${yesNo(ci.budgets)}; dependabot ${yesNo(ci.dependabot)}")
        row("docker", list(facts.dockerfiles))
        row("compose", list(facts.composeFiles))
    }

    private fun StringBuilder.row(label: String, text: String) {
        appendLine("  ${label.padEnd(LABEL_WIDTH)}${plainText(text)}")
    }

    private fun list(items: List<String>): String = items.joinToString(", ").ifEmpty { "none" }

    private fun yesNo(value: Boolean): String = if (value) "yes" else "no"
}
