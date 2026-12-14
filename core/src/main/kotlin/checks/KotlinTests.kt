package ch.nokillswit.anubis.checks

/**
 * The tests a Kotlin test file declares, and whether it names a test harness (DESIGN.md M2-5c), both read from its code alone
 * ([KotlinLexing.code]: a mention in a comment, a string, a raw string or a backtick name is none).
 *
 * Known errors, accepted: only the first name of a bracket list is read (`@[Inject Test]` is missed, as [KotlinSuppressions]
 * misses it); a label named like the annotation counts (`return@Test`); a test that an `@Ignore` turns off counts, and a
 * parameterised one counts once; a spec that declares tests without an annotation (kotest) declares none. A harness is a name in
 * the code, so a file that only names a type of one (`java.sql.SQLException` in a test of an error mapping) is read as using
 * it, a package that ends in a harness's name is read as the harness, and a harness reached through a helper of another file is
 * not seen.
 */
internal object KotlinTests {
    /** The annotations that declare a test: `@Test` of JUnit 4, JUnit 5 and kotlin.test, and JUnit 5's four other ones. */
    private val ANNOTATIONS = setOf("Test", "ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate")

    /**
     * What a test file names when its tests run against more than the code under test, as package prefixes (and one class): Ktor's
     * in-process test host and its server engines, Testcontainers, a database driver or library (JDBC, R2DBC, Exposed, Flyway, the
     * Postgres driver, Hikari), a stub HTTP server (WireMock, OkHttp's MockWebServer, the JDK's `HttpServer`), a server socket, the
     * JDK's HTTP client, and Kafka. Read from the family's nine repos on 2026-12-13; provisional (DESIGN.md Q18).
     */
    val HARNESSES = listOf(
        "io.ktor.server.testing.", "io.ktor.server.engine.", "io.ktor.server.netty.", "io.ktor.server.cio.",
        "org.testcontainers.",
        "java.sql.", "javax.sql.", "io.r2dbc.", "org.jetbrains.exposed.", "org.flywaydb.", "org.postgresql.", "com.zaxxer.hikari.",
        "com.github.tomakehurst.wiremock.", "org.wiremock.", "okhttp3.mockwebserver.", "com.sun.net.httpserver.",
        "java.net.ServerSocket", "java.net.http.",
        "org.apache.kafka.",
    )

    /**
     * The tests [code] declares: one for every annotation whose last name segment is one of [ANNOTATIONS]. One pass over the code
     * text: the lexer keeps an annotation's `@` and name in it and records only the suppressions ([KotlinLexing.annotations]), so
     * the names are read here by the lexer's own rule ([KotlinTokens.annotationNameEnd]).
     */
    fun count(code: String): Int {
        var found = 0
        var at = code.indexOf('@')
        while (at >= 0) {
            val end = KotlinTokens.annotationNameEnd(code, at + 1)
            if (KotlinTokens.simpleName(code, at + 1, end) in ANNOTATIONS) found++
            at = code.indexOf('@', end)
        }
        return found
    }

    /** Whether [code] names one of [HARNESSES], in an import or written out in full. */
    fun namesHarness(code: String): Boolean = HARNESSES.any { it in code }
}
