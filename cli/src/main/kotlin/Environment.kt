package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.github.GitHubToken
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.github.MemoGitHub
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.registry.KtorMavenCentral
import ch.nokillswit.anubis.registry.KtorNpmRegistry
import ch.nokillswit.anubis.registry.RequestBudget
import ch.nokillswit.anubis.secrets.SecretFile
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.toadie.EvidenceLinks
import ch.nokillswit.anubis.toadie.KtorToadie
import ch.nokillswit.anubis.toadie.ReportUrl
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.workspace.GitWorkspace
import ch.nokillswit.anubis.workspace.Workspace
import java.nio.file.Path
import java.time.Clock
import java.time.Instant

/**
 * The two stacks a run talks to, each built by a command only when it needs one: [toadie] at a base URL with the `report` key
 * in a file (`--due`), and [store] at a URL with the password in a file, or null when there is no password file (M3-1). With
 * them goes [reportUrl], how a `--due` run learns where the report app is (M3-2b): the links built from the URL file, null when
 * there is no file (links are off), an [IllegalArgumentException] when the file is wrong.
 */
class Stacks(
    val toadie: (url: String, keyFile: Path) -> Toadie,
    val store: (url: StoreUrl, passwordFile: Path) -> Store? = { _, _ -> null },
    val reportUrl: (file: Path) -> EvidenceLinks? = { null },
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

        /** Where the store's password is kept (`scripts/store.sh up` makes it, `0600`); without the file nothing is kept. */
        val DEFAULT_STORE_PASSWORD_FILE: Path = Path.of(System.getProperty("user.home"), ".config", "anubis", "store.password")

        /** Where the report app's URL is kept, one line (`scripts/app.sh evidence on` makes it); without the file no row has a link. */
        val DEFAULT_REPORT_URL_FILE: Path = Path.of(System.getProperty("user.home"), ".config", "anubis", "report.url")

        /** Where fetched repos are kept (`scripts/schedule.sh` reserves it and its `uninstall` leaves it alone). */
        val DEFAULT_WORKSPACE: Path = Path.of(System.getProperty("user.home"), ".local", "share", "anubis", "workspace")

        /**
         * The real one: the built-in catalog over the GitHub API (each question asked once per process) and the two public
         * registries (one request budget between them), the default check time-out, the system clock, random run ids.
         */
        fun production(gitHubTokenFile: Path = DEFAULT_GITHUB_TOKEN_FILE): Environment {
            val clock = Clock.systemUTC()
            return Environment(
                catalog = { notes ->
                    val token = GitHubToken.read(gitHubTokenFile)
                    if (token == null) notes += "no GitHub token at $gitHubTokenFile: the API is called anonymously, 60 requests an hour"
                    val budget = RequestBudget()
                    // One memo for the process, so one for the run: buildtime.v0 and buildtime.v1 ask GitHub the same questions.
                    val github = MemoGitHub(KtorGitHub.connect(token))
                    Catalog.builtIn(github, KtorMavenCentral.connect(budget), KtorNpmRegistry.connect(budget), clock)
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
                    store = { url, file -> SecretFile.read(file, "store password")?.let { PostgresStore.connect(url, it) } },
                    reportUrl = ReportUrl::read,
                ),
                workspace = { GitWorkspace(DEFAULT_WORKSPACE, Git.hermetic(), clock) },
            )
        }
    }
}
