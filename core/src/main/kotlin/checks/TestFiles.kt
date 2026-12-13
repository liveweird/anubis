package ch.nokillswit.anubis.checks

/** A layer of the test pyramid, bottom to top; [key] is its name in a measurement and a finding. */
internal enum class TestLayer(val key: String) { UNIT("unit"), INTEGRATION("integration"), E2E("e2e") }

/** What one test file holds: the [tests] it declares, all in one [layer]. */
internal class TestFileShape(val layer: TestLayer, val tests: Int)

/**
 * Which of a repo's source files are test files, and which layer of the pyramid each one's tests are in (DESIGN.md M2-5c). The
 * rule is provisional (Q18), drawn from what the family's nine repos do (read 2026-12-13): they keep JVM tests in `src/test`,
 * name vitest and `node:test` files `*.test.*`, and name Playwright specs `*.spec.*` beside a Playwright config.
 *
 * - A **Kotlin** file is a test file when it is in a Gradle source set of tests ([MainSources.inTestSourceSet]). Its tests are
 *   **integration** tests when its code names a harness ([KotlinTests.HARNESSES]), else **unit** tests.
 * - A **TypeScript or JavaScript** file is a test file when its name has `.test.` or `.spec.` in it. Its tests are **end-to-end**
 *   tests when the name has `.spec.` and the file is under a directory that holds a Playwright or Cypress config
 *   (`RepoFacts.e2e`), else **unit** tests.
 *
 * The layer is the file's: one harness name makes every test of the file an integration test. Not recognised: a Kotlin test
 * outside `src` (`test/ATest.kt`), a `__tests__` directory's file without `.test.` in its name and Cypress's `*.cy.*` (the family
 * uses none); any other name a Playwright config's `testMatch` gives (Lettuce's `.perf.ts` files in `e2e/perf`); and a test file
 * that is not the repo's own ([ch.nokillswit.anubis.model.OwnFiles]: under `fixtures`, `samples`, `sample-data`, `examples` or
 * `testdata`); a Java test. A script test is never an integration test, and a config's `testDir` is not read: every `.spec.` file
 * under the config's directory is end-to-end, so a config at the repo's root makes every `.spec.` file of the repo end-to-end.
 */
internal object TestFiles {
    private const val TEST_NAME = ".test."
    private const val SPEC_NAME = ".spec."
    private const val ROOT = "."
    private val E2E_CONFIG = Regex("^(?:playwright|cypress)[^/]*\\.config\\.\\w+$")

    /**
     * The directories, in order, that hold a Playwright or Cypress config among [paths] (the repo's own files; the root is `.`):
     * from the names alone, so `pyramid-shape` needs no facts (which also parse manifests and workflows) and the facts' `e2e` is
     * the same list.
     */
    fun e2eConfigDirs(paths: Collection<String>): List<String> =
        paths.filter { E2E_CONFIG.matches(it.substringAfterLast('/')) }.map { it.substringBeforeLast('/', ROOT) }.distinct().sorted()

    /** Whether the file at [path] is a test file. A pure function of the path, so a commit and its directory give the same files. */
    fun isTestFile(path: String): Boolean = when (SourceFiles.language(path)) {
        SourceLanguage.KOTLIN -> MainSources.inTestSourceSet(path)
        SourceLanguage.SCRIPT -> nameHas(path, TEST_NAME) || nameHas(path, SPEC_NAME)
        else -> false
    }

    /** What the test file at [path] with the text [text] holds; [e2eDirs] are the directories with an end-to-end config. */
    fun shape(path: String, text: String, e2eDirs: List<String>): TestFileShape =
        if (SourceFiles.language(path) == SourceLanguage.KOTLIN) kotlin(text) else script(path, text, e2eDirs)

    private fun kotlin(text: String): TestFileShape {
        val code = KotlinLexer(text).lex().code()
        return TestFileShape(if (KotlinTests.namesHarness(code)) TestLayer.INTEGRATION else TestLayer.UNIT, KotlinTests.count(code))
    }

    private fun script(path: String, text: String, e2eDirs: List<String>): TestFileShape {
        val endToEnd = nameHas(path, SPEC_NAME) && e2eDirs.any { isUnder(path, it) }
        return TestFileShape(if (endToEnd) TestLayer.E2E else TestLayer.UNIT, ScriptTests.count(ScriptCode.mask(text)))
    }

    /** Whether the file at [path] is under the directory [dir]; `.` is the repo's root, which every file is under. */
    fun isUnder(path: String, dir: String): Boolean = dir == ROOT || path.startsWith("$dir/")

    private fun nameHas(path: String, part: String) = part in path.substringAfterLast('/')
}
