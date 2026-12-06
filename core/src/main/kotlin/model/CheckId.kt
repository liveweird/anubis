package ch.nokillswit.anubis.model

/**
 * The id of a check or a pack (DESIGN.md C1, C5). A pack id is the conformance contract's `checkId`, so every id follows the
 * contract's grammar (`conformance/v1` §5.1): a lowercase letter or digit, then up to 63 of `a-z 0-9 . _ -`.
 */
@JvmInline
value class CheckId private constructor(val value: String) {
    override fun toString(): String = value

    companion object {
        private val GRAMMAR = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

        /** The id, or `null` when [raw] breaks the grammar. */
        fun parse(raw: String): CheckId? = if (GRAMMAR.matches(raw)) CheckId(raw) else null

        /** The id; throws [IllegalArgumentException] naming the grammar when [raw] breaks it. */
        fun of(raw: String): CheckId =
            requireNotNull(parse(raw)) { "a check id must match ${GRAMMAR.pattern} (conformance/v1 §5.1)" }
    }
}
