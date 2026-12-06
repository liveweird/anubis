package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.model.RunId
import java.time.Clock
import java.time.Instant

/** What a command runs with; tests replace the catalog, the clock and the run ids. */
class Environment(
    val catalog: Catalog,
    val runtime: CheckRuntime,
    val clock: Clock,
    val newRunId: (Instant) -> RunId,
) {
    companion object {
        /** The real one: the built-in catalog, the default check time-out, the system clock, random run ids. */
        fun production() = Environment(
            catalog = Catalog.BUILT_IN,
            runtime = CheckRuntime(CheckRuntime.DEFAULT_TIMEOUT),
            clock = Clock.systemUTC(),
            newRunId = Assessor::randomRunId,
        )
    }
}
