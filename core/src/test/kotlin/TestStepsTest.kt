package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.TestSteps
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which steps `flake-rate-v2` takes for tests (DESIGN.md M2-5b); the names are those of the family's workflows. */
class TestStepsTest {
    private fun read(vararg steps: String) = steps.associateWith(TestSteps::runsTests)

    @Test
    fun `a step whose name speaks of tests runs them`() {
        val steps = read(
            "Run E2E", "Build and test (Gradle)", "Build, test, static analysis, and coverage", "Test with coverage (shuffled order)",
            "Build, lint, dead code, and coverage", "Run the browser journeys", "Run backend quality gates", "Smoke the images",
            "Compare approved desktop baselines", "Sample-data generator self-tests", "Run npm run test:coverage",
            "Run python3 -m unittest discover -s scripts/tests", "Run npx playwright test", "Build images and run the tests",
        )
        assertEquals(emptyList(), steps.filterValues { !it }.keys.toList())
    }

    @Test
    fun `a step that calls Gradle runs tests when a task of it does`() {
        val steps = read(
            "Run ./gradlew --dependency-verification strict check :server:installDist --no-daemon -Pforks=\"4\"",
            "Run ./gradlew build --no-daemon", "Run ./gradlew :server:check", "Run ./gradlew :core:jvmTest",
            "Run Gradle check", "Build with Gradle", "Run ./gradlew check -x :server:integrationTest",
        )
        assertEquals(emptyList(), steps.filterValues { !it }.keys.toList())
    }

    @Test
    fun `a build, a download, a scan or an audit runs none, and neither does what prepares or cleans up after the tests`() {
        val steps = read(
            "Build images", "Build the image", "Build web", "Resolve Gradle dependencies (bounded retry)", "Run docker compose build",
            "Scan the packaged runtime (HIGH/CRITICAL, fixable)", "Scan locked build, test and runtime dependencies",
            "Run ./gradlew :verifySettingsPluginAudit --no-daemon", "Run scripts/gradle-retry.sh ./gradlew :verifySettingsPluginAudit",
            "Run ./gradlew :server:installDist --build-cache", "Require every verification job to succeed", "Run actions/checkout@v5",
            "Pull the test PostgreSQL image", "Pre-pull the store tests' Postgres image", "Install e2e dependencies",
            "Resolve test service images through the mirror", "Post Run tests", "Run npm run check:scenarios", "Set up job", "", "---",
            "Publish coverage report", "Report test results", "Build the e2e image", "Build test images (amd64)",
            "Run npx playwright install --with-deps chromium", "Run docker compose pull e2e-db", "Run docker build --target test .",
            "Run ./gradlew assemble -x test", "Run ./gradlew dependencyUpdates -Drevision=latest", "Run ./gradlew assemble -PskipTest",
        )
        assertEquals(emptyList(), steps.filterValues { it }.keys.toList())
    }
}
