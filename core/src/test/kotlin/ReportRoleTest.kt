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
import ch.nokillswit.anubis.store.RunKind
import java.io.File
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
    }

    private fun asReport() = PostgresHistory.connect(url, loginPassword)

    /** Everything the report app reads, as the role. */
    private fun assertReads() {
        val history = asReport()
        assertEquals(2, history.schemaVersion())
        assertEquals(1L, history.runs(0, 10).total)
        val result = assertNotNull(history.run(RunId("run-1"))).results.single()
        assertEquals(1, assertNotNull(history.result(result.id)).thresholds.size)
        assertEquals(listOf(result.id), history.trend(result.id, 5).map { it.resultId })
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
            listOf("baselines", "checks", "findings", "flyway_schema_history", "measurements", "results", "runs", "thresholds"),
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

    @Test
    fun `the file is plain SQL with no password and no database name`() {
        val code = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n")
        assertTrue(Regex("(?i)\\bpassword\\b").find(code) == null, "a password in the code")
        assertTrue(Regex("(?i)\\b(connect|\\\\c|create\\s+database|alter\\s+database)\\b").find(code) == null, "a database named")
        assertTrue(Regex("(?i)\\banubis_admin\\b|store_[0-9a-f]{32}").find(sql) == null)
        assertTrue("NOLOGIN" in code && "'anubis_report'" in code)
    }
}
