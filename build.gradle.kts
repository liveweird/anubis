plugins {
    base
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kover)
}

buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
    dependencies {
        constraints {
            // Keep the root plugin classpath above the FreeMarker advisory floor (CVE-2026-84939 in the transitive 2.3.32; the
            // family's constraint, `.claude/docs/dependencies.md` "Buildscript advisory"). Build-time only, never packaged.
            classpath("org.freemarker:freemarker:2.3.35")
        }
    }
}

// Keep resolved build, test, and runtime modules reproducible and visible to the
// vulnerability scanner. Refresh with `./gradlew dependencies --write-locks` for each project
// (`.claude/docs/dependency-reproducibility.md`).
allprojects {
    dependencyLocking {
        lockAllConfigurations()
        lockMode = org.gradle.api.artifacts.dsl.LockMode.STRICT
    }
}

// The ONE version of Anubis: the CLI prints it (`anubis --version`) and a pack report carries it as provenance.
// Declared before `subprojects`, which copies it (CliTest pins the printed value to this line).
version = "0.16.0"

subprojects {
    group = "ch.nokillswit"
    version = rootProject.version
}

// The settings plugins DSL resolves before project buildscript locking is available. Resolve
// the same marker here using the shared version property so its implementation enters the
// root lockfile and the vulnerability scan without adding it to the application classpath.
val settingsPluginAudit = configurations.create("settingsPluginAudit") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    // Coverage is measured over all modules together: the floors below are the repo's, not one module's.
    kover(project(":core"))
    kover(project(":cli"))
    kover(project(":server"))
    add(
        settingsPluginAudit.name,
        "org.gradle.toolchains.foojay-resolver-convention:org.gradle.toolchains.foojay-resolver-convention.gradle.plugin:${providers.gradleProperty("foojayResolverVersion").get()}",
    )
}

kover {
    reports {
        filters {
            excludes {
                // The process entry point only hands `run`'s exit code to `exitProcess`, which no in-JVM test can call;
                // everything it delegates to is measured (`cli/src/main/kotlin/Main.kt`).
                classes("ch.nokillswit.anubis.cli.MainKt")
                // The report app's entry point reads the real environment, exits on a refused configuration and blocks until the
                // process is stopped, which no in-JVM test can do; the configuration it reads, the server it starts and the history
                // it opens are all measured (`server/src/main/kotlin/Main.kt`).
                classes("ch.nokillswit.anubis.server.MainKt")
                // @Serializable classes are wire shapes: the serialization plugin synthesizes one branch per optional property
                // that no test can meaningfully exercise. Behaviour never lives in them (Hammurabi's exclusion, ported).
                annotatedBy("kotlinx.serialization.Serializable")
            }
        }
        verify {
            rule {
                // Line- and branch-coverage floors over core + cli + server. Floors only go up: re-measure with `./gradlew koverXmlReport`
                // and RAISE, never lower (`.claude/docs/testing.md` "Coverage").
                minBound(100)
                minBound(100, coverageUnits = kotlinx.kover.gradle.plugin.dsl.CoverageUnit.BRANCH)
            }
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.named("koverVerify"))
}

tasks.register("verifySettingsPluginAudit") {
    group = "verification"
    description = "Resolves the locked settings plugin graph before vulnerability scanning."
    doLast {
        settingsPluginAudit.resolve()
    }
}

// Resolves EVERY resolvable configuration of every project (and each buildscript classpath) down to its artifact files, so a
// missing or unreachable dependency THROWS here, under strict locking and `--dependency-verification strict`, and the Gradle
// cache is warm for what follows. The `dependencies` / `buildEnvironment` report tasks cannot do this job: they print FAILED
// beside an unresolvable node and still exit 0. CI runs this task behind `scripts/gradle-retry.sh` before `check`
// (Hammurabi's, ported). It adds no dependency and changes no lock state.
tasks.register("resolveAllDependencies") {
    group = "verification"
    description = "Resolves every resolvable configuration of every project to its files; fails on any miss."
    doLast {
        var resolved = 0
        allprojects.forEach { p ->
            (p.configurations + p.buildscript.configurations).filter { it.isCanBeResolved }.forEach { configuration ->
                configuration.incoming.files.files
                resolved++
            }
        }
        logger.lifecycle("Resolved $resolved configurations across ${allprojects.size} projects")
    }
}
