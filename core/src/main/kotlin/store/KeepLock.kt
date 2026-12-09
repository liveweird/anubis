package ch.nokillswit.anubis.store

import kotlinx.coroutines.flow.count
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction

/**
 * The key of the transaction-scoped advisory lock every [keepRun] takes first: "anubis" in ASCII (0x616E75626973). Keeps are
 * serialised on it, so a keep reads its previous scores only after every earlier keep has committed, and the result ids, which a
 * sequence hands out at insert, are in the order the keeps' previous scores were read: what the read side derives for a result
 * (`previousScores` over the ids below it) equals the 6.9 delta. The lock is released at commit or rollback; a keep that waits on one
 * held for too long is bounded by the statement and call time-outs like any statement. Only a keep and an acceptance
 * ([acceptBaseline], which writes a baseline too) take this key.
 */
internal const val KEEP_LOCK_KEY = 0x616E75626973L

/** Takes [KEEP_LOCK_KEY] for the rest of the transaction: the first thing a keep and an acceptance do. */
internal suspend fun R2dbcTransaction.takeKeepLock() {
    // `exec` answers a nullable flow of the returned rows; listOfNotNull counts them (collecting the flow runs the statement).
    listOfNotNull(exec("SELECT pg_advisory_xact_lock($KEEP_LOCK_KEY)", explicitStatementType = StatementType.SELECT) { 1 })
        .forEach { it.count() }
}
