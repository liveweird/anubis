package ch.nokillswit.anubis.checks

/**
 * Which of a repo's own source files are its main code (DESIGN.md M2-6b), the ones the function checks read: the family's gates
 * bound main code, and the length of a test says little about a design. A path is NOT main code when
 *
 * - a directory of it is `test`, `tests`, `__tests__` or `__mocks__`, or is `generated` or `dist`, or it is a source set of `src`
 *   with a camel-case word `test` in its name (`src/test`, `src/testFixtures`, `src/jvmTest`, `src/integrationTest`, the Android
 *   variants `src/testDebug`, `src/androidTest`, `src/androidTestRelease`); a source set that merely starts with "test"
 *   (`src/testimonials`) is main code; `build/` and `node_modules/` are not the repo's own at all
 *   ([ch.nokillswit.anubis.model.OwnFiles]), and `e2e/tests/` is a `tests` directory;
 * - its name has `.test.`, `.spec.` or `.stories.` in it, or ends in `.d.ts`, `.d.mts` or `.d.cts` (a declaration holds no function
 *   body), or in `.gradle.kts` (a build script);
 * - it is `api/schema.ts`, the file the family's web apps generate from their OpenAPI spec.
 *
 * Not recognised (the family uses none, read from the eight siblings on 2026-12-09): `*-spec.ts` and `*.e2e-spec.ts` names.
 *
 * A pure function of the path, so a commit and its directory give the same files.
 */
internal object MainSources {
    private val TEST_DIRS = setOf("test", "tests", "__tests__", "__mocks__")
    private val OUTPUT_DIRS = setOf("generated", "dist")
    private val CAMEL_WORDS = Regex("(?=[A-Z])")
    private val NAME_PARTS = listOf(".test.", ".spec.", ".stories.")
    private val NAME_ENDS = listOf(".d.ts", ".d.mts", ".d.cts", ".gradle.kts")

    fun isMain(path: String): Boolean {
        val dirs = path.split('/').dropLast(1)
        val name = path.substringAfterLast('/')
        val testSet = inTestSet(dirs)
        val excludedDir = dirs.any { it in TEST_DIRS || it in OUTPUT_DIRS }
        val excludedName = NAME_PARTS.any { it in name } || NAME_ENDS.any { name.endsWith(it) } || "/$path".endsWith("/api/schema.ts")
        return !testSet && !excludedDir && !excludedName
    }

    /**
     * Whether [path] is in a Gradle source set of tests under a `src` directory (`src/test`, `src/integrationTest`): where a repo's
     * JVM tests live, the files `pyramid-shape` reads (DESIGN.md M2-5c). A `test` or `tests` directory elsewhere is not one.
     */
    fun inTestSourceSet(path: String): Boolean = inTestSet(path.split('/').dropLast(1))

    private fun inTestSet(dirs: List<String>) = dirs.windowed(2).any { (parent, set) -> parent == "src" && isTestSourceSet(set) }

    /** A Gradle source set of tests: one of its camel-case words is `test` (`test`, `testFixtures`, `jvmTest`, `androidTestDebug`). */
    private fun isTestSourceSet(set: String) = set.split(CAMEL_WORDS).any { it.equals("test", ignoreCase = true) }
}
