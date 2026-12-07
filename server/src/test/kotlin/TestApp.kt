package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.History
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.routing.Route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder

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

/** The app over [history], plus [extra] routes (probes for what the real routes cannot yet provoke). */
fun ApplicationTestBuilder.appOver(history: History = UnreadHistory, extra: Route.() -> Unit = {}) {
    application {
        app(history)
        routing(extra)
    }
}
