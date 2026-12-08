package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoredBaseline
import java.time.Instant

/** A store that knows no baseline and keeps every run it is given: what the CLI tests that care little about the store plug in. */
class KeepingStore : Store {
    override fun baselines(keys: Set<BaselineKey>): Map<BaselineKey, Double> = emptyMap()

    override fun record(run: Run, kind: RunKind): Recorded = Recorded(run.results.size, 0, emptyMap())

    override fun storedBaselines(repo: String?, pack: PackId?): List<StoredBaseline> = emptyList()

    override fun accept(acceptance: BaselineAcceptance, at: Instant): AcceptanceOutcome = AcceptanceOutcome.Refused("no result kept")
}
