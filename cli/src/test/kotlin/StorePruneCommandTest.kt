package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.store.Pruned
import ch.nokillswit.anubis.store.Retention
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `anubis store prune` (0.29.0): what the command asks the store (the cut-off, delete or not), what it prints and the exit code of
 * each refusal. The store is an in-process stub: the store's side is `PruneStoreTest`.
 */
class StorePruneCommandTest {
    private val now = Instant.parse("2026-12-09T12:00:00Z")

    private class PruneStub(var answer: (Boolean) -> Pruned, var failure: String? = null) : Store by KeepingStore() {
        val asked = mutableListOf<Pair<Instant, Boolean>>()

        override val retention = Retention { startedBefore, delete ->
            failure?.let { throw StoreException(it, IllegalStateException(it)) }
            asked += startedBefore to delete
            answer(delete)
        }
    }

    private val some = { delete: Boolean ->
        Pruned(
            runs = 4, results = 1, findings = 340,
            oldest = Instant.parse("2026-09-10T12:00:00Z"), newest = Instant.parse("2026-09-13T12:00:00Z"), spared = 1, deleted = delete,
        )
    }
    private var store = PruneStub(some)
    private val storeAsked = mutableListOf<StoreUrl>()
    private var places: () -> Places = { Places.DEFAULT }

    private val environment = Environment(
        catalog = Catalog(emptyList(), emptyList()),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(now, ZoneOffset.UTC),
        newRunId = { RunId("never") },
        stacks = Stacks(
            toadie = { _, _ -> error("a store command never talks to Toadie") },
            store = { url ->
                storeAsked += url
                store
            },
            places = { places() },
        ),
        workspace = { Workspace { error("a store command reads no repo") } },
    )

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, environment)
        return Result(code, out.toString(), err.toString())
    }

    @Test
    fun `the root help lists store, and its own help lists prune`() {
        assertTrue(Regex("""\n {2}store +[A-Z]""").containsMatchIn(anubis("--help").out))
        val help = anubis("store", "--help")
        assertEquals(ExitCode.OK, help.code)
        assertTrue(Regex("""\n {2}prune +[A-Z]""").containsMatchIn(help.out), help.out)
    }

    @Test
    fun `without --yes it asks for a dry run, says what would go and what was spared, and deletes nothing`() {
        val result = anubis("store", "prune", "--older-than", "40")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            """
            would delete 4 runs with 1 result and 340 findings (started 2026-09-10T12:00:00Z to 2026-09-13T12:00:00Z)
            spared 1 run older than 40 days: a pair's newest results, a baseline or an acceptance refer to them
            nothing was deleted: add --yes to delete
            """.trimIndent() + "\n",
            result.out,
        )
        assertEquals("", result.err)
        assertEquals(listOf(Instant.parse("2026-10-30T12:00:00Z") to false), store.asked)
        assertEquals(listOf(Places.DEFAULT.storeUrl), storeAsked)
    }

    @Test
    fun `with --yes it deletes and says it did, with the same counts`() {
        val result = anubis("store", "prune", "--older-than", "90", "--yes")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            """
            deleted 4 runs with 1 result and 340 findings (started 2026-09-10T12:00:00Z to 2026-09-13T12:00:00Z)
            spared 1 run older than 90 days: a pair's newest results, a baseline or an acceptance refer to them
            """.trimIndent() + "\n",
            result.out,
        )
        assertEquals(listOf(Instant.parse("2026-09-10T12:00:00Z") to true), store.asked)
    }

    @Test
    fun `with nothing to delete it says so without a range`() {
        store.answer = { delete -> Pruned(0, 0, 0, null, null, 3, delete) }
        val result = anubis("store", "prune", "--older-than", "30")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertTrue(result.out.startsWith("would delete 0 runs with 0 results and 0 findings\nspared 3 runs older than 30 days"), result.out)
        assertEquals(Instant.parse("2026-11-09T12:00:00Z"), store.asked.single().first)
    }

    @Test
    fun `fewer than 30 days, a missing or a wrong number is a usage error and asks nothing`() {
        listOf(
            arrayOf("store", "prune"),
            arrayOf("store", "prune", "--older-than", "29"),
            arrayOf("store", "prune", "--older-than", "0"),
            arrayOf("store", "prune", "--older-than", "-5"),
            arrayOf("store", "prune", "--older-than", "many"),
            arrayOf("store", "prune", "--older-than", "40.5"),
        ).forEach { args ->
            val result = anubis(*args)
            assertEquals(ExitCode.USAGE, result.code, args.toList().toString())
            assertEquals("", result.out)
        }
        assertEquals(emptyList(), store.asked)
        assertEquals(emptyList(), storeAsked)
        assertTrue("at least 30" in anubis("store", "prune", "--help").out)
    }

    @Test
    fun `the store is the flag's, else the environment's, and a wrong environment or flag is refused`() {
        val flagged = anubis("store", "prune", "--older-than", "40", "--store-url", "jdbc:postgresql://localhost:25441/anubis")
        assertEquals(ExitCode.OK, flagged.code, flagged.err)
        assertEquals("jdbc:postgresql://localhost:25441/anubis", storeAsked.single().jdbc)

        places = { throw IllegalArgumentException("invalid configuration: invalid ANUBIS_STORE_URL") }
        val wrong = anubis("store", "prune", "--older-than", "40")
        assertEquals(ExitCode.ERROR, wrong.code)
        assertTrue("anubis: invalid configuration: invalid ANUBIS_STORE_URL" in wrong.err, wrong.err)

        val usage = anubis("store", "prune", "--older-than", "40", "--store-url", "jdbc:postgresql://db.example.com:5432/anubis")
        assertEquals(ExitCode.USAGE, usage.code)
    }

    @Test
    fun `a store that cannot answer is an ERROR with the store's line`() {
        store.failure = "the store at jdbc:postgresql://anubis-store:5432/anubis could not prune the runs: connection refused"
        val result = anubis("store", "prune", "--older-than", "40", "--yes")
        assertEquals(ExitCode.ERROR, result.code)
        assertEquals("anubis: store: ${store.failure}\n", result.err)
        assertEquals("", result.out)
    }
}
