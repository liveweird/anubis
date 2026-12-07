package ch.nokillswit.anubis.registry

/** Longest version string either ordering reads; a longer one is refused, never compared. */
private const val MAX_VERSION_LENGTH = 64

/** A leading number from here up is a date-style stray (`20040616`), which never competes with a release-numbered version. */
private const val DATE_STYLE_FROM = 1000L

/** From here up a leading number is a full date (`20040616`), which does not compete with a year (`2025`) either. */
private const val FULL_DATE_FROM = 10_000L

/** The order of magnitude of a leading number: release-numbered (0), year-numbered (1), date-stamped (2). Only equals compete. */
private fun numbering(leading: Long): Int = when {
    leading >= FULL_DATE_FROM -> 2
    leading >= DATE_STYLE_FROM -> 1
    else -> 0
}

/** Qualifiers that mark a plain release (Maven's own spellings). */
private val PLAIN_QUALIFIERS = setOf("final", "release", "ga")

/** Pre-release marker words by stage, lowest stage first; a marker is one word, then optionally a number (`rc1`, `beta.2`, `m3`). */
private val PRE_RELEASE_WORDS = listOf(
    setOf("dev", "ea", "eap", "preview", "alpha"),
    setOf("beta"),
    setOf("m", "milestone"),
    setOf("cr", "rc"),
    setOf("snapshot"),
)

private val PRE_STAGES: Map<String, Int> = PRE_RELEASE_WORDS.withIndex().flatMap { (stage, words) -> words.map { it to stage } }.toMap()

/** The stage of a version without a pre-release marker: it outranks every pre-release of the same numbers. */
private val RELEASE_STAGE = PRE_RELEASE_WORDS.size

private val MAVEN_VERSION = Regex("^([0-9]+(?:\\.[0-9]+)*)(?:[.-]([A-Za-z](?:[0-9A-Za-z._-]*[0-9A-Za-z])?))?$")
private val PRE_RELEASE = Regex("^(${PRE_STAGES.keys.joinToString("|")})[.-]?([0-9]*)$")

/**
 * A Maven-style version: a numeric prefix (`4.2.20`, `2025.0.8`, `3.4`) and an optional qualifier. The qualifier is a plain-release
 * spelling (`Final`, `RELEASE`, `GA`: no flavour), a pre-release ([PRE_STAGES]: `alpha`, `beta`, `m1`, `rc1`, `snapshot`), or
 * anything else, a flavour (`jre`, `android`) that only versions of the same flavour compete with. Ordering: the numbers (a missing
 * number is 0), then the stage (a pre-release is below its release), then the pre-release's own number; flavour is not ordered,
 * it is matched by [competesWith].
 */
class MavenVersion private constructor(
    val raw: String,
    val numbers: List<Long>,
    private val stage: Int,
    private val stageNumber: Long,
    private val flavour: String,
) : Comparable<MavenVersion> {
    /** The leading number: how a "major" is read. */
    val major: Long get() = numbers.first()

    /** Whether the version is a pre-release (alpha, beta, milestone, release candidate, snapshot). */
    val isPreRelease: Boolean get() = stage != RELEASE_STAGE

    override fun compareTo(other: MavenVersion): Int =
        compareNumbers(numbers, other.numbers).takeIf { it != 0 }
            ?: compareValuesBy(this, other, { it.stage }, { it.stageNumber })

    /**
     * Whether this version may be the newest of [used]: the same flavour, no pre-release unless [used] is one, and on the same
     * kind of numbering (a version numbered like a date never competes with one numbered like a release or like a year).
     */
    fun competesWith(used: MavenVersion): Boolean =
        flavour == used.flavour && (!isPreRelease || used.isPreRelease) && numbering(major) == numbering(used.major)

    override fun toString(): String = raw

    companion object {
        /** The version in [raw], or null when it is no Maven-style version (a range, a `+` suffix, a prefix such as `v`, too long). */
        fun parse(raw: String): MavenVersion? =
            raw.takeIf { it.length <= MAX_VERSION_LENGTH }?.let(MAVEN_VERSION::matchEntire)?.let { match ->
                val parts = match.groupValues[1].split('.')
                val numbers = parts.mapNotNull { it.toLongOrNull() }
                if (numbers.size == parts.size) classify(raw, numbers, match.groupValues[2]) else null
            }

        private fun classify(raw: String, numbers: List<Long>, qualifier: String): MavenVersion {
            val lower = qualifier.lowercase()
            val pre = PRE_RELEASE.matchEntire(lower)
            return when {
                lower.isEmpty() || lower in PLAIN_QUALIFIERS -> MavenVersion(raw, numbers, RELEASE_STAGE, 0, "")
                pre != null -> {
                    val (word, number) = pre.destructured
                    MavenVersion(raw, numbers, PRE_STAGES.getValue(word), number.toLongOrNull() ?: 0, "")
                }
                else -> MavenVersion(raw, numbers, RELEASE_STAGE, 0, lower)
            }
        }

        /**
         * The newest of [available] that competes with [used] (see [competesWith]), or [used] itself when none is above it: the
         * gap between a used and a newest version is never negative. Entries that are no Maven-style version are ignored; of
         * equal versions (`3.5` and `3.5.0`) the one that sorts first by its text is taken, so the answer does not depend on
         * the order of [available].
         */
        fun newest(used: MavenVersion, available: Collection<String>): MavenVersion {
            val candidates = available.sorted().mapNotNull(::parse).filter { it.competesWith(used) }
            return (listOf(used) + candidates).maxWith(naturalOrder())
        }

        private fun compareNumbers(a: List<Long>, b: List<Long>): Int =
            (0 until maxOf(a.size, b.size)).map { (a.getOrNull(it) ?: 0).compareTo(b.getOrNull(it) ?: 0) }.firstOrNull { it != 0 } ?: 0
    }
}

/** Where [SEMVER] captures the pre-release and the build metadata, among its groups (major, minor and patch come first). */
private const val PRERELEASE_GROUP = 3
private const val BUILD_GROUP = 4

/** The official grammar (semver.org "FAQ: Is there a suggested regular expression"). */
private val SEMVER = Regex(
    "^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)" +
        "(?:-((?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\\.(?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?" +
        "(?:\\+([0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*))?$",
)

/**
 * SemVer 2.0.0 (https://semver.org/spec/v2.0.0.html), ported from Covenant: `MAJOR.MINOR.PATCH[-prerelease][+build]`. [compareTo]
 * is the full precedence rule (numeric then lexical pre-release identifiers, a pre-release below its release, build metadata
 * ignored). npm resolves its versions by it.
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: String? = null,
    val build: String? = null,
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }).takeIf { it != 0 }
            ?: comparePrerelease(prerelease, other.prerelease)

    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        prerelease?.let { append('-').append(it) }
        build?.let { append('+').append(it) }
    }

    companion object {
        /** The version in [raw], or null when it is not SemVer 2.0 (or a number does not fit an `Int`, or it is too long). */
        fun parseOrNull(raw: String): SemVer? =
            raw.takeIf { it.length <= MAX_VERSION_LENGTH }?.let(SEMVER::matchEntire)?.let { match ->
                val groups = match.destructured.toList()
                val (majorText, minorText, patchText) = groups
                val major = majorText.toIntOrNull()
                val minor = minorText.toIntOrNull()
                val patch = patchText.toIntOrNull()
                if (major == null || minor == null || patch == null) {
                    null
                } else {
                    SemVer(major, minor, patch, groups[PRERELEASE_GROUP].ifEmpty { null }, groups[BUILD_GROUP].ifEmpty { null })
                }
            }

        private fun comparePrerelease(mine: String?, theirs: String?): Int = when {
            mine == theirs -> 0
            mine == null -> 1 // a release outranks any pre-release of the same triple
            theirs == null -> -1
            else -> compareIdentifiers(mine.split('.'), theirs.split('.'))
        }

        private fun compareIdentifiers(xs: List<String>, ys: List<String>): Int =
            xs.zip(ys).map { (x, y) -> compareIdentifier(x, y) }.firstOrNull { it != 0 }
                ?: xs.size.compareTo(ys.size) // a longer identifier list ranks higher

        private fun compareIdentifier(x: String, y: String): Int {
            val xNumeric = x.all(Char::isDigit)
            val yNumeric = y.all(Char::isDigit)
            return when {
                xNumeric && yNumeric -> x.length.compareTo(y.length).takeIf { it != 0 } ?: x.compareTo(y)
                xNumeric -> -1 // numeric identifiers rank below alphanumeric ones
                yNumeric -> 1
                else -> x.compareTo(y)
            }
        }
    }
}
