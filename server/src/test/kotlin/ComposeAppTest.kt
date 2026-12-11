package ch.nokillswit.anubis.server

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The report app's image and compose file (M3-2b S11) and the schedule's runner stage (M1-2b): the Dockerfile's external base images
 * are pinned by digest and agree with the toolchain pins, `runtime` (the app) is its last stage and the compose file's target; the
 * compose file publishes the https connector on the host's loopback and nothing else, gives the passwords as the fixed local values
 * of the family's way (no password file), sets only variables [AppConfig] reads, and what it sets, resolved with its defaults, is a
 * configuration [AppConfig.fromEnv] accepts that the committed sign-in opens.
 */
class ComposeAppTest {
    private val repo = File(System.getProperty("repo.root"))
    private val dockerfile = repo.resolve("Dockerfile").readLines()
    private val dockerignore = repo.resolve(".dockerignore").readLines().map { it.trim() }
    private val compose = repo.resolve("ops/app/compose.yaml").readLines().filterNot { it.trimStart().startsWith("#") }

    /** The stage names, in order, and the images the FROM lines name (a stage's own name is not an image). */
    private val stages = dockerfile.filter { it.startsWith("FROM ") }.map { it.substringAfterLast(" AS ") }
    private val externalImages = dockerfile.filter { it.startsWith("FROM ") }.map { it.removePrefix("FROM ").substringBefore(" ") }
        .filter { it.substringBefore("@") !in stages }

    /** The lines of the Dockerfile from the stage's FROM line to the next one, comments left out. */
    private fun stage(name: String): List<String> {
        val start = dockerfile.indexOfFirst { it.startsWith("FROM ") && it.endsWith(" AS $name") }
        assertTrue(start >= 0, "no stage $name")
        return dockerfile.drop(start).let { rest -> listOf(rest.first()) + rest.drop(1).takeWhile { !it.startsWith("FROM ") } }
            .filterNot { it.startsWith("#") || it.isBlank() }
    }

    /** The lines of the block under the key [key] at [indent] spaces, up to the next line indented that much or less. */
    private fun block(key: String, indent: Int): List<String> {
        val start = compose.indexOfFirst { it == " ".repeat(indent) + "$key:" }
        assertTrue(start >= 0, "$key: is not in the compose file at indent $indent")
        return compose.drop(start + 1).takeWhile { it.isBlank() || it.length - it.trimStart().length > indent }.filter { it.isNotBlank() }
    }

    private fun environment(): Map<String, String> = block("environment", 4).associate {
        val (name, value) = it.trim().split(": ", limit = 2)
        name to value.trim('"')
    }

    /** The environment as compose resolves it with nothing exported: every `${NAME:-default}` takes its default. */
    private fun resolved(): Map<String, String> =
        environment().mapValues { (_, value) -> Regex("""\$\{[A-Z_]+:-([^}]*)}""").replace(value) { it.groupValues[1] } }

    @Test
    fun `every external base image of the Dockerfile is pinned by digest, and the stages are the six we know`() {
        assertEquals(listOf("web", "server", "cli", "base", "runner", "runtime"), stages)
        assertEquals(listOf("web", "server", "base"), stages.filter { name -> stage(name).first().let { "@sha256:" in it } })
        dockerfile.filter { it.startsWith("FROM ") && it.substringAfter("FROM ").substringBefore(" ").contains("@") }.forEach {
            assertTrue(Regex("""FROM \S+:\S+@sha256:[0-9a-f]{64} AS \w+""").matches(it), "pin $it by tag and digest")
        }
        assertEquals(3, externalImages.size, "the node, JDK and JRE images are the only external ones")
        assertEquals("FROM server AS cli", stage("cli").first())
        assertEquals("FROM base AS runner", stage("runner").first())
        assertEquals("FROM base AS runtime", stage("runtime").first())
        assertEquals("runtime", stages.last(), "the app is the default target")
    }

    @Test
    fun `the Dockerfile names no frontend image by tag, and every external image it uses is by digest`() {
        assertTrue(dockerfile.none { Regex("""^\s*#\s*syntax\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(it) }, "a # syntax= line")
        // Every image a Dockerfile can pull: FROM, and COPY/RUN --from=<image>; a stage's own name is not an image.
        val reference = Regex("""--(?:from|mount=[^ ]*from)=([^\s,]+)""")
        val flags = dockerfile.flatMap { line -> reference.findAll(line).map { it.groupValues[1] }.toList() }
        (externalImages + flags.filter { it !in stages }).forEach { assertTrue("@sha256:" in it, "$it is not pinned by digest") }
    }

    @Test
    fun `the build context leaves out environment and local files, wherever they sit`() {
        listOf("**/.env*", "**/*.local").forEach { assertTrue(it in dockerignore, "$it is not in .dockerignore") }
    }

    @Test
    fun `the Dockerfile's Node and JDK tags are the toolchain pins`() {
        val mise = repo.resolve("mise.toml").readText()
        val node = Regex("""node = "([^"]+)"""").find(mise)!!.groupValues[1]
        assertEquals(node, repo.resolve(".nvmrc").readText().trim())
        val java = Regex("""java = "temurin-([^"]+)\.0\.LTS"""").find(mise)!!.groupValues[1] // 21.0.13.1+2
        val images = externalImages.map { it.substringBefore("@") }
        val temurin = "eclipse-temurin:${java.replace('+', '_')}"
        assertEquals(listOf("node:$node-alpine", "$temurin-jdk-noble", "$temurin-jre-noble"), images)
        val ci = repo.resolve(".github/workflows/ci.yml").readText()
        // setup-java takes three components: `21.0.13` resolves the newest 21.0.13 build, a respin (21.0.13.1+2) included.
        val ciJava = java.substringBefore('+').split('.').take(3).joinToString(".")
        assertTrue("java-version: $ciJava\n" in ci, "ci.yml compiles on the same JDK")
    }

    @Test
    fun `the app image runs a plain user, serves the built web app and checks the plain connector`() {
        val runtime = stage("runtime").joinToString("\n")
        assertTrue(Regex("(?m)^USER 10001$").containsMatchIn(runtime), "a fixed non-root uid")
        assertTrue("ENV WEB_STATIC_DIR=/app/web" in runtime)
        assertTrue("COPY --from=web /web/dist web" in runtime)
        assertTrue("COPY --from=server /src/server/build/install/server/ ./" in runtime)
        val tls = stage("runtime").indexOf("RUN mkdir -p /run/tls && chown 10001:10001 /run/tls && chmod 0700 /run/tls")
        val user = stage("runtime").indexOf("USER 10001")
        assertTrue(tls in 0 until user, "the keystore volume's mount point is the user's, made before USER")
        assertTrue("""ENTRYPOINT ["/app/bin/server"]""" in runtime)
        assertTrue("http://127.0.0.1:8080/api/v1/health" in runtime, "the health check is the plain connector's")
        val server = stage("server").joinToString("\n")
        assertTrue("./gradlew --dependency-verification strict :server:installDist --no-daemon" in server, "strict verification stays on")
        assertTrue("npm ci --legacy-peer-deps" in stage("web").joinToString("\n"))
    }

    @Test
    fun `the base stage holds what the app and the runner share, the user included`() {
        val base = stage("base").joinToString("\n")
        assertTrue("--only-upgrade" in base && "dpkg --compare-versions" in base, "the security floors")
        assertTrue("WORKDIR /app" in base)
        assertTrue("ENV MALLOC_ARENA_MAX=2" in base)
        assertTrue("groupadd --system --gid 10001 anubis" in base && "useradd --system --uid 10001" in base)
        assertTrue("USER" !in base && "git" !in base, "the base stage sets no user and installs no extra tool")
        listOf("runner", "runtime").forEach { assertFalse("groupadd" in stage(it).joinToString("\n"), "$it takes the user from base") }
    }

    @Test
    fun `the runner stage is the cli distribution, git and the loop, run by a plain user, with no health check`() {
        val runner = stage("runner")
        val text = runner.joinToString("\n")
        assertTrue(
            "RUN apt-get -o APT::Update::Error-Mode=any update && apt-get install -y --no-install-recommends git && " +
                "rm -rf /var/lib/apt/lists/*" in runner,
            "git comes from apt, the index failing loudly",
        )
        assertTrue("COPY --from=cli /src/cli/build/install/anubis/ ./" in runner)
        assertTrue("COPY --chmod=0755 ops/schedule/anubis-due /app/anubis-due" in runner)
        assertTrue("RUN mkdir -p /var/lib/anubis/workspace && chmod 1777 /var/lib/anubis/workspace" in runner)
        assertTrue("USER 10001" in runner)
        assertEquals("""ENTRYPOINT ["/app/anubis-due"]""", runner.last())
        assertFalse("HEALTHCHECK" in text, "the loop has no port to ask")
        val cli = stage("cli").joinToString("\n")
        assertTrue("COPY cli/src/ cli/src/" in cli)
        assertTrue("./gradlew --dependency-verification strict :cli:installDist --no-daemon" in cli, "strict verification stays on")
    }

    @Test
    fun `the build context keeps the runner's loop and leaves the rest of ops and the tests out`() {
        assertTrue("cli/src/test/" in dockerignore && "cli/src/" !in dockerignore, "the cli sources are a COPY's input, its tests are not")
        assertTrue("core/src/test/" in dockerignore && "server/src/test/" in dockerignore)
        val ops = dockerignore.indexOf("ops/")
        val loop = dockerignore.indexOf("!ops/schedule/anubis-due")
        assertTrue(ops >= 0 && loop == ops + 2, "ops/ is out except the loop (a comment between)")
        assertTrue(repo.resolve("ops/schedule/anubis-due").isFile, "the file the runner stage copies")
    }

    @Test
    fun `the app's compose file builds the runtime target`() {
        assertEquals(
            listOf(
                "context: ../..", "dockerfile: Dockerfile", "target: runtime", "args:",
                "ANUBIS_VERSION: \${ANUBIS_APP_VERSION:-unknown}", "ANUBIS_REVISION: \${ANUBIS_APP_REVISION:-unknown}",
                "ANUBIS_DIRTY: \${ANUBIS_APP_DIRTY:-unknown}",
            ),
            block("build", 4).map { it.trim() },
        )
        assertTrue("runtime" in stages)
    }

    @Test
    fun `both images carry the release, the commit and the dirty flag as labels, set after every RUN so a new commit busts no layer`() {
        listOf("runner", "runtime").forEach { name ->
            val lines = stage(name)
            val arguments = listOf("ARG ANUBIS_VERSION=unknown", "ARG ANUBIS_REVISION=unknown", "ARG ANUBIS_DIRTY=unknown")
            arguments.forEach { assertTrue(it in lines, "$name has $it") }
            val label = lines.indexOf("LABEL org.opencontainers.image.version=\$ANUBIS_VERSION \\")
            assertTrue(label >= 0, "$name labels the version, over the base image's own")
            assertEquals("org.opencontainers.image.revision=\$ANUBIS_REVISION \\", lines[label + 1].trim(), "$name labels the revision")
            assertEquals("ch.nokillswit.anubis.dirty=\$ANUBIS_DIRTY", lines[label + 2].trim(), "$name labels the dirty flag")
            assertEquals(3, lines.count { it.startsWith("ARG ") }, "$name declares the three arguments once")
            val lastRun = lines.indexOfLast { it.startsWith("RUN ") }
            assertTrue(lastRun < lines.indexOf(arguments[0]), "$name's arguments come after its last RUN")
        }
        assertTrue(stage("base").none { it.startsWith("ARG ") || it.startsWith("LABEL ") }, "the shared base carries neither")
    }

    @Test
    fun `the compose file publishes the https connector on the host's loopback and nothing else`() {
        assertEquals(listOf("- \"127.0.0.1:\${ANUBIS_APP_PORT:-8491}:8443\""), block("ports", 4).map { it.trim() })
        val text = compose.joinToString("\n")
        listOf("expose:", "network_mode", "privileged", "pid:", "ipc:", "devices:").forEach {
            assertFalse(it in text, "the compose file has no $it")
        }
    }

    @Test
    fun `the compose file hardens the container and keeps the single-label store name away from search domains`() {
        val text = compose.joinToString("\n")
        assertTrue("    read_only: true" in text)
        assertEquals(listOf("- ALL"), block("cap_drop", 4).map { it.trim() })
        assertEquals(listOf("- no-new-privileges:true"), block("security_opt", 4).map { it.trim() })
        assertEquals(listOf("- /tmp:size=64m"), block("tmpfs", 4).map { it.trim() })
        assertEquals(listOf("- ."), block("dns_search", 4).map { it.trim() })
        assertEquals(listOf("- ndots:0"), block("dns_opt", 4).map { it.trim() })
        assertTrue("    mem_limit: 512m" in text)
        assertTrue("    pids_limit: 256" in text)
        assertFalse(Regex("(?m)^\\s+user:").containsMatchIn(text), "the container runs as the image's user 10001, not a host uid")
        assertTrue(Regex("""test: \["CMD", "curl", "-fsS", "http://127\.0\.0\.1:8080/api/v1/health"]""").containsMatchIn(text))
    }

    @Test
    fun `the container's log is bounded`() {
        assertEquals(
            listOf("driver: json-file", "options:", "max-size: \"10m\"", "max-file: \"3\""),
            block("logging", 4).map { it.trim() },
        )
    }

    @Test
    fun `the compose file joins the store's network as an external one`() {
        val network = block("networks", 0)
        assertTrue("    name: \${ANUBIS_STORE_PROJECT:-anubis}_default" in network, network.toString())
        assertTrue("    external: true" in network, network.toString())
    }

    @Test
    fun `the passwords are fixed local values as in the siblings, and no password file is mounted`() {
        val env = environment()
        assertEquals("anubis_report", env.getValue(AppConfig.REPORT_PASSWORD), "the literal scripts/app.sh gives the role")
        assertEquals("\${${AppConfig.PASSWORD}:-changeme}", env.getValue(AppConfig.PASSWORD))
        assertEquals("\${${AppConfig.EMAIL}:-admin@anubis.local}", env.getValue(AppConfig.EMAIL))
        assertTrue(env.keys.none { it.endsWith("_FILE") }, "no variable names a file")
        assertEquals("changeit", env.getValue(AppConfig.TLS_KEYSTORE_PASSWORD), "the keystore's fixed PKCS#12 password")
    }

    @Test
    fun `the keystore is the one read-only volume, made by the script, and nothing is mounted from the host`() {
        val mounts = block("volumes", 4).map { it.trim() }
        assertEquals(listOf("- type: volume", "source: tls", "target: /run/tls", "read_only: true"), mounts, "one read-only volume")
        assertTrue(compose.none { "/run/secrets" in it || "\${ANUBIS_APP_HOST_" in it }, "nothing comes from the host's files")
        val tls = block("volumes", 0).map { it.trim() }
        assertEquals(listOf("tls:", "name: \${ANUBIS_APP_TLS_VOLUME:?scripts/app.sh sets it}", "external: true"), tls, "made by the script")
    }

    @Test
    fun `the compose file sets only variables the app reads, and the app accepts what it sets`() {
        val env = environment()
        val known = setOf(
            AppConfig.STORE_URL, AppConfig.REPORT_PASSWORD, AppConfig.EMAIL, AppConfig.PASSWORD, AppConfig.HTTP_PORT,
            AppConfig.TLS_PORT, AppConfig.TLS_HOST, AppConfig.TLS_KEYSTORE, AppConfig.TLS_KEYSTORE_PASSWORD, AppConfig.WEB_STATIC_DIR,
        )
        assertEquals(known, env.keys)
        // The container's keystore path is under the mount's target.
        val targets = block("volumes", 4).filter { it.trim().startsWith("target:") }.map { it.substringAfter("target:").trim() }
        assertTrue(env.getValue(AppConfig.TLS_KEYSTORE).startsWith(targets.single { it == "/run/tls" } + "/"))

        val config = AppConfig.fromEnv(resolved())
        assertEquals("jdbc:postgresql://postgres:5432/anubis", config.storeUrl.jdbc)
        assertEquals("anubis_report", config.reportPassword)
        assertEquals(8080, config.httpPort)
        assertEquals(8443, config.tls?.port)
        assertEquals("0.0.0.0", config.tls?.host, "the container's own interface; the published port is loopback-only")
        assertEquals("/app/web", config.webStaticDir.toString())
    }

    @Test
    fun `the compose file's defaults sign in`() {
        val config = AppConfig.fromEnv(resolved())

        assertEquals(Credentials.VALID, config.account.check("admin@anubis.local", AppConfig.DEFAULT_APP_PASSWORD))
        assertEquals("admin@anubis.local", config.email)
        assertEquals("changeme", AppConfig.DEFAULT_APP_PASSWORD)
    }
}
