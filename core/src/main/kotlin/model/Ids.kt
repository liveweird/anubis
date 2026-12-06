package ch.nokillswit.anubis.model

/**
 * The grammar of check and pack ids. A pack id is the conformance contract's `checkId` (DESIGN.md C5), so both follow the
 * contract's grammar (`conformance/v1` §5.1): a lowercase letter or digit, then up to 63 of `a-z 0-9 . _ -`.
 */
private val ID_GRAMMAR = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

private fun requireId(kind: String, raw: String): String {
    require(ID_GRAMMAR.matches(raw)) { "a $kind id must match ${ID_GRAMMAR.pattern} (conformance/v1 §5.1)" }
    return raw
}

/** The id of a check (C1), for example `doc.links-resolve`. */
@JvmInline
value class CheckId(val value: String) {
    init {
        requireId("check", value)
    }

    override fun toString(): String = value

    companion object {
        /** The id, or `null` when [raw] breaks the grammar. */
        fun parse(raw: String): CheckId? = if (ID_GRAMMAR.matches(raw)) CheckId(raw) else null
    }
}

/** The id of a pack (C5) with its version, for example `tests.v1`: the `checkId` an ADR's rule names. */
@JvmInline
value class PackId(val value: String) {
    init {
        requireId("pack", value)
    }

    override fun toString(): String = value

    companion object {
        /** The id, or `null` when [raw] breaks the grammar. */
        fun parse(raw: String): PackId? = if (ID_GRAMMAR.matches(raw)) PackId(raw) else null
    }
}
