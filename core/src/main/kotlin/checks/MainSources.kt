package ch.nokillswit.anubis.checks

/**
 * Which of a repo's own source files are its main code (DESIGN.md M2-6b), the ones the function checks read: the family's gates
 * bound main code, and the length of a test says little about a design. A path is NOT main code when
 *
 * - a directory of it is `test`, `tests` or `__tests__`, or is `generated` or `dist`, or it is a source set of `src` named
 *   `test…` or `…Test` (`src/test`, `src/testFixtures`, `src/integrationTest`); `build/` and `node_modules/` are not the repo's
 *   own at all ([ch.nokillswit.anubis.model.OwnFiles]), and `e2e/tests/` is a `tests` directory;
 * - its name has `.test.` or `.spec.` in it, or ends in `.d.ts`, `.d.mts` or `.d.cts` (a declaration holds no function body), or
 *   in `.gradle.kts` (a build script);
 * - it is `api/schema.ts`, the file the family's web apps generate from their OpenAPI spec.
 *
 * A pure function of the path, so a commit and its directory give the same files.
 */
internal object MainSources {
    private val TEST_DIRS = setOf("test", "tests", "__tests__")
    private val OUTPUT_DIRS = setOf("generated", "dist")
    private val NAME_PARTS = listOf(".test.", ".spec.")
    private val NAME_ENDS = listOf(".d.ts", ".d.mts", ".d.cts", ".gradle.kts")

    fun isMain(path: String): Boolean {
        val dirs = path.split('/').dropLast(1)
        val name = path.substringAfterLast('/')
        val testSet = dirs.windowed(2).any { (parent, set) -> parent == "src" && (set.startsWith("test") || set.endsWith("Test")) }
        val excludedDir = dirs.any { it in TEST_DIRS || it in OUTPUT_DIRS }
        val excludedName = NAME_PARTS.any { it in name } || NAME_ENDS.any { name.endsWith(it) } || "/$path".endsWith("/api/schema.ts")
        return !testSet && !excludedDir && !excludedName
    }
}
