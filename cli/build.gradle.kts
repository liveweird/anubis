// The thin command-line shell over :core (DESIGN.md §4.2). `./gradlew :cli:installDist` builds the launcher
// `cli/build/install/anubis/bin/anubis`, which the schedule's runner image carries (§4.2 "Where it runs").
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kover)
    alias(libs.plugins.detekt)
    application
}

buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

kotlin {
    jvmToolchain(21)
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
}

application {
    applicationName = "anubis"
    mainClass = "ch.nokillswit.anubis.cli.MainKt"
    // Ktor logs through SLF4J and no backend ships: choose the no-op one, so a run's stderr carries no "no providers" warning.
    // `slf4j.internal.verbosity` keeps SLF4J's own note about the explicit choice off stderr too.
    applicationDefaultJvmArgs = listOf(
        "-Dslf4j.provider=org.slf4j.helpers.NOP_FallbackServiceProvider",
        "-Dslf4j.internal.verbosity=WARN",
    )
}

dependencies {
    implementation(project(":core"))
    implementation(libs.clikt.core)
    testImplementation(kotlin("test"))
    // CliTest parses the `--format json` output.
    testImplementation(libs.kotlinx.serialization.json)
}

tasks.withType<Test> {
    // No ANUBIS_* variable of the machine that runs the build steers a test: `Environment.production` reads them (`Places`).
    environment = environment.filterKeys { !it.startsWith("ANUBIS_") }
    // A backstop (0.26.0): no test reaches a real stack by mistake. The places that default to a local service (the store on :5441, the
    // user's Toadie on :8081) are set to an address nothing listens on, and the files (the Toadie key, the GitHub token, the workspace)
    // to paths that do not exist; a test that means a place passes its own (`GuardedEnvironmentTest`, in each module).
    val never = layout.buildDirectory.dir("never-in-tests").get().asFile
    environment("ANUBIS_STORE_URL", "jdbc:postgresql://127.0.0.1:9/never_in_tests")
    environment("ANUBIS_TOADIE_URL", "http://127.0.0.1:9")
    environment("ANUBIS_TOADIE_KEY_FILE", never.resolve("toadie-report.key").absolutePath)
    environment("ANUBIS_GITHUB_TOKEN_FILE", never.resolve("github.token").absolutePath)
    environment("ANUBIS_WORKSPACE", never.resolve("workspace").absolutePath)
    // The repo root, so tests that read repo files (CliTest reads the declared version) do not depend on the test cwd.
    systemProperty("repo.root", rootDir.absolutePath)
    inputs.file(rootDir.resolve("build.gradle.kts")).withPropertyName("rootBuildScript")
    // ScheduleScriptTest runs the schedule's script (with a stub docker); ComposeScheduleTest reads its compose file, the loop it names
    // and the Dockerfile and store compose file it must agree with: an edit to any alone re-runs them.
    inputs.file(rootDir.resolve("scripts/schedule.sh")).withPropertyName("scheduleScript")
    inputs.file(rootDir.resolve("ops/schedule/compose.yaml")).withPropertyName("scheduleCompose")
    inputs.file(rootDir.resolve("Dockerfile")).withPropertyName("dockerfile")
    // DueLoopTest runs the runner's loop with a stub launcher and a stub `timeout`: an edit to the script alone re-runs it.
    inputs.file(rootDir.resolve("ops/schedule/anubis-due")).withPropertyName("dueLoop")
    // StoreScriptTest and StoreBackupScriptTest run the store's script (with a stub docker) over the compose file it names: an edit to
    // either re-runs them.
    inputs.file(rootDir.resolve("scripts/store.sh")).withPropertyName("storeScript")
    inputs.file(rootDir.resolve("ops/postgres/compose.yaml")).withPropertyName("storeCompose")
    // AppScriptTest runs the app's script (with a stub docker) over the compose file it names and the role file it pipes.
    inputs.file(rootDir.resolve("scripts/app.sh")).withPropertyName("appScript")
    // CheckScriptTest runs the one-off check script (with a stub docker): an edit to it re-runs the test.
    inputs.file(rootDir.resolve("scripts/check.sh")).withPropertyName("checkScript")
    inputs.file(rootDir.resolve("ops/app/compose.yaml")).withPropertyName("appCompose")
    inputs.file(rootDir.resolve("ops/postgres/report-role.sql")).withPropertyName("reportRole")
    // The fixture repos (M2-1) are read through `repo.root`: an edit to one alone must re-run the tests that read it.
    inputs.dir(rootDir.resolve("fixtures")).withPropertyName("fixtures")
}

// The version reaches the CLI as a generated resource, so `anubis --version` and the build can never disagree.
tasks.processResources {
    val appVersion = project.version.toString()
    inputs.property("appVersion", appVersion)
    filesMatching("anubis.properties") {
        expand("version" to appVersion)
    }
}
