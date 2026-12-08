package ch.nokillswit.anubis.server

import io.swagger.v3.parser.OpenAPIV3Parser
import io.swagger.v3.parser.core.models.ParseOptions
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Static sanity checks on the OpenAPI spec itself, with no server boot (Hammurabi's, ported and trimmed to what Anubis's spec has).
 * The runtime conformance validation (every test-client /api/ interaction checked against the spec) lives in [OpenApiConformance];
 * these tests pin the structural invariants that validation relies on.
 */
class OpenApiSpecTest {
    @Test
    fun `spec parses with no parser messages`() {
        val result = OpenAPIV3Parser().readContents(OpenApiSpec.validatorYaml, null, ParseOptions().apply { isResolve = true })

        assertNotNull(result.openAPI, "spec failed to parse")
        assertEquals(emptyList(), result.messages ?: emptyList(), "spec should parse without warnings or errors")
    }

    /**
     * The spec declares `openapi: 3.1.0` but is validated as 3.0.3 (the in-memory relabel in [OpenApiSpec]). That is only sound
     * while the document uses no 3.1-only construct; this guard pins it. If it fails, remove the construct (use `nullable:` and
     * the 3.0 idioms) or rework the relabel.
     */
    @Test
    fun `spec uses only 3_0-compatible constructs`() {
        val offenders = listOf(
            Regex("""type:\s*\["""),
            Regex("""\bconst:"""),
            Regex("""\bprefixItems:"""),
            Regex("""-\s+['"]?null['"]?\s*$""", RegexOption.MULTILINE),
            Regex("""\bpatternProperties:"""),
            Regex("""\bunevaluated(Properties|Items):"""),
            Regex("""\bjsonSchemaDialect:"""),
            Regex("""^webhooks:""", RegexOption.MULTILINE),
        ).mapNotNull { regex -> regex.find(OpenApiSpec.rawYaml)?.value }

        assertEquals(emptyList(), offenders, "documentation.yaml contains OpenAPI 3.1-only constructs")
    }

    @Test
    fun `every path is under api v1`() {
        val outside = OpenApiSpec.parsed.paths.keys.filterNot { it.startsWith("/api/v1/") }

        assertEquals(emptyList(), outside, "all API paths must live under /api/v1/")
    }

    @Test
    fun `every operation has a unique operationId`() {
        val ids = OpenApiSpec.parsed.paths.flatMap { (path, item) ->
            item.readOperationsMap().map { (method, op) -> Triple(path, method, op.operationId) }
        }

        assertEquals(emptyList(), ids.filter { it.third.isNullOrBlank() }.map { "${it.second} ${it.first}" }, "operations without an id")
        assertEquals(emptySet(), ids.groupBy { it.third }.filterValues { it.size > 1 }.keys, "duplicated operationIds")
    }

    @Test
    fun `every operation declares a success status and a 500`() {
        val violations = OpenApiSpec.parsed.paths.flatMap { (path, item) ->
            item.readOperationsMap().mapNotNull { (method, op) ->
                val statuses = op.responses.keys
                when {
                    statuses.none { it.startsWith("2") || it.startsWith("3") } -> "$method $path declares no 2xx/3xx response"
                    "500" !in statuses -> "$method $path declares no 500 response"
                    else -> null
                }
            }
        }

        assertEquals(emptyList(), violations)
    }

    @Test
    fun `every secured operation declares a 401`() {
        val violations = OpenApiSpec.parsed.paths.flatMap { (path, item) ->
            item.readOperationsMap().mapNotNull { (method, op) ->
                // op.security == null inherits the global bearerAuth; an explicit `security: []` parses to an empty list and is exempt.
                val secured = op.security?.isNotEmpty() ?: true
                if (secured && "401" !in op.responses.keys) "$method $path is secured but declares no 401" else null
            }
        }

        assertEquals(emptyList(), violations)
    }

    @Test
    fun `every operation that takes a body declares the cross-cutting 413`() {
        // 413 is the global body ceiling (RequestBodyLimit): every body operation can answer it.
        val violations = OpenApiSpec.parsed.paths.flatMap { (path, item) ->
            item.readOperationsMap().mapNotNull { (method, op) ->
                if (op.requestBody != null && "413" !in op.responses.keys) "$method $path takes a body but declares no 413" else null
            }
        }

        assertEquals(emptyList(), violations)
    }

    @Test
    fun `every operation declares the cross-site 403`() {
        // The cross-site guard (Sec-Fetch-Site) runs before every /api/ route, so every operation can answer it.
        val violations = OpenApiSpec.parsed.paths.flatMap { (path, item) ->
            item.readOperationsMap().mapNotNull { (method, op) ->
                if ("403" !in op.responses.keys) "$method $path declares no 403" else null
            }
        }

        assertEquals(emptyList(), violations)
    }

    @Test
    fun `spec path templates are unambiguous`() {
        val normalized = OpenApiSpec.parsed.paths.keys.groupBy { it.replace(Regex("""\{[^}]+}"""), "{}") }

        assertEquals(emptyList(), normalized.filterValues { it.size > 1 }.values.flatten(), "templates that differ only in parameter names")
    }

    /** `info.version` mirrors the one Anubis version (the root build script's `version =`): every release bumps both. */
    @Test
    fun `spec info version equals the Anubis version`() {
        val script = File(System.getProperty("repo.root") ?: "..", "build.gradle.kts")
        assertTrue(script.isFile, "${script.absolutePath} not found")
        val declared = Regex("""^version = "([^"]+)"""", RegexOption.MULTILINE).find(script.readText())?.groupValues?.get(1)

        assertNotNull(declared, "the version line was not found in the root build script")
        assertEquals(declared, OpenApiSpec.parsed.info.version, "documentation.yaml info.version must equal the Anubis version")
    }
}
