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
    constraints {
        // Security floor for a vulnerable runtime transitive (scram-client, via r2dbc-postgresql): a constraint, because the store
        // does not consume its API directly; see the catalog note for provenance (Hammurabi's, ported).
        implementation(libs.scram.client)
        implementation(libs.scram.common)
    }
    implementation(libs.kotlinx.serialization.json)
    // The pack manifests (M1-3a).
    implementation(libs.kaml)
    // The engine kaml reads with, declared for `YamlGuard`: it counts the parser's own events before kaml builds a tree. The version
    // kaml resolves; bump together with it.
    implementation(libs.snakeyaml.engine.kmp)
    // The GitHub Actions API (M1-4) and, from M1-5, Toadie: Ktor's client with the family's OkHttp engine.
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    // The history store (M3-1, `store/`, `.claude/docs/persistence.md`): Exposed on R2DBC for the reads and writes, Flyway on one
    // short JDBC connection for the schema. The stack and its pins are Hammurabi's and Astrolabe's (approved 2026-12-07).
    implementation(libs.exposed.core)
    implementation(libs.exposed.r2dbc)
    implementation(libs.r2dbc.pool)
    // Reactor alignment: see the `reactor-bom` comment in gradle/libs.versions.toml. The BOM pins reactor-core/-pool/-netty to one
    // release train (they carry different version numbers), so these declarations carry no version of their own. Guarded by
    // checkDependencyAlignment below.
    implementation(platform(libs.reactor.bom))
    implementation(libs.reactor.pool)
    implementation(libs.flyway.core)
    implementation(libs.flyway.database.postgresql)
    // Flyway's driver only: the store's own traffic goes through r2dbc-postgresql.
    implementation(libs.postgresql)
    implementation(libs.r2dbc.postgresql)
    // Netty alignment: see the `netty` comment in gradle/libs.versions.toml. The BOM pins every io.netty module to one version, and
    // reactor-netty (versioned by the Reactor BOM above) wins over the driver's older transitive request (Gradle picks the highest).
    // Guarded by checkDependencyAlignment below.
    implementation(platform(libs.netty.bom))
    implementation(libs.reactor.netty.core)
    // kotlin-reflect rides in transitively (Exposed) at whatever version Exposed was built with; declaring it lets the Kotlin plugin
    // align it with the stdlib. Guarded by checkDependencyAlignment below.
    implementation(kotlin("reflect"))
    testImplementation(kotlin("test"))
    // A throwaway Postgres for the store's tests (`PostgresTestSupport`; Docker, never the real store on :5441).
    testImplementation(libs.testcontainers.postgresql)
    // In-process HTTP answers for the Ktor clients' tests (no network in a unit test).
    testImplementation(libs.ktor.client.mock)
}

// The pack manifests ship inside the jar, since the schedule's runner container has no checkout of the repo (DESIGN.md M1-2b), with an index of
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
        // The same for the check guidance (`CheckGuidance`): the ids of its texts, one a line.
        val guidance = destinationDir.resolve("guidance").apply { mkdirs() }
        val ids = guidance.listFiles { file -> file.extension == "markdown" }.orEmpty().map { it.nameWithoutExtension }.sorted()
        guidance.resolve("index").writeText(ids.joinToString("") { "$it\n" })
    }
}

tasks.withType<Test> {
    // A backstop (0.26.0): no test reaches a real stack by mistake. The places that default to a local service (the store on :5441, the
    // user's Toadie on :8081) are set to an address nothing listens on, and the files (the Toadie key, the GitHub token, the workspace)
    // to paths that do not exist; a test that means a place passes its own (`GuardedEnvironmentTest`, in each module). Defensive here: these tests read no place, but a future one must not reach a real stack either.
    val never = layout.buildDirectory.dir("never-in-tests").get().asFile
    environment("ANUBIS_STORE_URL", "jdbc:postgresql://127.0.0.1:9/never_in_tests")
    environment("ANUBIS_TOADIE_URL", "http://127.0.0.1:9")
    environment("ANUBIS_TOADIE_KEY_FILE", never.resolve("toadie-report.key").absolutePath)
    environment("ANUBIS_GITHUB_TOKEN_FILE", never.resolve("github.token").absolutePath)
    environment("ANUBIS_WORKSPACE", never.resolve("workspace").absolutePath)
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
    // Gradle's default excludes keep a `.gitignore` out of an input directory, and the docs checks read the fixture repos' own
    // (`docs-outputs`): their texts are an input by hand, so an edit to one alone re-runs the tests.
    inputs.property(
        "fixtureIgnoreFiles",
        rootDir.resolve("fixtures/repos").walkTopDown().filter { it.name == ".gitignore" }.sortedBy { it.path }
            .joinToString("\n") { "${it.relativeTo(rootDir).invariantSeparatorsPath}\n${it.readText()}" },
    )
    // MigrationChecksumTest pins every migration's checksum and StoreImagePinTest compares the compose file's image with the test
    // one: an edit to either alone must re-run the tests.
    inputs.dir(projectDir.resolve("src/main/resources/db/migration")).withPropertyName("migrations")
    inputs.file(rootDir.resolve("ops/postgres/compose.yaml")).withPropertyName("storeCompose")
    // ReportRoleTest applies the report role's SQL to a throwaway database: an edit to it alone must re-run the test.
    inputs.file(rootDir.resolve("ops/postgres/report-role.sql")).withPropertyName("reportRole")
}

// Fails the build when a dependency FAMILY that must move as one resolves to several versions on the runtime classpath: the Netty
// modules (the BOM pins them), kotlin-reflect lagging the stdlib, or a Reactor module drifting from the reactor-bom's release train
// (the catalog notes explain each pin). Docker-free, rides `check` like detekt. Hammurabi's task, cut down to the families Anubis has.
val checkDependencyAlignment = tasks.register("checkDependencyAlignment") {
    group = "verification"
    description = "Asserts one version per aligned dependency family (Reactor: the BOM's versions) on the runtime classpath."
    val runtimeClasspath = configurations.runtimeClasspath
    doLast {
        val ids = runtimeClasspath.get().resolvedConfiguration.resolvedArtifacts.map { it.moduleVersion.id }
        // The Reactor modules are the exception to one-version-per-family (reactor-core, reactor-pool and reactor-netty legitimately
        // carry different version numbers as ONE release train), so they are checked against the Reactor BOM's own constraints
        // instead: upstream's pairing table, read off the platform node of the resolution graph, so no extra artifact is fetched.
        val bomCoordinates = "io.projectreactor:reactor-bom"
        val bomNode = runtimeClasspath.get().incoming.resolutionResult.allComponents.singleOrNull {
            (it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)
                ?.let { id -> "${id.group}:${id.module}" == bomCoordinates } == true
        } ?: error("$bomCoordinates is not on the runtime classpath — is the Reactor check still needed?")
        val managed = bomNode.dependencies
            .filter { it.isConstraint }
            .mapNotNull { it.requested as? org.gradle.api.artifacts.component.ModuleComponentSelector }
            .associate { "${it.group}:${it.module}" to it.version }
        val reactorIds = ids.filter { it.group.startsWith("io.projectreactor") }
        check(reactorIds.isNotEmpty()) { "No io.projectreactor module on the runtime classpath — is the Reactor check still needed?" }
        val reactorDrift = reactorIds.mapNotNull { id ->
            when (val declared = managed["${id.group}:${id.name}"]) {
                null -> "${id.group}:${id.name}:${id.version} is not in reactor-bom"
                id.version -> null
                else -> "${id.group}:${id.name} resolved ${id.version}, reactor-bom declares $declared"
            }
        }
        if (reactorDrift.isEmpty()) {
            logger.lifecycle(
                "io.projectreactor aligned with reactor-bom ${libs.versions.reactor.bom.get()} (" +
                    reactorIds.joinToString { "${it.name} ${it.version}" } + ")",
            )
        }
        // family label -> member predicate
        val families = mapOf<String, (String, String) -> Boolean>(
            "io.netty" to { g, _ -> g == "io.netty" },
            // stdlib-jdk7/jdk8 are empty relocation jars since Kotlin 1.8 — only these two matter.
            "kotlin stdlib/reflect" to { g, n -> g == "org.jetbrains.kotlin" && (n == "kotlin-stdlib" || n == "kotlin-reflect") },
        )
        val drift = families.mapNotNull { (label, member) ->
            val versions = ids.filter { member(it.group, it.name) }.groupBy({ it.version }, { it.name })
            if (versions.size == 1) {
                logger.lifecycle("$label aligned at ${versions.keys.single()} (${versions.values.single().size} modules)")
                null
            } else {
                "$label: " + versions.entries.joinToString("; ") { (v, names) -> "$v -> ${names.sorted()}" }
            }
        }
        check(drift.isEmpty() && reactorDrift.isEmpty()) {
            "Dependency families must resolve to ONE version each on the runtime classpath, and Reactor modules " +
                "to the reactor-bom's versions — " + (drift + reactorDrift).joinToString(" | ")
        }
    }
}
tasks.named("check") { dependsOn(checkDependencyAlignment) }

// Seeds a THROWAWAY store for the browser suite (`e2e/`, `core/src/test/kotlin/SeedStore.kt`):
// `./gradlew :core:seedStore --args="<store URL>"`. The suite's global setup runs it against its own store project
// (`anubis-e2e`, port 25441), never the real store. It reuses the test runtime classpath, so it adds no dependency.
tasks.register<JavaExec>("seedStore") {
    group = "verification"
    description = "Keeps the seeded runs in a throwaway store (arg: store URL); for e2e/ only."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("ch.nokillswit.anubis.SeedStoreKt")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

// Rewrites the golden measurements (`fixtures/expected`, `core/src/test/kotlin/Goldens.kt`, `fixtures/README.md`):
// `./gradlew :core:updateGoldens` rewrites every golden, `--args="<check>/<repo> ..."` adds or rewrites those. It reuses the test
// runtime classpath, so it adds no dependency; review the diff it leaves.
tasks.register<JavaExec>("updateGoldens") {
    group = "verification"
    description = "Rewrites fixtures/expected from what the checks measure on the fixture repos (args: <check>/<repo> ... to add)."
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("ch.nokillswit.anubis.UpdateGoldensKt")
    systemProperty("repo.root", rootDir.absolutePath)
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
