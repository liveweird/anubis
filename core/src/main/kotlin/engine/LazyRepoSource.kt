package ch.nokillswit.anubis.engine

import ch.nokillswit.anubis.facts.FactDetector
import ch.nokillswit.anubis.model.Limits
import ch.nokillswit.anubis.model.RepoFacts
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoSource
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.workspace.Workspace

/**
 * One repo's tree and facts for the length of a run (DESIGN.md M2-1): the workspace is opened on the first use and the facts
 * are detected on the first use, each once, whoever asks and however many checks ask at once. A failure is kept and thrown
 * again to every later caller: a repo that could not be read is not read again within the run.
 */
class LazyRepoSource(private val workspace: Workspace, private val repo: RepoRef, private val limits: Limits = Limits()) : RepoSource {
    // runCatching on purpose: whatever the workspace or the detector throws is the repo being unreadable, for every asker.
    private val openedOnce = lazy { runCatching { workspace.open(repo) } }
    private val opened: Result<RepoTree> by openedOnce
    private val detected: Result<RepoFacts> by lazy { runCatching { FactDetector.detect(tree, limits) } }

    override val tree: RepoTree get() = opened.getOrThrow()

    override val facts: RepoFacts get() = detected.getOrThrow()

    /**
     * The commit of the tree, when the workspace has been opened and read; `null` when nobody asked for the tree, it could not be
     * read, or it is a plain directory. Asking never opens the workspace.
     */
    val openedCommit: String? get() = if (openedOnce.isInitialized()) opened.getOrNull()?.commit else null
}
