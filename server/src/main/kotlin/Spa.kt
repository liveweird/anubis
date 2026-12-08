package ch.nokillswit.anubis.server

import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.CachingOptions
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.http.content.singlePageApplication
import io.ktor.server.request.path
import io.ktor.server.routing.Route
import io.ktor.server.routing.route
import io.ktor.util.AttributeKey
import java.nio.file.Files
import java.nio.file.Path

/** The built web app (`web/dist`), served from `WEB_STATIC_DIR` beside the API when that is set. */
internal object Spa {
    /** The one file every path the app owns falls back to; the router in the browser takes it from there. */
    private const val INDEX = "index.html"

    /** Vite writes every content-hashed file (scripts, styles, fonts) here; a hash that changes is a new URL. */
    private const val ASSETS = "/assets/"

    private const val YEAR_SECONDS = 365L * 24 * 60 * 60

    /** Set on a call the web app answers, so that [caching] judges only those (the API's own answers have a rule of their own). */
    private val SERVED = AttributeKey<Unit>("SpaServed")

    /** A file whose name changes with its content may be kept for good: `immutable` tells a browser not to revalidate on a reload. */
    private object Immutable : CacheControl(Visibility.Public) {
        override fun toString(): String = "public, max-age=$YEAR_SECONDS, immutable"
    }

    /** The web app is in [dir], or the start is refused (naming the variable, never the path). */
    fun require(dir: Path) {
        if (!Files.isRegularFile(dir.resolve(INDEX))) throw ConfigException("invalid ${AppConfig.WEB_STATIC_DIR}: no $INDEX in it")
    }

    /** Marks the calls the web app answers (installed on its route only), so that [caching] judges nothing else. */
    private val Served = createRouteScopedPlugin("SpaServed") {
        onCall { call -> call.attributes.put(SERVED, Unit) }
    }

    /**
     * Mounts the web app: every GET the API does not answer is a file of [dir] or, for the browser's router, `index.html`. The
     * `/api` namespace belongs to the API alone: an unknown path under it, `/api` itself included, is a 404 problem and never the
     * web app. Declared routes out-rank both the guard's tail and the catch-all, so mount this last (and with it on, a wrong method
     * on a declared `/api` path answers 404, not 405).
     */
    fun mount(parent: Route, dir: Path) {
        parent.route("/api") {
            handle { call.respondProblem(HttpStatusCode.NotFound, "Resource not found") }
            route("{...}") {
                handle { call.respondProblem(HttpStatusCode.NotFound, "Resource not found") }
            }
        }
        parent.route("/") {
            install(Served)
            singlePageApplication {
                filesPath = dir.toString()
                defaultPage = INDEX
            }
        }
    }

    /**
     * The cache rule of what the web app serves, or null for an answer that is not its: hashed assets for a year, immutable, and
     * everything else (the page, the un-hashed `color-scheme.js` and icon) `no-cache`, so a deploy's new asset names are picked up.
     */
    fun caching(call: ApplicationCall, type: ContentType?): CachingOptions? = when {
        !call.attributes.contains(SERVED) -> null
        type == ContentType.Text.Html -> CachingOptions(CacheControl.NoCache(null))
        call.request.path().startsWith(ASSETS) -> CachingOptions(Immutable)
        else -> CachingOptions(CacheControl.NoCache(null))
    }
}
