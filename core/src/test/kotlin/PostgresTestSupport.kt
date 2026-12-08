package ch.nokillswit.anubis

import ch.nokillswit.anubis.store.StoreUrl
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties
import java.util.UUID

/**
 * A throwaway Postgres for the store's tests (Hammurabi's `PostgresTestSupport`, ported): ONE container per test JVM, started on
 * first use and stopped at exit, never the real store on :5441 (`.claude/docs/testing.md`). Each test class makes a scratch
 * database of its own ([newDatabase]) and the store migrates it on its first call, as it does in production.
 */
object PostgresTestSupport {
    /** Tag + digest: must equal `ops/postgres/compose.yaml`'s image (pinned by `StoreImagePinTest`). */
    const val IMAGE = "postgres:18.7-alpine@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71"

    /** The database user the store always connects as. */
    const val USER = "anubis"
    const val PASSWORD = "store-test-password"

    private const val JDBC_CONNECT_TIMEOUT_S = 30
    private const val JDBC_SOCKET_TIMEOUT_S = 60

    private val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres")).apply {
            withDatabaseName("anubis_admin")
            withUsername(USER)
            withPassword(PASSWORD)
            start()
            Runtime.getRuntime().addShutdownHook(Thread { stop() })
        }
    }

    /**
     * Every test-side raw JDBC connection comes from here, never from a bare `DriverManager.getConnection`: pgjdbc's defaults are
     * "wait forever" to connect, to log in and on every read, and a call blocked in a socket read cannot be cancelled.
     */
    fun connect(database: String? = null, password: String = PASSWORD, user: String = USER): Connection = DriverManager.getConnection(
        "jdbc:postgresql://${container.host}:${container.firstMappedPort}/${database ?: container.databaseName}",
        Properties().apply {
            setProperty("user", user)
            setProperty("password", password)
            setProperty("connectTimeout", JDBC_CONNECT_TIMEOUT_S.toString())
            setProperty("loginTimeout", JDBC_CONNECT_TIMEOUT_S.toString())
            setProperty("socketTimeout", JDBC_SOCKET_TIMEOUT_S.toString())
        },
    )

    /** A new, empty database of the container; its name is a valid store database name. */
    fun newDatabase(): String {
        val name = "store_" + UUID.randomUUID().toString().replace("-", "")
        connect().use { it.createStatement().use { statement -> statement.execute("CREATE DATABASE $name") } }
        return name
    }

    /** The JDBC URL of [database] on the container (no credentials), for a test that migrates by hand. */
    fun jdbcUrl(database: String): String = "jdbc:postgresql://${container.host}:${container.firstMappedPort}/$database"

    /** The store URL of [database] on the container, in the form the store accepts. */
    fun storeUrl(database: String): StoreUrl = StoreUrl.parse("jdbc:postgresql://${container.host}:${container.firstMappedPort}/$database")
}
