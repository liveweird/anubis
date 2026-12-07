package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.History
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** How many reads of the store may run at once: each opens its own small connection pool, so the cap bounds Postgres's connections. */
const val MAX_CONCURRENT_READS = 4

/**
 * The one way the routes read the [History]: its calls block, so each runs on the IO dispatcher, and at most [permits] run at once
 * (a busy page, or a caller that opens many tabs, queues here instead of opening a pool of connections per request until the store
 * has none left; the store's own time-outs bound how long a permit is held).
 */
class HistoryReads(private val history: History, permits: Int = MAX_CONCURRENT_READS) {
    private val gate = Semaphore(permits)

    suspend fun <T> read(call: History.() -> T): T = gate.withPermit { withContext(Dispatchers.IO) { history.call() } }
}
