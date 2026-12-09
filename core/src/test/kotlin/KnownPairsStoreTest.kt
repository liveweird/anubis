package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreUrl
import org.flywaydb.core.Flyway
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The known (rule, pack, entity) pairs (V4, DESIGN.md §7.2, M2-8, M5-2): the store's side of `anubis run --due`, on a scratch DB. */
class KnownPairsStoreTest {
    private val database = PostgresTestSupport.newDatabase()
    private val url = PostgresTestSupport.storeUrl(database)
    private val store = PostgresStore.connect(url, PostgresTestSupport.PASSWORD)

    private val names = PackId("names.v1")
    private val abc = "https://github.com/acme/abc"
    private val xyz = "https://github.com/acme/xyz"
    private val seen = Instant.parse("2026-12-01T10:00:00Z")
    private val later = Instant.parse("2026-12-08T10:00:00.250Z")

    private fun key(rule: String = "ADR-1", entity: Long = 21, pack: PackId = names) = PairKey(rule, pack, entity)

    private fun pair(rule: String = "ADR-1", entity: Long = 21, repo: String = abc, pack: PackId = names) =
        KnownPair(key(rule, entity, pack), repo)

    private fun query(sql: String, on: String = database): List<List<String?>> = PostgresTestSupport.connect(on).use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                val columns = rows.metaData.columnCount
                buildList { while (rows.next()) add((1..columns).map { rows.getString(it) }) }
            }
        }
    }

    private fun rows() = query(
        "SELECT rule, pack, entity_id, repo, first_seen_at, last_seen_at, last_tried_at, last_reported_at FROM known_pairs " +
            "ORDER BY rule, pack, entity_id",
    )

    private fun ms(at: Instant) = at.toEpochMilli().toString()

    @Test
    fun `a pair is inserted when first seen, and seeing it again moves only its repository and last-seen time`() {
        assertEquals(2, store.rememberPairs(listOf(pair(), pair("ADR-2", 22, xyz)), seen))
        assertEquals(
            listOf(
                listOf("ADR-1", "names.v1", "21", abc, ms(seen), ms(seen), null, null),
                listOf("ADR-2", "names.v1", "22", xyz, ms(seen), ms(seen), null, null),
            ),
            rows(),
        )

        store.markPairs(listOf(key()), listOf(key()), seen.plusSeconds(5))
        assertEquals(1, store.rememberPairs(listOf(pair(repo = xyz)), later))
        assertEquals(
            listOf(
                listOf("ADR-1", "names.v1", "21", xyz, ms(seen), ms(later), ms(seen.plusSeconds(5)), ms(seen.plusSeconds(5))),
                listOf("ADR-2", "names.v1", "22", xyz, ms(seen), ms(seen), null, null),
            ),
            rows(),
        )
    }

    @Test
    fun `the repository 6_8 shows for an entity is the repository of every known pair of it, listed or not`() {
        val other = PackId("other.v1")
        store.rememberPairs(listOf(pair(), pair("ADR-2", 21), pair(pack = other), pair("ADR-3", 22, xyz)), seen)
        // 6.8 lists only ADR-1 of entity 21 now, from a new address: the entity's other pairs follow, another entity's does not.
        assertEquals(1, store.rememberPairs(listOf(pair(repo = "https://github.com/acme/renamed")), later))
        assertEquals(
            listOf(
                listOf("ADR-1", "names.v1", "21", "https://github.com/acme/renamed", ms(seen), ms(later)),
                listOf("ADR-1", "other.v1", "21", "https://github.com/acme/renamed", ms(seen), ms(seen)),
                listOf("ADR-2", "names.v1", "21", "https://github.com/acme/renamed", ms(seen), ms(seen)),
                listOf("ADR-3", "names.v1", "22", xyz, ms(seen), ms(seen)),
            ),
            rows().map { it.take(6) },
        )
        // An entity listed under two addresses in one call keeps the one listed last.
        store.rememberPairs(listOf(pair(repo = abc), pair("ADR-2", 21, xyz)), later)
        assertEquals(listOf(xyz, xyz, xyz, xyz), rows().map { it[3] })
    }

    @Test
    fun `a pair is its rule, its pack and its entity, so the same entity under another rule or pack is another pair`() {
        val other = PackId("other.v1")
        assertEquals(3, store.rememberPairs(listOf(pair(), pair("ADR-2"), pair(pack = other)), seen))
        assertEquals(3, rows().size)
        assertEquals(1, store.forgetPairs(listOf(key("ADR-2"))))
        assertEquals(listOf("ADR-1" to "names.v1", "ADR-1" to "other.v1"), rows().map { it[0] to it[1] })
    }

    @Test
    fun `the stale pairs are the ones never tried and the ones tried at the cut-off or before, the never tried first, then in key order`() {
        val cutoff = Instant.parse("2026-12-01T00:00:00Z")
        val earlier = cutoff.minusSeconds(3600)
        store.rememberPairs(
            listOf(
                pair("ADR-1", 21, xyz), pair("ADR-1", 22, abc), pair("ADR-1", 23, abc), pair("ADR-1", 24, abc), pair("ADR-0", 25, abc),
                pair("ADR-1", 26, xyz), pair("ADR-1", 27, abc), pair("ADR-1", 28, abc),
            ),
            seen,
        )
        store.markPairs(listOf(key(entity = 22)), emptyList(), cutoff.minusMillis(1))
        store.markPairs(listOf(key(entity = 23)), listOf(key(entity = 23)), cutoff)
        store.markPairs(listOf(key(entity = 24)), listOf(key(entity = 24)), cutoff.plusMillis(1))
        store.markPairs(listOf(key(entity = 26), key(entity = 28)), emptyList(), earlier)
        // Reported but never tried: the report time is information, the pair is still stale.
        store.markPairs(emptyList(), listOf(key(entity = 27)), later)
        assertEquals(
            listOf(
                // Never tried, by repo, rule and entity: 25 (abc, ADR-0), 27 (abc), 21 (xyz).
                pair("ADR-0", 25, abc), pair("ADR-1", 27, abc), pair("ADR-1", 21, xyz),
                // Then the longest-waiting: an hour before the cut-off (26 of xyz and 28 of abc, by repo, so 28 first), 1 ms before
                // it (22) and exactly at it (23); 24 is tried after it.
                pair("ADR-1", 28, abc), pair("ADR-1", 26, xyz), pair("ADR-1", 22, abc), pair("ADR-1", 23, abc),
            ),
            store.stalePairs(cutoff),
        )
        assertEquals(8, store.stalePairs(cutoff.plusMillis(1)).size)
        val empty = PostgresStore.connect(PostgresTestSupport.storeUrl(PostgresTestSupport.newDatabase()), PostgresTestSupport.PASSWORD)
        assertEquals(emptyList(), empty.stalePairs(cutoff))
    }

    @Test
    fun `marking sets the last try of the pairs tried and the last report of the pairs reported, skipping an unknown one`() {
        store.rememberPairs(listOf(pair(), pair("ADR-2", 22), pair("ADR-3", 23)), seen)
        assertEquals(2, store.markPairs(listOf(key(), key("ADR-2", 22), key("ADR-9", 99)), listOf(key(), key("ADR-9", 99)), later))
        assertEquals(
            listOf(
                listOf("ADR-1", "names.v1", "21", abc, ms(seen), ms(seen), ms(later), ms(later)),
                listOf("ADR-2", "names.v1", "22", abc, ms(seen), ms(seen), ms(later), null),
                listOf("ADR-3", "names.v1", "23", abc, ms(seen), ms(seen), null, null),
            ),
            rows(),
        )
        // Only a report, or only a try, is a call of its own.
        assertEquals(0, store.markPairs(emptyList(), listOf(key("ADR-3", 23)), seen))
        assertEquals(listOf(null, ms(seen)), rows().last().takeLast(2))
        assertEquals(1, store.markPairs(listOf(key("ADR-3", 23)), emptyList(), seen))
        assertEquals(listOf(ms(seen), ms(seen)), rows().last().takeLast(2))
    }

    @Test
    fun `forgetting deletes the pairs named, and a pair that is not known is skipped`() {
        store.rememberPairs(listOf(pair(), pair("ADR-2", 22)), seen)
        assertEquals(1, store.forgetPairs(listOf(key("ADR-2", 22), key("ADR-9", 99))))
        assertEquals(listOf("ADR-1"), rows().map { it[0] })
        // A forgotten pair is remembered afresh if 6.8 lists it again.
        store.rememberPairs(listOf(pair("ADR-2", 22)), later)
        assertEquals(ms(later), rows().last()[4])
    }

    @Test
    fun `no pairs and no keys are answers that never connect`() {
        val nowhere = PostgresStore.connect(StoreUrl.parse("jdbc:postgresql://127.0.0.1:1/anubis"), "unused")
        assertEquals(0, nowhere.rememberPairs(emptyList(), seen))
        assertEquals(0, nowhere.markPairs(emptyList(), emptyList(), seen))
        assertEquals(0, nowhere.forgetPairs(emptyList()))
    }

    @Test
    fun `an address nothing listens on is a StoreException for every call`() {
        val dead = PostgresStore.connect(StoreUrl.parse("jdbc:postgresql://localhost:1/anubis"), "hunter2")
        val prefix = "the store at jdbc:postgresql://localhost:1/anubis could not "
        listOf(
            "remember the known pairs" to { dead.rememberPairs(listOf(pair()), seen) },
            "read the known pairs" to { dead.stalePairs(seen) },
            "mark the known pairs" to { dead.markPairs(listOf(key()), listOf(key()), seen) },
            "mark the known pairs" to { dead.markPairs(emptyList(), listOf(key()), seen) },
            "forget the known pairs" to { dead.forgetPairs(listOf(key())) },
        ).forEach { (what, call) ->
            val error = assertFailsWith<StoreException>(what) { call() }
            assertTrue(error.message.orEmpty().startsWith("$prefix$what: "), error.message)
        }
    }

    @Test
    fun `V4 migrates a store that holds V3 data, which stays as it was`() {
        val old = PostgresTestSupport.newDatabase()
        Flyway.configure().dataSource(PostgresTestSupport.jdbcUrl(old), PostgresTestSupport.USER, PostgresTestSupport.PASSWORD)
            .locations("classpath:db/migration").target("3").load().migrate()
        PostgresTestSupport.connect(old).use { connection ->
            connection.createStatement().use {
                it.execute("INSERT INTO runs VALUES ('run-old', 'DUE', '0.21.0', 1, 2)")
                it.execute("INSERT INTO results (run_id, repo, pack, verdict, score) VALUES ('run-old', '$abc', 'names.v1', 'PASS', 100)")
                it.execute(
                    "INSERT INTO baseline_acceptances (repo, pack, check_id, measurement, new_value, reason, accepted_at, result_id) " +
                        "VALUES ('$abc', 'names.v1', 'c', 'm', 3, 'because', 5, 1)",
                )
            }
        }
        assertEquals(emptyList(), query("SELECT table_name FROM information_schema.tables WHERE table_name = 'known_pairs'", old))
        val upgraded = PostgresStore.connect(PostgresTestSupport.storeUrl(old), PostgresTestSupport.PASSWORD)
        assertEquals(1, upgraded.rememberPairs(listOf(pair()), seen))
        val versions = query("SELECT version FROM flyway_schema_history ORDER BY installed_rank", old)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), versions.map { it[0] })
        assertEquals(listOf(listOf("run-old")), query("SELECT run_id FROM results", old))
        assertEquals(listOf(listOf("because")), query("SELECT reason FROM baseline_acceptances", old))
        assertEquals(listOf(listOf("ADR-1", "21")), query("SELECT rule, entity_id FROM known_pairs", old))
    }

    @Test
    fun `a 0 point 21 CLI, which knows V1 to V3 only, keeps working on a store already at V4`() {
        store.rememberPairs(listOf(pair()), seen)
        val older = Files.createTempDirectory("anubis-v3-only")
        try {
            val migrations = File(System.getProperty("repo.root")).resolve("core/src/main/resources/db/migration")
            listOf("V1__create_store.sql", "V2__keep_detail.sql", "V3__baseline_acceptances.sql").forEach {
                Files.copy(migrations.resolve(it).toPath(), older.resolve(it))
            }
            val flyway = Flyway.configure()
                .dataSource(PostgresTestSupport.jdbcUrl(database), PostgresTestSupport.USER, PostgresTestSupport.PASSWORD)
                .locations("filesystem:$older")
                .ignoreMigrationPatterns("*:future")
                .cleanDisabled(true)
                .load()
            assertEquals(0, flyway.migrate().migrationsExecuted)
            flyway.validate()
        } finally {
            older.toFile().deleteRecursively()
        }
    }
}
