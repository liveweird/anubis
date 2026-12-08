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
        val paths = listOf("src/Latest.kt", "web/src/rapi/schema.ts", "web/src/api/schema.tsx", "src/contest/A.kt", "tests.kt", "a/b.test")
        assertEquals(paths, main(*paths.toTypedArray()))
    }
}
