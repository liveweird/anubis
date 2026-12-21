package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.engine.PackCatalogue
import ch.nokillswit.anubis.store.History
import ch.nokillswit.anubis.store.StoreException
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLDecodeException
import io.ktor.http.content.CachingOptions
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.plugins.bodylimit.RequestBodyLimit
import io.ktor.server.plugins.cachingheaders.CachingHeaders
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import java.nio.file.Path
import java.time.Clock

/**
 * The ceiling of every request body: a memory backstop, not a business rule. The API takes no body but the sign-in's few short
 * fields, so 16 KiB is far above any honest one and far below what lets a few callers pin real heap, since a body is buffered before
 * it decodes. Exceeding it answers 413 as a problem body.
 */
const val MAX_REQUEST_BODY_BYTES: Long = 16L * 1024

/** The body of `GET /api/v1/health`: `ok` while the process answers. */
@Serializable
data class HealthResponse(val status: String)

/**
 * What the routes read besides the store: the [catalogue], the packs this release ships (from the jar, no store: the catalogue pages
 * need the store only for "adopted by"), and the [clock] the runner's health is judged against (a test pins it).
 */
class ReportSources(val catalogue: PackCatalogue = PackCatalogue.builtIn(), val clock: Clock = Clock.systemUTC())

/**
 * The report app: the plugins every answer goes through, then the routes. [history] is the store's read side; every read goes
 * through a [HistoryReads] over it (on the IO dispatcher, at most [MAX_CONCURRENT_READS] at once). The other things the routes read
 * are the [sources].
 * [signIn] is the one account and its sessions: every route but the probes and the sign-in itself is behind it. With [webStaticDir]
 * the built web app is served beside the API ([Spa]); without it there is no web app (local development uses Vite's server).
 * With [httpsOnly] the plain connector answers the liveness probe alone ([PlainConnectorGuard]).
 */
fun Application.app(
    history: History,
    signIn: SignIn,
    webStaticDir: Path?,
    httpsOnly: Boolean = false,
    sources: ReportSources = ReportSources(),
) {
    val reads = HistoryReads(history)
    install(RequestBodyLimit) {
        bodyLimit { MAX_REQUEST_BODY_BYTES }
    }
    installCaching()
    // DefaultHeaders' own `Server: Ktor/<version>` would tell every client the framework and its exact version.
    install(DefaultHeaders) {
        header(HttpHeaders.Server, "anubis")
    }
    install(SecurityHeaders)
    if (httpsOnly) install(PlainConnectorGuard)
    install(CrossSiteGuard)
    install(ContentNegotiation) {
        json()
    }
    installSignIn(signIn)
    install(StatusPages) {
        // Routing's rejections are bodiless: give them the problem body every other error carries.
        status(HttpStatusCode.NotFound) { call, status -> call.respondProblem(status, "Resource not found") }
        status(HttpStatusCode.MethodNotAllowed) { call, status -> call.respondProblem(status, "Method not allowed for this resource") }
        signInProblems(RateLimitLog())
        // RequestBodyLimit rejects an oversized body with this exception.
        exception<PayloadTooLargeException> { call, _ -> call.respondTooLarge() }
        // A percent-escape that does not decode is the sender's malformed input, never a server fault: a fixed sentence, no echo of
        // the input (the exception's message embeds the raw text).
        exception<URLDecodeException> { call, _ ->
            call.respondProblem(HttpStatusCode.BadRequest, "Request contains a malformed percent-encoding")
        }
        // Ktor wraps every body or parameter that does not decode in this exception, with its own text (a class name, the Ktor
        // version's wording): replaced with fixed vocabulary, for the client's sake and the log's. The body limit's may be inside it.
        exception<BadRequestException> { call, cause ->
            if (cause.tooLarge() != null) {
                call.respondTooLarge()
            } else {
                call.respondProblem(HttpStatusCode.BadRequest, "Request is malformed or does not match the expected schema")
            }
        }
        // A parameter the routes refuse: its message is fixed wording (Paging.kt), never the input.
        exception<BadInput> { call, cause -> call.respondProblem(HttpStatusCode.BadRequest, cause.message) }
        // The store did not answer: its own message names its address and the driver's words, so neither reaches the caller or the log.
        // A store whose schema is older than the app reads is told apart (the web app says to update, not to try again).
        exception<StoreException> { call, _ ->
            call.application.log.warn("A read of the store failed: ${call.request.httpMethod.value} ${call.request.path()}")
            call.respondUnavailable(if (schemaIsOlder(reads)) SCHEMA_OLDER_DETAIL else "The store cannot answer")
        }
        exception<Throwable> { call, cause ->
            val request = "${call.request.httpMethod.value} ${call.request.path()}"
            call.application.log.error("Unhandled exception while processing $request", cause)
            call.respondProblem(HttpStatusCode.InternalServerError, "An unexpected error occurred")
        }
    }
    routing {
        healthRoutes()
        readyRoutes(reads)
        signInRoutes(signIn)
        protectedRoutes {
            signOutRoute(signIn)
            runRoutes(reads)
            overviewRoutes(reads)
            packRoutes(reads, sources.catalogue)
            runnerRoutes(reads, sources.clock)
        }
        // Last: the declared routes out-rank the web app's catch-all.
        webStaticDir?.let { Spa.mount(this, it) }
    }
}

/** The caching rule of every answer: the API's JSON is never cached, the web app's files have the rules of [Spa.caching]. */
private fun Application.installCaching() {
    install(CachingHeaders) {
        options { call, content ->
            val type = content.contentType?.withoutParameters()
            when (type) {
                // Every JSON answer is the API's (the web app is HTML, scripts and styles) and carries a signed-in caller's data:
                // `no-store` keeps it out of browser and proxy caches, problem bodies included.
                ContentType.Application.Json, ContentType.Application.ProblemJson -> CachingOptions(CacheControl.NoStore(null))
                else -> Spa.caching(call, type)
            }
        }
    }
}

/**
 * Everything that is not open to anyone goes inside this one block, which the bearer provider wraps in one place: a route added
 * outside it is served to anyone (`AnonymousAccessTest` sweeps the spec for that).
 */
fun Route.protectedRoutes(routes: Route.() -> Unit) = authenticate(BEARER_AUTH) { routes() }

/** The public liveness probe: it proves the process answers and touches nothing else (no store), so it needs no sign-in. */
fun Route.healthRoutes() {
    get("/api/v1/health") { call.respond(HealthResponse("ok")) }
}
