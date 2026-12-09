package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.registry.MavenVersion

/**
 * How far behind the newest Gradle release a repo's wrapper is (DESIGN.md M2-3, `deps.v2`): the version in the `distributionUrl` of
 * the root `gradle/wrapper/gradle-wrapper.properties` (read as text, the URL is never fetched) against the releases of
 * `gradle/gradle` on GitHub, so no new host. The gap is the time between the two releases ([ReleaseGap]); a wrapper a major behind
 * counts in `majors_behind`. A repo with no wrapper, one whose URL is set twice or names no version this check can order, or whose
 * version GitHub has no release for, is an error: nothing would be measured.
 *
 * Measurements: `libyears`, `majors_behind`, `outdated`, `dependencies` (1), `unresolved` (see [UpdateGaps.MEASURES]).
 */
class GradleWrapperGap(github: GitHub) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = UpdateGaps.MEASURES

    private val releases = ReleaseGap(github)

    override fun run(context: CheckContext): CheckOutcome = UpdateGaps.run(PROVENANCE) {
        val (version, line) = wrapperVersion(ManifestFiles.read(context.source.tree, PATH))
        val pin = Pin(version, exact = true, label = version.raw)
        val lookup = when (val found = releases.lookup("gradle", "gradle", pin)) {
            // Nothing to measure is an error, as for the actions: a wrapper that cannot be placed must not pass as current.
            is Lookup.Unresolved -> throw UnreadableManifest("$PATH:$line: ${found.reason}")
            else -> found
        }
        Gathered(listOf(Found(Declared("gradle", version.raw, PATH, line), lookup)))
    }

    /**
     * The version `distributionUrl` names, with its line; [UnreadableManifest] when there is none, when it is set twice (Java
     * properties take the last, a reader that takes the first would measure another wrapper) or when it cannot be ordered.
     */
    private fun wrapperVersion(text: String): Pair<MavenVersion, Int> {
        val (line, url) = distributionUrl(text)
        val named = DISTRIBUTION.find(url)?.let { MavenVersion.parse(it.groupValues[1]) }
        return (named ?: throw UnreadableManifest("$PATH:$line: the distributionUrl names no Gradle version")) to line
    }

    /** The one `distributionUrl` of [text] with its line; [UnreadableManifest] when there is none or more than one. */
    private fun distributionUrl(text: String): Pair<Int, String> {
        val urls = text.lines().withIndex().mapNotNull { (index, line) ->
            URL_LINE.matchEntire(line)?.let { index + 1 to it.groupValues[1].replace("\\", "") }
        }
        val first = urls.firstOrNull() ?: throw UnreadableManifest("$PATH has no distributionUrl")
        if (urls.size > 1) {
            throw UnreadableManifest("$PATH:${urls[1].first}: the distributionUrl is set twice (also on line ${first.first})")
        }
        return first
    }

    companion object {
        val ID = CheckId("gradle-wrapper-gap")

        /** Where the wrapper's properties are: at the root, as every Gradle build of the family has them. */
        const val PATH = "gradle/wrapper/gradle-wrapper.properties"
        private val URL_LINE = Regex("^\\s*distributionUrl\\s*[=:]\\s*(\\S+)\\s*$")
        private val DISTRIBUTION = Regex("/gradle-([0-9][0-9A-Za-z.-]*)-(?:bin|all)\\.zip$")
        private val PROVENANCE = Provenance("github-releases-api", KtorGitHub.API_VERSION)
    }
}
