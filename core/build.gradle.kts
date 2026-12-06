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
}

// Static analysis (plain rule sets only — no type resolution). Rule tuning lives in config/detekt/detekt.yml ONLY;
// the task rides `check`, so `build` gates on it.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test"))
}

tasks.withType<Test> {
    // The repo root, so tests that read repo files (AlwaysLoadedDocsBudgetTest) do not depend on the test cwd.
    systemProperty("repo.root", rootDir.absolutePath)
    // AlwaysLoadedDocsBudgetTest measures CLAUDE.md and the docs it imports: an edit to any of them alone must re-run the tests.
    inputs.file(rootDir.resolve("CLAUDE.md")).withPropertyName("claudeMd")
    inputs.dir(rootDir.resolve(".claude/docs")).withPropertyName("claudeDocs")
}
