package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.MainSources
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which of a repo's source files are its main code. */
class MainSourcesTest {
    private fun main(vararg paths: String) = paths.filter { MainSources.isMain(it) }

    @Test
    fun `main code is what is left when tests, generated files and build scripts are out`() {
        assertEquals(
            listOf(
                "core/src/main/kotlin/A.kt", "web/src/App.tsx", "scripts/run.mjs", "A.kt", "e2e/playwright.config.ts", "tools/x.main.kts",
            ),
            main(
                "core/src/main/kotlin/A.kt", "web/src/App.tsx", "scripts/run.mjs", "A.kt", "e2e/playwright.config.ts", "tools/x.main.kts",
                "core/src/test/kotlin/ATest.kt", "src/testFixtures/kotlin/B.kt", "src/integrationTest/kotlin/C.kt", "src/test/D.kt",
                "web/src/test/setup.ts", "web/src/App.test.tsx", "web/src/App.spec.ts", "e2e/tests/login.spec.ts", "scripts/tests/a.mjs",
                "checker/test/b.js", "web/src/__tests__/c.ts", "web/dist/index.js", "src/generated/G.kt",
                "web/src/api/schema.ts", "api/schema.ts", "web/src/types.d.ts", "a.d.mts", "b.d.cts", "build.gradle.kts",
                "x/settings.gradle.kts",
            ),
        )
    }

    @Test
    fun `a name that only looks like a rule is main code`() {
        val paths = listOf(
            "src/Latest.kt", "web/src/rapi/schema.ts", "web/src/api/schema.tsx", "src/contest/A.kt", "tests.kt", "a/b.test",
            "src/testimonials/Quote.kt", "web/src/testing/render.ts", "src/latest/A.kt", "web/src/restories/A.ts", "web/src/stories.ts",
        )
        assertEquals(paths, main(*paths.toTypedArray()))
    }

    @Test
    fun `a source set of tests is test, testFixtures or a name that ends in Test, and the front end's mocks and stories are out`() {
        assertEquals(
            emptyList(),
            main(
                "src/test/A.kt", "src/testFixtures/A.kt", "app/src/jvmTest/kotlin/A.kt", "app/src/androidTest/A.kt",
                "src/integrationTest/A.kt", "src/commonTest/A.kt", "web/src/__mocks__/api.ts", "web/__tests__/a.ts",
                "app/src/testDebug/A.kt", "app/src/testRelease/A.kt", "app/src/androidTest/A.kt", "app/src/androidTestDebug/A.kt",
                "src/jvmTestFixtures/A.kt", "src/Test/A.kt",
                "web/src/Button.stories.tsx", "web/src/Button.stories.ts",
            ),
        )
        assertEquals(listOf("src/main/A.kt", "src/jvmMain/A.kt"), main("src/main/A.kt", "src/jvmMain/A.kt"))
    }

    @Test
    fun `a test source set is under src, and a test directory elsewhere is not one`() {
        listOf("src/test/A.kt", "app/src/jvmTest/kotlin/A.kt", "src/testFixtures/A.kt", "src/integrationTest/kotlin/A.kt").forEach {
            assertEquals(true, MainSources.inTestSourceSet(it), it)
        }
        listOf(
            "test/A.kt", "src/main/A.kt", "src/testimonials/A.kt", "web/src/__tests__/a.ts", "tests/src/A.kt", "src/A.kt", "A.kt",
        ).forEach {
            assertEquals(false, MainSources.inTestSourceSet(it), it)
        }
    }
}
