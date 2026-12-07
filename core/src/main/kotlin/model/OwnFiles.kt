package ch.nokillswit.anubis.model

/** The repo's own files: what its facts and its documentation checks are evidence about (a pure function of a path). */
object OwnFiles {
    /** Directories that hold other repos' shapes (fixtures, samples, test data), never evidence about this repo. */
    private val SAMPLE_DIRS = setOf("fixtures", "samples", "sample-data", "examples", "testdata")

    /** `src/<test set>/resources`: three directories. */
    private const val TEST_RESOURCES_DEPTH = 3

    /** Somebody else's code or build output (a directory and its commit must give equal results, so every tree is held to this). */
    val FOREIGN_DIRS = setOf("node_modules", "build", ".gradle")

    /**
     * Whether [path] is the repo's own: none of its directories is a sample directory or somebody else's code, and it does not
     * lie in test resources (`src/test/resources`, `src/<name>Test/resources`).
     */
    fun isOwn(path: String): Boolean {
        val dirs = path.split('/').dropLast(1)
        val inTestResources = dirs.windowed(TEST_RESOURCES_DEPTH).any { (src, set, resources) ->
            src == "src" && resources == "resources" && (set == "test" || set.endsWith("Test"))
        }
        return !inTestResources && dirs.none { it in SAMPLE_DIRS || it in FOREIGN_DIRS }
    }
}
