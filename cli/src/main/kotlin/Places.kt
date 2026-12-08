package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.toadie.ToadieUrl
import java.nio.file.Path

/**
 * Where a run finds what it talks to and reads (DESIGN.md §11): the Toadie to report to and the file of its `report` key, the
 * history store, the report app's URL for the evidence links (none: off), the GitHub token's file and the workspace of fetched
 * repos. A flag wins over the environment, the environment over the built-in place ([DEFAULT]); an unset or blank variable keeps
 * the built-in one. The runner in its container is told its places this way ([fromEnv], the `ANUBIS_*` variables), so nothing of
 * Anubis has to be on the host. [fromEnv] validates every variable that is set, **also one a flag overrides**: a run reads the places
 * as a whole (the catalog needs the token file's), so a wrong `ANUBIS_*` variable is refused whatever the flags say.
 *
 * The two URLs may name one single-label host on a compose network (`http://toadie-app:8081`, `anubis-store`): only the
 * environment can, never a flag (`ToadieUrl.onComposeNetwork`, `StoreUrl.onComposeNetwork`). The report URL is kept as given: the
 * run that uses it checks it, so a wrong one costs the links and never the report.
 */
data class Places(
    val toadieUrl: String,
    val toadieKeyFile: Path,
    val storeUrl: StoreUrl,
    val reportUrl: String?,
    val gitHubTokenFile: Path,
    val workspace: Path,
) {
    companion object {
        const val TOADIE_URL = "ANUBIS_TOADIE_URL"
        const val TOADIE_KEY_FILE = "ANUBIS_TOADIE_KEY_FILE"
        const val STORE_URL = "ANUBIS_STORE_URL"
        const val REPORT_URL = "ANUBIS_REPORT_URL"
        const val GITHUB_TOKEN_FILE = "ANUBIS_GITHUB_TOKEN_FILE"
        const val WORKSPACE = "ANUBIS_WORKSPACE"

        /** Every variable [fromEnv] reads. */
        val VARIABLES: Set<String> = setOf(TOADIE_URL, TOADIE_KEY_FILE, STORE_URL, REPORT_URL, GITHUB_TOKEN_FILE, WORKSPACE)

        /** The built-in places: Toadie on this machine, the store on `127.0.0.1:5441`, no report URL (links off), files under HOME. */
        val DEFAULT = Places(
            toadieUrl = RunCommand.DEFAULT_TOADIE_URL,
            toadieKeyFile = Environment.DEFAULT_TOADIE_KEY_FILE,
            storeUrl = StoreUrl.DEFAULT,
            reportUrl = null,
            gitHubTokenFile = Environment.DEFAULT_GITHUB_TOKEN_FILE,
            workspace = Environment.DEFAULT_WORKSPACE,
        )

        /**
         * The places [env] names, the built-in one for each variable that is unset or blank. Everything wrong is refused at once
         * with an [IllegalArgumentException] that names the variables and never a value (a mistyped credential must not reach a log).
         */
        fun fromEnv(env: Map<String, String>): Places {
            val problems = mutableListOf<String>()
            fun text(name: String): String? {
                val trimmed = env[name]?.trim()
                return if (trimmed.isNullOrEmpty()) null else trimmed
            }

            fun <T> value(name: String, default: T, parse: (String) -> T): T {
                val raw = text(name) ?: return default
                return try {
                    parse(raw)
                } catch (_: IllegalArgumentException) {
                    problems += "invalid $name"
                    default
                }
            }

            fun file(name: String, default: Path): Path = value(name, default) { raw ->
                // InvalidPathException is an IllegalArgumentException.
                Path.of(raw).also { require(it.isAbsolute) }
            }

            val places = Places(
                toadieUrl = value(TOADIE_URL, DEFAULT.toadieUrl, ToadieUrl::onComposeNetwork),
                toadieKeyFile = file(TOADIE_KEY_FILE, DEFAULT.toadieKeyFile),
                storeUrl = value(STORE_URL, DEFAULT.storeUrl, StoreUrl::onComposeNetwork),
                reportUrl = env[REPORT_URL]?.takeIf { it.isNotBlank() },
                gitHubTokenFile = file(GITHUB_TOKEN_FILE, DEFAULT.gitHubTokenFile),
                workspace = file(WORKSPACE, DEFAULT.workspace),
            )
            require(problems.isEmpty()) { "invalid configuration: " + problems.joinToString("; ") }
            return places
        }
    }
}
