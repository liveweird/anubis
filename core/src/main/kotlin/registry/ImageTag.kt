package ch.nokillswit.anubis.registry

/** Longest tag read as a version; a longer one is not orderable (as [MavenVersion]'s own bound). */
private const val MAX_TAG_LENGTH = 64

/**
 * A tag's parts: an optional `v`, the numbers, an optional build (`_9`), an optional qualifier with its separator (`-jdk-noble`).
 * The qualifier is read by [MavenVersion] (a pre-release marker, or a flavour), so its grammar stays one and untouched.
 */
private val TAG = Regex("^(v?)([0-9]+(?:\\.[0-9]+)*)(?:_([0-9]+))?([.-][A-Za-z](?:[0-9A-Za-z._-]*[0-9A-Za-z])?)?$")

/** Where [TAG] captures its parts. */
private const val PREFIX = 1
private const val NUMBERS = 2
private const val BUILD = 3
private const val QUALIFIER = 4

/**
 * The tags above a used one a gap is measured against: the [newest] of all the tags that compete with it, and the newest of its
 * own major line ([inLine]; null when it is the same tag as [newest], or the line has none above).
 */
data class NewerTags(val newest: ImageTag, val inLine: ImageTag?)

/**
 * A Docker image tag that names a version (DESIGN.md M2-3b): `v?`, numbers, an optional `_build` (Temurin's `21.0.13_9`), an
 * optional qualifier, composed over [MavenVersion] (numbers, pre-release stage, flavour). Ordering: the numbers, the stage, the
 * build (none is 0): `21.0.13.1_2` is above `21.0.13_9`. [competesWith] holds only for the same flavour (`-alpine`, `-jdk-noble`),
 * the same `v` prefix and the same kind of numbering, and never for a pre-release against a release. A tag with no build stands
 * for every longer tag that begins with its numbers ([stands]): `24-alpine` holds `24.24.0-alpine`.
 */
class ImageTag private constructor(
    val raw: String,
    private val prefix: String,
    private val version: MavenVersion,
    private val build: Long?,
) : Comparable<ImageTag> {
    /** The leading number: how a "major" is read. */
    val major: Long get() = version.major

    private val numbers: List<Long> get() = version.numbers

    override fun compareTo(other: ImageTag): Int =
        version.compareTo(other.version).takeIf { it != 0 } ?: (build ?: 0).compareTo(other.build ?: 0)

    /** Whether this tag may be the newest of [used]: same `v`, same flavour and numbering, no pre-release against a release. */
    fun competesWith(used: ImageTag): Boolean = prefix == used.prefix && version.competesWith(used.version)

    /** Whether this tag, which names no build, stands for [other]: it is [other]'s own numbers cut short (`24` for `24.24.0`). */
    private fun stands(other: ImageTag): Boolean =
        build == null && other.numbers.take(numbers.size) == numbers && (other.numbers.size > numbers.size || other.build != null)

    override fun toString(): String = raw

    companion object {
        /** The tag in [raw], or null when it names no orderable version (`latest`, `lts-alpine`, `8u472-b08-jdk`, a range, too long). */
        fun parse(raw: String): ImageTag? = raw.takeIf { it.length <= MAX_TAG_LENGTH }?.let(TAG::matchEntire)?.let { match ->
            val parts = match.groupValues
            val build = parts[BUILD].takeIf { it.isNotEmpty() }?.let { text -> text.toLongOrNull() ?: return null }
            MavenVersion.parse(parts[NUMBERS] + parts[QUALIFIER])?.let { ImageTag(raw, parts[PREFIX], it, build) }
        }

        /**
         * The tags of [available] above [used] that its gap is measured against, or null when none is above it. A tag counts only
         * when it competes with [used], is above it, and is not one [used] stands for. Of equal versions the more specific wins
         * (`19.0-alpine` over `19-alpine`, one with a build over one without), then the later by its text, so the answer does not
         * depend on the order of [available].
         */
        fun newerThan(used: ImageTag, available: Collection<String>): NewerTags? {
            val above = available.sorted().mapNotNull(::parse).filter { it.competesWith(used) && it > used && !used.stands(it) }
            val newest = above.maxWithOrNull(SPECIFIC) ?: return null
            val inLine = above.filter { it.major == used.major }.maxWithOrNull(SPECIFIC)?.takeIf { it !== newest }
            return NewerTags(newest, inLine)
        }

        private val SPECIFIC = compareBy<ImageTag>({ it }, { it.numbers.size }, { it.build != null }, { it.raw })
    }
}
