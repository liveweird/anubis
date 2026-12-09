// The report app's server (M3-2b, DESIGN.md §4.3): a Ktor/Netty service over :core's History read side, serving the read API
// and, later, the web app. `./gradlew :server:installDist` builds the launcher `server/build/install/server/bin/server`.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
    alias(libs.plugins.detekt)
    application
}

buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

application {
    mainClass = "ch.nokillswit.anubis.server.MainKt"
}

kotlin {
    jvmToolchain(21)
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
}

dependencies {
    constraints {
        // Security floors for transitives (the catalog notes carry the provenance): scram-client via r2dbc-postgresql (core's
        // History), and Guava via swagger-core on the test classpath (the OpenAPI request validator).
        implementation(libs.scram.client)
        implementation(libs.scram.common)
        implementation(libs.guava)
    }
    implementation(project(":core"))
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.body.limit)
    implementation(libs.ktor.server.caching.headers)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.default.headers)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.rate.limit)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.logback.classic)
    // Netty and Reactor alignment: see the `netty` and `reactor-bom` comments in gradle/libs.versions.toml (core's declarations, the
    // same platforms, so Ktor's Netty engine and the R2DBC driver's reactor-netty resolve to ONE release). Guarded by
    // checkDependencyAlignment below.
    implementation(platform(libs.netty.bom))
    implementation(platform(libs.reactor.bom))
    // kotlin-reflect rides in transitively (Ktor, Exposed) at whatever version they were built with; declaring it lets the Kotlin plugin
    // align it with the stdlib (the compile classpath would otherwise keep Ktor's 2.3.21). Guarded by checkDependencyAlignment below.
    implementation(kotlin("reflect"))
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    // The test HTTP clients negotiate application/json and application/problem+json bodies (TestApp.kt).
    testImplementation(libs.ktor.client.content.negotiation)
    // The OpenAPI conformance and spec-validation harness (OpenApiConformance.kt, OpenApiSpecTest.kt); see the catalog notes.
    testImplementation(libs.swagger.parser.v3)
    testImplementation(libs.swagger.request.validator.core)
    // The Jackson family swagger-parser brings in, pinned to one version (see the `jackson` catalog note).
    testImplementation(platform(libs.jackson.bom))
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
    // The repo root, so tests that read repo files (OpenApiSpecTest reads the declared version) do not depend on the test cwd.
    systemProperty("repo.root", rootDir.absolutePath)
    // OpenApiSpecTest pins the spec's info.version to the one Anubis version: a bump alone must re-run the tests.
    inputs.file(rootDir.resolve("build.gradle.kts")).withPropertyName("rootBuildScript")
    // SpaTest pins that the web app's page has no inline script (its CSP allows only same-origin ones): an edit alone must re-run it.
    inputs.file(rootDir.resolve("web/index.html")).withPropertyName("webIndexHtml")
    // ComposeAppTest reads the images' Dockerfile and context file (the runner's loop too) and the app's compose file, and the toolchain pins they must agree with: an edit alone re-runs it.
    inputs.file(rootDir.resolve("Dockerfile")).withPropertyName("dockerfile")
    inputs.file(rootDir.resolve(".dockerignore")).withPropertyName("dockerignore")
    inputs.file(rootDir.resolve("ops/schedule/anubis-due")).withPropertyName("dueLoop")
    inputs.file(rootDir.resolve("ops/app/compose.yaml")).withPropertyName("appCompose")
    inputs.file(rootDir.resolve("mise.toml")).withPropertyName("miseToml")
    inputs.file(rootDir.resolve(".nvmrc")).withPropertyName("nvmrc")
    inputs.file(rootDir.resolve(".github/workflows/ci.yml")).withPropertyName("ciWorkflow")
}

// Fails the build when a dependency FAMILY that must move as one resolves to several versions on the runtime classpath: the Netty
// modules (Ktor's engine and reactor-netty share them), kotlin-reflect lagging the stdlib, or a Reactor module drifting from the
// reactor-bom's release train. Core's task, ported (the catalog notes explain each pin); the test classpath is checked for Jackson.
val checkDependencyAlignment = tasks.register("checkDependencyAlignment") {
    group = "verification"
    description = "Asserts one version per aligned dependency family (Reactor: the BOM's versions) on the runtime classpath."
    val runtimeClasspath = configurations.runtimeClasspath
    val testRuntimeClasspath = configurations.testRuntimeClasspath
    doLast {
        val ids = runtimeClasspath.get().resolvedConfiguration.resolvedArtifacts.map { it.moduleVersion.id }
        val testIds = testRuntimeClasspath.get().resolvedConfiguration.resolvedArtifacts.map { it.moduleVersion.id }
        // The Reactor modules legitimately carry different version numbers as ONE release train, so they are checked against the
        // Reactor BOM's own constraints: upstream's pairing table, read off the platform node of the resolution graph.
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
        // family label -> (the artifacts it is read from, member predicate, version normalizer)
        val families = mapOf(
            "io.netty" to Triple(ids, { g: String, _: String -> g == "io.netty" }, { v: String -> v }),
            // stdlib-jdk7/jdk8 are empty relocation jars since Kotlin 1.8 — only these two matter.
            "kotlin stdlib/reflect" to Triple(
                ids,
                { g: String, n: String -> g == "org.jetbrains.kotlin" && (n == "kotlin-stdlib" || n == "kotlin-reflect") },
                { v: String -> v },
            ),
            // swagger-parser and the request validator (tests only) ride Jackson 2; the BOM keeps every module together. Since 2.22
            // jackson-annotations is versioned by MINOR only ("2.23" beside "2.23.0"), so the family compares major.minor: a patch
            // drift inside one minor is the BOM's business.
            "com.fasterxml.jackson (tests)" to Triple(
                testIds,
                { g: String, _: String -> g.startsWith("com.fasterxml.jackson") },
                { v: String -> v.split('.').take(2).joinToString(".") },
            ),
        )
        val drift = families.mapNotNull { (label, family) ->
            val (candidates, member, normalize) = family
            val versions = candidates.filter { member(it.group, it.name) }.groupBy({ normalize(it.version) }, { it.name })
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
