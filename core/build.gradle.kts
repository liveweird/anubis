// The engine as a library (DESIGN.md §4.2): the model, the planner, the check runtime, the evaluator, the store and the
// reporters. It knows nothing about the command line, so a service can wrap the same core later (§4.3).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
    alias(libs.plugins.detekt)
}

buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        // An interface method with a body (`RepoTree.read`) is a JVM default method only. The compatibility mode would also emit
        // a `DefaultImpls` copy that nothing calls, which Kover reports as an uncovered line.
        jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY)
    }
}

// Static analysis (plain rule sets only — no type resolution). Rule tuning lives in config/detekt/detekt.yml ONLY;
// the task rides `check`, so `build` gates on it.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    // The pack manifests (M1-3a).
    implementation(libs.kaml)
    // The GitHub Actions API (M1-4) and, from M1-5, Toadie: Ktor's client with the family's OkHttp engine.
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    testImplementation(kotlin("test"))
    // In-process HTTP answers for the Ktor clients' tests (no network in a unit test).
    testImplementation(libs.ktor.client.mock)
}

// The pack manifests ship inside the jar, since the launchd agent runs outside the repo (DESIGN.md M1-2a), with an index of
// their paths: a jar cannot be listed (PackManifests.builtIn). So does the targets file of `anubis run --all` (Targets.builtIn).
tasks.processResources {
    from(rootDir.resolve("targets.yaml"))
    from(rootDir.resolve("packs")) {
        into("packs")
        include("**/pack.yaml")
    }
    doLast {
        val packs = destinationDir.resolve("packs").apply { mkdirs() }
        val paths = packs.walkTopDown().filter { it.name == "pack.yaml" }.map { it.relativeTo(packs).invariantSeparatorsPath }.sorted()
        packs.resolve("index").writeText(paths.joinToString("") { "$it\n" })
    }
}

tasks.withType<Test> {
    // The repo root, so tests that read repo files (AlwaysLoadedDocsBudgetTest) do not depend on the test cwd.
    systemProperty("repo.root", rootDir.absolutePath)
    // AlwaysLoadedDocsBudgetTest measures CLAUDE.md and the docs it imports: an edit to any of them alone must re-run the tests.
    inputs.file(rootDir.resolve("CLAUDE.md")).withPropertyName("claudeMd")
    inputs.dir(rootDir.resolve(".claude/docs")).withPropertyName("claudeDocs")
    // ManifestTest validates the repo's own packs/ (the built-in ones reach the tests through the jar's resources anyway).
    inputs.dir(rootDir.resolve("packs")).withPropertyName("packs")
    // TargetsTest compares the built-in targets with the repo's own targets.yaml.
    inputs.file(rootDir.resolve("targets.yaml")).withPropertyName("targets")
    // The fixture repos (M2-1) are read through `repo.root`: an edit to one alone must re-run the tests that read it.
    inputs.dir(rootDir.resolve("fixtures")).withPropertyName("fixtures")
}
