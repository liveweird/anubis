package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.Severity
import java.time.Clock
import java.time.Duration

/**
 * The version bumps Dependabot has open (DESIGN.md M2-3): one GitHub request for the oldest [LIMIT] pull requests `dependabot[bot]`
 * opened and left open. A repo that never bumps, or lets bumps wait, shows it in the age of its oldest one. A repo without a
 * Dependabot configuration has nothing open by construction: it measures 0, with a finding that says why.
 *
 * Measurements: `open_bumps` (at most [LIMIT]: a longer queue is counted by its oldest [LIMIT], and says so) and
 * `oldest_bump_days`, the whole days since the oldest was opened (0 when none is open).
 */
class DependabotBumps(private val github: GitHub, private val clock: Clock) : Check {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = setOf("open_bumps", "oldest_bump_days")

    override fun run(context: CheckContext): CheckOutcome {
        val repo = GitHubRepo.of(context.repo.address)
            ?: return CheckOutcome.failed("${context.repo.address} is not a github.com repository")
        // The path FactDetector looks for (`.yml` or `.yaml`): the finding points at the file that is there.
        val config = CONFIGS.firstOrNull { path -> context.source.tree.files.any { it.path == path } }
        return if (config != null) measure(repo, config) else unconfigured()
    }

    private fun measure(repo: GitHubRepo, config: String): CheckOutcome {
        val bumps = github.openPullRequests(repo, AUTHOR, LIMIT)
        val oldest = bumps.minOfOrNull { it.createdAt }
        val days = oldest?.let { Duration.between(it, clock.instant()).toDays().coerceAtLeast(0) } ?: 0L
        val findings = if (bumps.size >= LIMIT) {
            val message = "at least $LIMIT Dependabot pull requests are open; only the oldest $LIMIT are counted"
            listOf(Finding(config, null, Severity.LOW, message))
        } else {
            emptyList()
        }
        return CheckOutcome(measurements(bumps.size, days), findings, PROVENANCE)
    }

    private fun unconfigured() = CheckOutcome(
        measurements(0, 0),
        listOf(Finding(CONFIGS.first(), null, Severity.LOW, "the repo has no Dependabot configuration (${CONFIGS.first()})")),
        PROVENANCE,
    )

    private fun measurements(open: Int, oldestDays: Long) = listOf(
        Measurement("open_bumps", open.toDouble(), "count", Direction.LOWER_IS_BETTER),
        Measurement("oldest_bump_days", oldestDays.toDouble(), "days", Direction.LOWER_IS_BETTER),
    )

    companion object {
        val ID = CheckId("dependabot-bumps")

        /** The most pull requests one request lists (GitHub's page size). */
        const val LIMIT = 100
        private const val AUTHOR = "dependabot[bot]"
        private val CONFIGS = listOf(".github/dependabot.yml", ".github/dependabot.yaml")
        private val PROVENANCE = Provenance("github-issues-api", KtorGitHub.API_VERSION)
    }
}
