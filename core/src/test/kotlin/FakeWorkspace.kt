package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.workspace.Workspace
import java.util.concurrent.atomic.AtomicInteger

/** A workspace of in-memory trees by repo name, or one that fails with [failure]; it counts its opens. */
class FakeWorkspace(private val trees: Map<String, RepoTree> = emptyMap(), private val failure: Throwable? = null) : Workspace {
    val opens = AtomicInteger()

    override fun open(repo: RepoRef): RepoTree {
        opens.incrementAndGet()
        failure?.let { throw it }
        return trees.getValue(repo.name)
    }

    companion object {
        /** A tree of a Kotlin Gradle project: the traits `gradle` and `kotlin`. */
        fun kotlinTree() = MemoryTree(mapOf("build.gradle.kts" to "", "src/Main.kt" to ""))

        /** A tree of a React web app: the traits `npm`, `react` and `typescript`. */
        fun reactTree() = MemoryTree(mapOf("package.json" to """{"dependencies":{"react":"19"}}""", "src/App.tsx" to ""))
    }
}
