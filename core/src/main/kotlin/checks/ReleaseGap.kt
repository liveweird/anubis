package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.Release
import ch.nokillswit.anubis.registry.MavenVersion

/**
 * The version a repo pins a release by: [version] is the numbers it names and [exact] whether they name one release (three numbers
 * or more, or a Gradle version) or the newest release that starts with them (`@v6` is the newest 6.x). [label] is the pin as the
 * repo writes it, for messages.
 */
internal data class Pin(val version: MavenVersion, val exact: Boolean, val label: String)

/**
 * How far behind the newest release of a GitHub repository a pinned version is: the lookup the Gradle wrapper and the GitHub Actions
 * checks share (DESIGN.md M2-3, `deps.v2`). The newest release is the highest VERSION among the published, non-prerelease releases
 * of the newest [LIST] (never the latest date: a backport of an old line is published after a new major); the gap is the time
 * between the two releases' publication dates. An exact release the newest [LIST] do not hold is asked by its tag, rebuilt from the
 * parsed numbers, never from the repo's text.
 */
internal class ReleaseGap(private val github: GitHub) {
    /** One release of the listing with the version its tag names. */
    private data class Listed(val version: MavenVersion, val release: Release)

    /** The lookup of [pin] against the releases of `owner/name`; the repo is built through [GitHubRepo.of] only (no `.` or `..`). */
    fun lookup(owner: String, name: String, pin: Pin): Lookup {
        val repo = GitHubRepo.of("https://github.com/$owner/$name")
        val releases = repo?.let { github.releases(it, LIST) }
        return when {
            repo == null -> Lookup.Unresolved("$owner/$name is not a GitHub repository name")
            releases == null -> Lookup.Unresolved("GitHub has no repository $repo, or it is private")
            else -> compare(repo, releases, pin)
        }
    }

    private fun compare(repo: GitHubRepo, releases: List<Release>, pin: Pin): Lookup {
        val listed = releases.mapNotNull { release -> versionOf(release.tag)?.let { Listed(it, release) } }
        val stable = listed.filter { !it.release.prerelease && !it.version.isPreRelease }
        // Fewer than a page: the listing holds every release, so a tag it lacks is not asked for (it would be a wasted request).
        val complete = releases.size < LIST
        val used = if (pin.exact) {
            exact(repo, listed, pin.version, complete)
        } else {
            stable.filter { startsWith(it.version, pin.version) }.maxByOrNull { it.version }
        }
        if (used == null) return missing(repo, stable, pin, complete)
        val newest = stable.filter { it.version.competesWith(used.version) }.maxByOrNull { it.version }
        return if (newest == null || newest.version <= used.version) {
            Lookup.Current
        } else {
            val major = newest.version.major > used.version.major
            UpdateGaps.behind(newest.release.tag, used.release.publishedAt, newest.release.publishedAt, major)
        }
    }

    /**
     * The lookup of a pin no release of the listing is at. An exact pin whose tag does not exist is unresolved. A floating pin
     * (`@v2`) whose line is older than the newest [LIST] releases is not current just because the listing cannot place it: when the
     * newest release is above it, it is behind, a major if the newest is a new major, and dated by the release of its line that its
     * tag gives (`v2`, else `v2.0.0`: the line's first release, so the gap is the longest it can be). When no tag of the line gives a
     * date, or the listing is [complete] and so holds no release of the line, the check is an error, never a pass on nothing.
     */
    private fun missing(repo: GitHubRepo, stable: List<Listed>, pin: Pin, complete: Boolean): Lookup {
        val newest = stable.filter { it.version.competesWith(pin.version) }.maxByOrNull { it.version }
        return when {
            newest == null || newest.version <= pin.version || pin.exact -> Lookup.Unresolved("$repo has no release for ${pin.label}")
            else -> {
                val behind = "${pin.label} of $repo is behind ${newest.release.tag}"
                val dated = if (complete) null else lineRelease(repo, pin.version)
                val line = dated ?: throw UnreadableManifest("$behind, but no release of its line gives a date")
                val major = newest.version.major > pin.version.major
                UpdateGaps.behind(newest.release.tag, line.publishedAt, newest.release.publishedAt, major)
            }
        }
    }

    /** The release of the pinned line that its tag names, asked by the tags rebuilt from the numbers (never the repo's text). */
    private fun lineRelease(repo: GitHubRepo, version: MavenVersion): Release? =
        listOfNotNull(tagOf(version, pad = false), tagOf(version)).distinct().firstNotNullOfOrNull { github.release(repo, it) }

    /**
     * The release that is exactly [version], flavour included: in the listing, else, when the listing is not [complete], by its tag
     * when the numbers alone give the tag.
     */
    private fun exact(repo: GitHubRepo, listed: List<Listed>, version: MavenVersion, complete: Boolean): Listed? =
        listed.firstOrNull { it.version.compareTo(version) == 0 && it.version.competesWith(version) }
            ?: tagOf(version)?.takeUnless { complete }
                ?.let { tag -> github.release(repo, tag)?.let { release -> Listed(version, release) } }

    /** Whether [version] begins with the numbers of [prefix] (`6.3.0` begins with `6`). */
    private fun startsWith(version: MavenVersion, prefix: MavenVersion): Boolean =
        version.numbers.take(prefix.numbers.size) == prefix.numbers

    companion object {
        /** How many releases one request lists: GitHub's page size. */
        const val LIST = 100

        private const val PLAIN_NUMBERS = 3
        private val NUMBERS = Regex("[0-9]+(?:\\.[0-9]+)*")

        /** The version a release tag names (`v6.3.0`, `8.5.0`), or null when it names none. */
        fun versionOf(tag: String): MavenVersion? = MavenVersion.parse(tag.removePrefix("v"))

        /**
         * The tag of the release [version] names: `v` and its numbers, at least three when [pad] (`8.5` is `v8.5.0`), as the repos
         * this reads tag their releases. Null for a pre-release or a flavour (`1.2.3-jre`): the numbers alone do not say which release.
         */
        fun tagOf(version: MavenVersion, pad: Boolean = true): String? {
            if (!NUMBERS.matches(version.raw)) return null
            val padding = if (pad) List(maxOf(0, PLAIN_NUMBERS - version.numbers.size)) { 0L } else emptyList()
            return "v" + (version.numbers + padding).joinToString(".")
        }
    }
}
