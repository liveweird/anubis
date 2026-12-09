package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.store.PostgresHistory
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import java.io.File
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `ops/postgres/report-role.sql` on a throwaway database: the role it makes reads every table (the ones that exist when it is
 * applied and the ones a later migration creates), changes nothing, and applying the file again is harmless. The roles of a
 * cluster are shared by its databases, so every test gives the role the same login password.
 */
class ReportRoleTest {
    private val database = PostgresTestSupport.newDatabase()
    private val url = PostgresTestSupport.storeUrl(database)
    private val store = PostgresStore.connect(url, PostgresTestSupport.PASSWORD)
    private val sql = File(System.getProperty("repo.root"), "ops/postgres/report-role.sql").readText()
    private val loginPassword = "report-role-test-password"

    private fun admin(vararg statements: String) = PostgresTestSupport.connect(database).use { connection ->
        connection.createStatement().use { statement -> statements.forEach { statement.execute(it) } }
    }

    // The cluster's roles outlive a test: start each one from a role that cannot log in (an earlier test may have given it a login).
    init {
        admin(
            "DO \$\$ BEGIN IF EXISTS (SELECT FROM pg_roles WHERE rolname = '${PostgresHistory.REPORT_ROLE}') THEN " +
                "ALTER ROLE ${PostgresHistory.REPORT_ROLE} NOLOGIN; END IF; END \$\$",
        )
    }

    private fun applyRole() = admin(sql)

    private fun allowLogin() = admin("ALTER ROLE ${PostgresHistory.REPORT_ROLE} LOGIN PASSWORD '$loginPassword'")

    private fun keepARun() {
        val repo = RepoRef.of("https://github.com/acme/widgets")
        val measured = CheckOutcome(listOf(measurement("count", 5.0)))
        val result = Evaluator.evaluate(
            repo,
            pack("conv.v1", atMost("suppressions", "count", 9.0)),
            listOf(CheckResult(CheckId("suppressions"), measured, 3)),
        )
        val started = Instant.parse("2026-12-07T10:00:00Z")
        store.record(Run(RunId("run-1"), "0.16.0", started, started.plusSeconds(9), listOf(result)), RunKind.DUE)
        store.recordAttempt(RunAttempt(RunKind.DUE, started, started.plusSeconds(9), 0, 1, "run-1", null))
    }

    private fun asReport() = PostgresHistory.connect(url, loginPassword)

    /** Everything the report app reads, as the role. */
    private fun assertReads() {
        val history = asReport()
        assertEquals(6, history.schemaVersion())
        assertEquals(1L, history.runs(0, 10).total)
        assertEquals("run-1", assertNotNull(history.runnerAttempts().due.newest).runId)
        val result = assertNotNull(history.run(RunId("run-1"))).results.single()
        assertEquals(1, assertNotNull(history.result(result.id)).thresholds.size)
        assertEquals(listOf(result.id), history.trend(result.id, 5).map { it.resultId })
        assertEquals(listOf(result.id), history.overview(5).items.map { it.result.id })
        val repo = RepoRef.of(result.repo)
        assertEquals(listOf(result.id), history.pairTrend(repo, result.pack, 0, 5).items.map { it.resultId })
        // The catalogue pages' "adopted by" (M2-9b) reads the known pairs (V4); none is known here.
        assertEquals(emptyMap(), history.adoptions())
        assertReadsUnused("baseline_acceptances")
    }

    /** The app does not read `baseline_acceptances` (V3), but the role's privileges must cover [table] too. */
    private fun assertReadsUnused(table: String) {
        PostgresTestSupport.connect(database, loginPassword, PostgresHistory.REPORT_ROLE).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT count(*) FROM $table").use {
                    assertTrue(it.next())
                    assertEquals(0L, it.getLong(1))
                }
            }
        }
    }

    // The role's session default is read-only, which it may switch off: the privileges must refuse on their own.
    private fun assertRefused(statement: String) {
        PostgresTestSupport.connect(database, loginPassword, PostgresHistory.REPORT_ROLE).use { connection ->
            connection.createStatement().use {
                it.execute("SET default_transaction_read_only = off")
                val refused = assertFailsWith<SQLException>(statement) { it.execute(statement) }
                val why = refused.message.orEmpty()
                assertTrue("permission denied" in why || "must be owner" in why, "$statement: $why")
            }
        }
    }

    @Test
    fun `the role reads what exists when the file is applied and changes nothing`() {
        keepARun()
        applyRole()
        allowLogin()
        assertReads()
        listOf(
            "INSERT INTO runs VALUES ('run-x', 'DUE', '0', 1, 2)",
            "UPDATE results SET score = 0",
            "DELETE FROM baselines",
            "DELETE FROM known_pairs",
            "UPDATE known_pairs SET last_reported_at = 0",
            "INSERT INTO run_attempts (kind, started_at, finished_at, exit_code, results) VALUES ('DUE', 1, 2, 0, 0)",
            "DELETE FROM run_attempts",
            "SELECT nextval('run_attempts_id_seq')",
            "DELETE FROM measurements",
            "TRUNCATE results CASCADE",
            "UPDATE flyway_schema_history SET success = false",
            "CREATE TABLE public.sneaky (id int)",
            "ALTER TABLE runs ADD COLUMN sneaky int",
            "DROP TABLE findings",
            "CREATE TEMP TABLE scratch (id int)",
            "SELECT lo_from_bytea(0, 'x'::bytea)",
            "SELECT nextval('results_id_seq')",
            "SELECT setval('results_id_seq', 1)",
        ).forEach(::assertRefused)
        assertEquals(1L, asReport().runs(0, 10).total)
    }

    @Test
    fun `the role reads the tables a migration creates after the file was applied`() {
        // A fresh database, the file first, then the store migrates it as the owner: default privileges make the tables readable.
        applyRole()
        allowLogin()
        keepARun()
        assertReads()
        assertRefused("INSERT INTO runs VALUES ('run-x', 'DUE', '0', 1, 2)")
    }

    @Test
    fun `applying the file again changes nothing, and does not take the login away`() {
        keepARun()
        applyRole()
        val privileges =
            "SELECT table_name, privilege_type FROM information_schema.role_table_grants " +
                "WHERE grantee = 'anubis_report' ORDER BY 1, 2"
        val canLogin = "SELECT rolname, CAST(rolcanlogin AS text) FROM pg_roles WHERE rolname = 'anubis_report'"
        fun rows(query: String) = PostgresTestSupport.connect(database).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(query).use { rows ->
                    buildList { while (rows.next()) add(listOf(rows.getString(1), rows.getString(2))) }
                }
            }
        }
        val before = rows(privileges)
        assertEquals(
            listOf(
                "baseline_acceptances", "baselines", "checks", "findings", "flyway_schema_history", "known_pairs", "measurements",
                "results", "run_attempts", "runs", "thresholds",
            ),
            before.map { it.first() }.distinct(),
        )
        assertEquals(setOf("SELECT"), before.map { it.last() }.toSet())
        assertEquals(listOf(listOf("anubis_report", "false")), rows(canLogin))

        allowLogin()
        applyRole()
        applyRole()
        assertEquals(before, rows(privileges))
        assertEquals(listOf(listOf("anubis_report", "true")), rows(canLogin))
        assertReads()
    }

    /** The first column of [query]'s rows, read as the owner or, with [asReport], as the report role in a new session. */
    private fun rows(query: String, asReport: Boolean = false): List<String?> {
        val connection = if (asReport) {
            PostgresTestSupport.connect(database, loginPassword, PostgresHistory.REPORT_ROLE)
        } else {
            PostgresTestSupport.connect(database)
        }
        return connection.use { it.createStatement().use { statement -> statement.executeQuery(query).use(::firstColumn) } }
    }

    private fun firstColumn(rows: ResultSet) = buildList { while (rows.next()) add(rows.getString(1)) }

    @Test
    fun `an existing role that was made powerful is brought back, with its login and password kept`() {
        keepARun()
        admin(
            "DO \$\$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'report_role_test_group') THEN " +
                "CREATE ROLE report_role_test_group NOLOGIN; END IF; END \$\$",
            "ALTER ROLE anubis_report LOGIN PASSWORD '$loginPassword' SUPERUSER CREATEDB CREATEROLE REPLICATION BYPASSRLS",
            "GRANT report_role_test_group TO anubis_report",
            "GRANT pg_read_all_data TO anubis_report",
            "GRANT INSERT, UPDATE, DELETE ON runs TO anubis_report",
            "GRANT USAGE ON SEQUENCE results_id_seq TO anubis_report",
            "GRANT CREATE, TEMPORARY ON DATABASE $database TO anubis_report",
        )
        applyRole()
        try {
            val flags = "SELECT CONCAT_WS(',', rolsuper, rolcreatedb, rolcreaterole, rolreplication, rolbypassrls, rolcanlogin) " +
                "FROM pg_roles WHERE rolname = 'anubis_report'"
            assertEquals(listOf("f,f,f,f,f,t"), rows(flags))
            assertEquals(
                emptyList(),
                rows("SELECT roleid::regrole::text FROM pg_auth_members WHERE member = 'anubis_report'::regrole"),
            )
            assertEquals(
                listOf("SELECT"),
                rows("SELECT DISTINCT privilege_type FROM information_schema.role_table_grants WHERE grantee = 'anubis_report'"),
            )
            assertEquals(
                listOf("false", "false"),
                rows(
                    "SELECT has_database_privilege('anubis_report', '$database', 'CREATE')::text " +
                        "UNION ALL SELECT has_database_privilege('anubis_report', '$database', 'TEMPORARY')::text",
                ),
            )
            assertReads()
            listOf(
                "INSERT INTO runs VALUES ('run-x', 'DUE', '0', 1, 2)",
                "DELETE FROM runs",
                "SELECT nextval('results_id_seq')",
                "CREATE TEMP TABLE scratch (id int)",
                "CREATE ROLE sneaky",
                "CREATE DATABASE sneaky",
            ).forEach(::assertRefused)
            assertEquals("on", rows("SHOW default_transaction_read_only", asReport = true).single())
        } finally {
            admin("DROP ROLE IF EXISTS report_role_test_group")
        }
    }

    private fun databaseSettings() = rows(
        "SELECT setconfig::text FROM pg_db_role_setting WHERE setrole = 'anubis_report'::regrole ORDER BY setdatabase, 1",
    )

    @Test
    fun `the role connects to the store's database and to no other of the cluster`() {
        val sibling = PostgresTestSupport.newDatabase()
        applyRole()
        allowLogin()

        PostgresTestSupport.connect(database, loginPassword, PostgresHistory.REPORT_ROLE).close()
        listOf("postgres", "template1", sibling).forEach { other ->
            val refused = assertFailsWith<SQLException>(other) {
                PostgresTestSupport.connect(other, loginPassword, PostgresHistory.REPORT_ROLE).close()
            }
            assertTrue("permission denied for database" in refused.message.orEmpty(), "$other: ${refused.message}")
        }
        // A stray grant on another database is withdrawn by applying the file again.
        admin("GRANT CONNECT ON DATABASE $sibling TO ${PostgresHistory.REPORT_ROLE}")
        applyRole()
        assertFailsWith<SQLException> { PostgresTestSupport.connect(sibling, loginPassword, PostgresHistory.REPORT_ROLE).close() }
        // The owner is not affected, and the store still works.
        PostgresTestSupport.connect("postgres").close()
        keepARun()
        assertReads()
    }

    @Test
    fun `a setting the role carries, cluster-wide or for one database, is reset by applying the file`() {
        applyRole()
        admin(
            "ALTER ROLE anubis_report SET search_path = 'pg_temp'",
            "ALTER ROLE anubis_report SET statement_timeout = '1ms'",
            "ALTER ROLE anubis_report IN DATABASE $database SET default_transaction_read_only = off",
            "ALTER ROLE anubis_report IN DATABASE $database SET work_mem = '1GB'",
            "ALTER ROLE anubis_report IN DATABASE postgres SET temp_file_limit = -1",
            "ALTER ROLE anubis_report IN DATABASE template1 SET lock_timeout = '1ms'",
        )
        assertEquals(4, databaseSettings().size, "the role-wide row and three database rows")

        applyRole()

        assertEquals(listOf("{default_transaction_read_only=on}"), databaseSettings())
        allowLogin()
        assertEquals("on", rows("SHOW default_transaction_read_only", asReport = true).single())
        assertEquals("0", rows("SHOW statement_timeout", asReport = true).single())
        assertEquals("\"\$user\", public", rows("SHOW search_path", asReport = true).single())
    }

    @Test
    fun `the role takes no advisory lock, and the owner still does`() {
        keepARun()
        applyRole()
        allowLogin()

        listOf(
            "SELECT pg_advisory_lock(1)",
            "SELECT pg_advisory_lock(1, 2)",
            "SELECT pg_try_advisory_lock(1)",
            "SELECT pg_try_advisory_lock(1, 2)",
            "SELECT pg_advisory_lock_shared(1)",
            "SELECT pg_try_advisory_lock_shared(1, 2)",
            "SELECT pg_advisory_xact_lock(1)",
            "SELECT pg_advisory_xact_lock(1, 2)",
            "SELECT pg_try_advisory_xact_lock(1)",
            "SELECT pg_advisory_xact_lock_shared(1)",
            "SELECT pg_try_advisory_xact_lock_shared(1, 2)",
        ).forEach(::assertRefused)
        // Every lock function of the catalog is covered, whichever signature this server has.
        assertEquals(
            listOf("0"),
            rows(
                "SELECT count(*)::text FROM pg_proc WHERE pronamespace = 'pg_catalog'::regnamespace " +
                    "AND proname ~ '^pg_(try_)?advisory_(xact_)?lock(_shared)?$' AND has_function_privilege('public', oid, 'EXECUTE')",
            ),
        )
        // The owner keeps the keep lock (the store's record, which ran after the file, took it).
        assertEquals(listOf("true"), rows("SELECT pg_try_advisory_lock(42)::text"))
        assertReads()
    }

    @Test
    fun `the role holds at most eight connections`() {
        applyRole()
        allowLogin()
        val limit = "SELECT rolconnlimit::text FROM pg_roles WHERE rolname = 'anubis_report'"
        assertEquals(listOf("8"), rows(limit))

        val open = mutableListOf<Connection>()
        try {
            repeat(8) { open += PostgresTestSupport.connect(database, loginPassword, PostgresHistory.REPORT_ROLE) }
            val ninth = assertFailsWith<SQLException> {
                PostgresTestSupport.connect(database, loginPassword, PostgresHistory.REPORT_ROLE).close()
            }
            assertTrue("too many connections for role" in ninth.message.orEmpty(), ninth.message)
        } finally {
            open.forEach { it.close() }
        }

        admin("ALTER ROLE anubis_report CONNECTION LIMIT -1")
        applyRole()
        assertEquals(listOf("8"), rows(limit))
    }

    @Test
    fun `the file is plain SQL with no password and no database name`() {
        val code = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n")
        assertTrue(Regex("(?i)\\bpassword\\b").find(code) == null, "a password in the code")
        assertTrue(Regex("(?i)(\\\\c\\b|\\bcreate\\s+database\\b|\\balter\\s+database\\b)").find(code) == null, "a database named")
        // A database is only ever named by `%I` (a name read from the catalog) or `current_database()`, never by a literal.
        assertTrue(Regex("(?i)\\bON\\s+DATABASE\\s+(?!%I)\\S+").find(code) == null, "a literal database name")
        assertTrue(Regex("(?i)\\banubis_admin\\b|store_[0-9a-f]{32}").find(sql) == null)
        assertTrue("NOLOGIN" in code && "'anubis_report'" in code)
    }
}
