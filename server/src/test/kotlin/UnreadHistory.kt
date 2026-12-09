package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.store.History
import ch.nokillswit.anubis.store.KeptAcceptance
import ch.nokillswit.anubis.store.KeptDetail
import ch.nokillswit.anubis.store.KeptOverview
import ch.nokillswit.anubis.store.KeptPairTrend
import ch.nokillswit.anubis.store.KeptRun
import ch.nokillswit.anubis.store.KeptRuns
import ch.nokillswit.anubis.store.RunnerAttempts
import ch.nokillswit.anubis.store.TrendPoint

/** A history no route may read yet: the routes of this step touch nothing, so any read is a test failure. */
object UnreadHistory : History {
    override fun schemaVersion(): Int? = unread()

    override fun runs(offset: Long, limit: Int): KeptRuns = unread()

    override fun run(id: RunId): KeptRun? = unread()

    override fun result(id: Long): KeptDetail? = unread()

    override fun trend(id: Long, limit: Int): List<TrendPoint> = unread()

    override fun overview(limit: Int): KeptOverview = unread()

    override fun pairTrend(repo: RepoRef, pack: PackId, offset: Long, limit: Int): KeptPairTrend = unread()

    override fun adoptions(): Map<PackId, List<String>> = unread()

    override fun acceptances(repo: RepoRef, pack: PackId, limit: Int): List<KeptAcceptance> = unread()

    override fun runnerAttempts(): RunnerAttempts = unread()

    private fun unread(): Nothing = throw AssertionError("the history was read")
}
