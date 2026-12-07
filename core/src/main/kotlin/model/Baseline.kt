package ch.nokillswit.anubis.model

/**
 * What a baseline (C9) is kept under: the repo (`RepoRef.address`), the pack with its version, and the measurement. A new pack
 * version starts without baselines.
 */
data class BaselineKey(val repo: String, val pack: PackId, val measurement: MeasurementRef)

/** The accepted values the ratchet thresholds of a run are judged against (DESIGN.md C9, M2-2). */
sealed interface Baselines {
    /** The accepted values there are; a key that is absent has no baseline yet, and its ratchet holds. */
    data class Known(val accepted: Map<BaselineKey, Double>) : Baselines

    /** The baselines could not be read: every ratchet is [ThresholdOutcome.UNMEASURED], for this [reason]. */
    data class Unreadable(val reason: String) : Baselines

    companion object {
        /** No baseline yet, anywhere: every ratchet holds. */
        val NONE = Known(emptyMap())
    }
}
