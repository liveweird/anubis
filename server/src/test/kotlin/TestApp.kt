package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.engine.PackCatalogue
import ch.nokillswit.anubis.store.History
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.routing.Route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import java.nio.file.Path

/**
 * Shared config of every test HTTP client: JSON and problem+json negotiation, and the [OpenApiConformance] plugin, which validates
 * each `/api/` interaction against the OpenAPI spec.
 */
fun HttpClientConfig<*>.testClientDefaults() {
    install(ContentNegotiation) {
        json()
        json(contentType = ContentType.parse("application/problem+json"))
    }
    install(OpenApiConformance)
}

/** A client that checks every `/api/` answer against the spec. */
fun ApplicationTestBuilder.jsonClient(): HttpClient = createClient { testClientDefaults() }

/** The app over [history] and [signIn], plus [extra] routes (open probes for what the real routes cannot yet provoke). */
fun ApplicationTestBuilder.appOver(
    history: History = UnreadHistory,
    signIn: SignIn = TestSignIn().signIn,
    webStaticDir: Path? = null,
    catalogue: PackCatalogue = PackCatalogue.builtIn(),
    extra: Route.() -> Unit = {},
) {
    application {
        app(history, signIn, webStaticDir = webStaticDir, catalogue = catalogue)
        routing(extra)
    }
}

/** A client that signs in as the test account first and sends the access token with every request. The app must be set up already. */
suspend fun ApplicationTestBuilder.signedInClient(): HttpClient {
    val pair = jsonClient().post("/api/v1/login") {
        contentType(ContentType.Application.Json)
        setBody(LoginRequest(TEST_EMAIL, TEST_PASSWORD))
    }.body<LoginResponse>()
    return createClient {
        testClientDefaults()
        defaultRequest { header(HttpHeaders.Authorization, "Bearer ${pair.token}") }
    }
}
