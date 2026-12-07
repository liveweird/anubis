package ch.nokillswit.anubis.model

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * The bound a threshold puts on a measurement: a [Fixed] one written in the pack (`min`, `max`), or a [Ratchet], which is
 * fixed per repo only when it meets the accepted baseline (C4, C9, M2-2).
 */
sealed interface Bound {
    /** Which side of the limit the measurement must stay on; a ratchet's is the measurement's own direction. */
    enum class Kind { AT_LEAST, AT_MOST, RATCHET }

    val kind: Kind

    /** A bound with a value: what a result is judged against, whether the pack wrote it or a baseline gave it. */
    sealed interface Fixed : Bound {
        /** The bound's value, in the measurement's unit. */
        val limit: Double

        /**
         * How far [value] is inside the bound, in the measurement's unit: zero or more holds, below zero breaks. The report
         * shows it, so a measurement that barely holds is visible before it breaks.
         */
        fun margin(value: Double): Double
    }

    /** The measurement must be at least [min]. */
    data class AtLeast(val min: Double) : Fixed {
        override val kind get() = Kind.AT_LEAST
        override val limit get() = min

        init {
            require(min.isFinite()) { "a bound's limit must be a finite number" }
        }

        override fun margin(value: Double): Double = value - min

        override fun toString(): String = ">= ${min.plain()}"
    }

    /** The measurement must be at most [max]. */
    data class AtMost(val max: Double) : Fixed {
        override val kind get() = Kind.AT_MOST
        override val limit get() = max

        init {
            require(max.isFinite()) { "a bound's limit must be a finite number" }
        }

        override fun margin(value: Double): Double = max - value

        override fun toString(): String = "<= ${max.plain()}"
    }

    /** The measurement must be no worse than the accepted baseline of its repo, "worse" being the measurement's direction. */
    data object Ratchet : Bound {
        override val kind get() = Kind.RATCHET

        /** The fixed bound the [baseline] makes for a measurement that is better the way [direction] says. */
        fun against(baseline: Double, direction: Direction): Fixed =
            if (direction == Direction.LOWER_IS_BETTER) AtMost(baseline) else AtLeast(baseline)

        override fun toString(): String = "ratchet"
    }
}

/** Maps one measurement to pass or fail (DESIGN.md C4). */
data class Threshold(val measurement: MeasurementRef, val bound: Bound) {
    override fun toString(): String = "$measurement $bound"
}

/** A number without a trailing `.0` when it is whole: `90`, `12.5`. */
internal fun Double.plain(): String = BigDecimal.valueOf(this).stripTrailingZeros().toPlainString()

/**
 * A number for a person to read (the text report): whole as `12`, otherwise rounded half up to at most [decimals] (two) decimals
 * with the trailing zeros trimmed: `10.17`, `59.6`, `0.78`. BigDecimal formats without a locale, so the separator is always the
 * dot. The JSON report keeps the exact value.
 */
internal fun Double.display(decimals: Int = 2): String =
    BigDecimal.valueOf(this).setScale(decimals, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
