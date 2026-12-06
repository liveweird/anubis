package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.github.GitHubToken
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.model.RunId
import java.nio.file.Path
import java.time.Clock
import java.time.Instant

/**
 * What a command runs with; tests replace the catalog, the clock and the run ids. The catalog is built on first use, so
 * `--help` and `--version` never read the token file or start an HTTP client.
 */
class Environment(
    catalog: (notes: MutableList<String>) -> Catalog,
    val runtime: CheckRuntime,
    val clock: Clock,
    val newRunId: (Instant) -> RunId,
) {
    constructor(catalog: Catalog, runtime: CheckRuntime, clock: Clock, newRunId: (Instant) -> RunId) :
        this({ catalog }, runtime, clock, newRunId)

    /** What building the catalog had to say (an anonymous GitHub client); a command prints these on stderr. */
    val notes = mutableListOf<String>()

    val catalog: Catalog by lazy { catalog(notes) }

    companion object {
        /** Where the read-only GitHub token is kept (DESIGN.md §12, "GitHub token"); without the file the API is called anonymously. */
        val DEFAULT_GITHUB_TOKEN_FILE: Path = Path.of(System.getProperty("user.home"), ".config", "anubis", "github.token")

        /** The real one: the built-in catalog over the GitHub API, the default check time-out, the system clock, random run ids. */
        fun production(gitHubTokenFile: Path = DEFAULT_GITHUB_TOKEN_FILE) = Environment(
            catalog = { notes ->
                val token = GitHubToken.read(gitHubTokenFile)
                if (token == null) notes += "no GitHub token at $gitHubTokenFile: the API is called anonymously, 60 requests an hour"
                Catalog.builtIn(KtorGitHub.connect(token))
            },
            runtime = CheckRuntime(CheckRuntime.DEFAULT_TIMEOUT),
            clock = Clock.systemUTC(),
            newRunId = Assessor::randomRunId,
        )
    }
}
