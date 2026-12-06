package ch.nokillswit.anubis.model

/** Which way is better for a measurement; trends and ratchets (M2-2) read it. */
enum class Direction { HIGHER_IS_BETTER, LOWER_IS_BETTER }

/**
 * A named number with a unit and a direction (DESIGN.md C2), for example `line_pct = 98.85 pct, higher is better`. Raw and
 * lossless: trends are computed on these, never on the score. The name is unique within its check, so a pack names a
 * measurement by (check id, name) ([MeasurementRef]).
 */
data class Measurement(val name: String, val value: Double, val unit: String, val direction: Direction) {
    init {
        require(NAME_GRAMMAR.matches(name)) { "a measurement name must match ${NAME_GRAMMAR.pattern}" }
        require(value.isFinite()) { "measurement $name is not a finite number" }
        require(UNIT_GRAMMAR.matches(unit)) { "the unit of measurement $name must match ${UNIT_GRAMMAR.pattern}" }
    }

    companion object {
        val NAME_GRAMMAR = Regex("^[a-z0-9][a-z0-9_]{0,63}$")
        private val UNIT_GRAMMAR = Regex("^[a-z%][a-z0-9_/%]{0,15}$")
    }
}

/** A measurement as a pack's threshold names it: the check that produces it and its name there. */
data class MeasurementRef(val check: CheckId, val name: String) {
    init {
        require(Measurement.NAME_GRAMMAR.matches(name)) { "a measurement name must match ${Measurement.NAME_GRAMMAR.pattern}" }
    }

    override fun toString(): String = "$check.$name"
}
