package ch.nokillswit.anubis.workspace

import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.RepoUnreadable

/** Where Anubis gets a repo's files from (DESIGN.md M2-1). Nothing a repo holds is ever written out or executed. */
fun interface Workspace {
    /** The tree of [repo]: a remote repo at its default branch's tip, a local one at HEAD (or as a directory without `.git`). */
    @Throws(RepoUnreadable::class)
    fun open(repo: RepoRef): RepoTree
}
