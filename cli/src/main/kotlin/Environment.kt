package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Clients
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.github.GitHubArtifacts
import ch.nokillswit.anubis.github.GitHubToken
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.github.MemoGitHub
import ch.nokillswit.anubis.github.MemoGitHubArtifacts
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.registry.KtorDockerHub
import ch.nokillswit.anubis.registry.KtorMavenCentral
import ch.nokillswit.anubis.registry.KtorNpmRegistry
import ch.nokillswit.anubis.registry.RequestBudget
import ch.nokillswit.anubis.secrets.SecretFile
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.toadie.KtorToadie
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.workspace.GitWorkspace
import ch.nokillswit.anubis.workspace.Workspace
import java.nio.file.Path
import java.time.Clock
import java.time.Instant

/**
 * The two stacks a run talks to, each built by a command only when it needs one: [toadie] at a base URL with the `report` key
 * in a file (`--due`), and [store] at a URL (M3-1; its password is the family's committed local one). With
 * them goes [places], where a run finds all of it when no flag says (the built-in ones, or what the `ANUBIS_*` variables name),
 * read on first use and only by a command that needs one: [IllegalArgumentException] when the environment is wrong.
 */
class Stacks(
    val toadie: (url: String, keyFile: Path) -> Toadie,
    val store: (url: StoreUrl) -> Store,
    val places: () -> Places = { Places.DEFAULT },
)

/**
 * What a command runs with; tests replace the catalog, the clock and the run ids. The catalog is built on first use, so
 * `--help` and `--version` never read the token file or start an HTTP client.
 */
class Environment(
    catalog: (notes: MutableList<String>) -> Catalog,
    val runtime: CheckRuntime,
    val clock: Clock,
    val newRunId: (Instant) -> RunId,
    /** Toadie and the history store, each built only by a run that needs it. */
    val stacks: Stacks,
    /** Where a repo's files come from (M2-1); asked for by a command that reads a repo, and only opened when a pack needs it. */
    val workspace: () -> Workspace,
) {
    constructor(
        catalog: Catalog,
        runtime: CheckRuntime,
        clock: Clock,
        newRunId: (Instant) -> RunId,
        stacks: Stacks,
        workspace: () -> Workspace,
    ) : this({ catalog }, runtime, clock, newRunId, stacks, workspace)

    /** What building the catalog had to say (an anonymous GitHub client); a command prints these on stderr. */
    val notes = mutableListOf<String>()

    val catalog: Catalog by lazy { catalog(notes) }

    /** The assessor of a run in this environment, reading repos through its workspace. */
    fun assessor(version: String) = Assessor(runtime, version, clock, workspace(), newRunId)

    companion object {
        /** Where the read-only GitHub token is kept (DESIGN.md §12, "GitHub token"); without the file the API is called anonymously. */
        val DEFAULT_GITHUB_TOKEN_FILE: Path = Path.of(System.getProperty("user.home"), ".config", "anubis", "github.token")

        /** Where the Toadie `report` key is kept (DESIGN.md M1-2: written there, `0600`, when the key was minted). */
        val DEFAULT_TOADIE_KEY_FILE: Path = Path.of(System.getProperty("user.home"), ".config", "anubis", "toadie-report.key")

        /** Where fetched repos are kept when `ANUBIS_WORKSPACE` does not say. */
        val DEFAULT_WORKSPACE: Path = Path.of(System.getProperty("user.home"), ".local", "share", "anubis", "workspace")

        /**
         * The real one: the built-in catalog over the GitHub API (each question asked once per process) and three public
         * registries (Maven Central and the npm registry share one request budget; Docker Hub has a budget of its own, 300 a run),
         * the default check time-out, the system clock, random run ids.
         */
        fun production(env: Map<String, String> = System.getenv()): Environment {
            // Read on first use, so `--help`, `--version` and a command that needs no place never see a wrong environment.
            val places by lazy { Places.fromEnv(env) }
            val clock = Clock.systemUTC()
            return Environment(
                catalog = { notes ->
                    val tokenFile = places.gitHubTokenFile
                    val token = GitHubToken.read(tokenFile)
                    if (token == null) notes += "no GitHub token at $tokenFile: the API is called anonymously, 60 requests an hour"
                    val budget = RequestBudget()
                    // One memo for the process, so one for the run: buildtime.v0 and buildtime.v1 ask GitHub the same questions.
                    val connection = KtorGitHub.connect(token)
                    val github = MemoGitHub(connection.github)
                    // Docker Hub has a budget of its own: an incubating check never spends what the released ones may.
                    val images = KtorDockerHub.connect(RequestBudget(KtorDockerHub.MAX_REQUESTS))
                    // The artifacts are the same connection's: one request budget, and a memo of their own.
                    val artifacts = GitHubArtifacts(github, MemoGitHubArtifacts(connection.artifacts))
                    val clients = Clients(github, KtorMavenCentral.connect(budget), KtorNpmRegistry.connect(budget), images, artifacts)
                    Catalog.builtIn(clients, clock)
                },
                runtime = CheckRuntime(CheckRuntime.DEFAULT_TIMEOUT),
                clock = clock,
                newRunId = Assessor::randomRunId,
                stacks = Stacks(
                    toadie = { url, keyFile ->
                        val key = SecretFile.read(keyFile, "Toadie report key")
                            ?: throw IllegalArgumentException("there is no Toadie report key file at $keyFile")
                        KtorToadie.connect(url, key)
                    },
                    // Lazy: building the store connects to nothing, its first call does.
                    store = { url -> PostgresStore.connect(url, PostgresStore.LOCAL_PASSWORD) },
                    places = { places },
                ),
                workspace = { GitWorkspace(places.workspace, Git.hermetic(), clock) },
            )
        }
    }
}
