package ch.nokillswit.anubis.server

import com.atlassian.oai.validator.OpenApiInteractionValidator
import com.atlassian.oai.validator.model.SimpleRequest
import com.atlassian.oai.validator.model.SimpleResponse
import com.atlassian.oai.validator.report.LevelResolver
import com.atlassian.oai.validator.report.SimpleValidationReportFormat
import com.atlassian.oai.validator.report.ValidationReport
import com.atlassian.oai.validator.schema.ValidationConfiguration
import io.ktor.client.call.save
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.statement.bodyAsText
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.parser.OpenAPIV3Parser
import io.swagger.v3.parser.core.models.ParseOptions

/**
 * Entries of the validator's compiled-schema cache (the library default is 100). Each entry holds a compiled schema WITH a copy of
 * every `components/schemas` definition injected for `$ref` resolution, so a small cache keeps a test fork's heap low (Hammurabi
 * measured 20 as the smallest size within half a second of the default's validate time).
 */
private const val SCHEMA_CACHE_ENTRIES = 20

/**
 * Runtime OpenAPI conformance (Hammurabi's, ported): the [OpenApiConformance] client plugin, installed by [testClientDefaults],
 * validates each `/api/` interaction the tests produce against `openapi/documentation.yaml` and fails the exercising test on drift:
 * undeclared endpoints, methods and status codes, response bodies that do not match their declared schema, wrong content types.
 *
 * Scope: the response side is fully validated. Request-side validation is ignored except the two routing signals ([LevelResolver]
 * below): a request to a path or method not in the spec is an error (it catches undocumented endpoints), but deliberately malformed
 * payloads and missing bearer tokens, which tests send to assert 400 and 401, are not flagged; the error responses they provoke
 * are still validated against `ProblemDetail`. Non-`/api/` paths are skipped. A test that probes an endpoint the spec does not
 * declare uses the test host's plain client, which has no plugin. `-Dopenapi.conformance=fail|warn|off` (default `fail`; `warn`
 * prints instead of throwing, for one-shot drift triage).
 *
 * The spec is fed to the validator relabeled as OpenAPI 3.0.3 (in memory only; the committed file stays 3.1 for `web`'s
 * openapi-typescript): swagger-request-validator's 3.1 handling is unreliable and the document uses only 3.0-style constructs,
 * pinned by [OpenApiSpecTest]'s 3.0-compat guard.
 */
object OpenApiSpec {
    /** The committed spec text, 3.1-labeled: what [OpenApiSpecTest]'s guards assert on. */
    val rawYaml: String by lazy {
        checkNotNull(OpenApiSpec::class.java.classLoader.getResource("openapi/documentation.yaml")) {
            "openapi/documentation.yaml not on the test classpath"
        }.readText()
    }

    /** The in-memory 3.0.3 relabel fed to the validator and the parser. */
    val validatorYaml: String by lazy {
        rawYaml.replaceFirst("openapi: 3.1.0", "openapi: 3.0.3")
            .also { check(it != rawYaml) { "expected 'openapi: 3.1.0' as the spec's version line" } }
    }

    /** The parsed swagger model, for the static sanity tests. */
    val parsed: OpenAPI by lazy {
        val result = OpenAPIV3Parser().readContents(validatorYaml, null, ParseOptions().apply { isResolve = true })
        checkNotNull(result.openAPI) { "spec failed to parse: ${result.messages}" }
    }

    val validator: OpenApiInteractionValidator by lazy {
        OpenApiInteractionValidator.createForInlineApiSpecification(validatorYaml)
            .withSchemaValidationConfiguration(ValidationConfiguration().setMaxCacheSize(SCHEMA_CACHE_ENTRIES))
            .withLevelResolver(
                LevelResolver.create()
                    // Ignore request-side validation (payload, parameter, security): tests probe error paths with invalid requests...
                    .withLevel("validation.request", ValidationReport.Level.IGNORE)
                    // ...but an /api/ request outside the spec is exactly the drift to hunt.
                    .withLevel("validation.request.path.missing", ValidationReport.Level.ERROR)
                    .withLevel("validation.request.operation.notAllowed", ValidationReport.Level.ERROR)
                    .withLevel("validation.response", ValidationReport.Level.ERROR)
                    .build(),
            )
            // No whitelist on purpose: fix drift in the spec or the code, never suppress it.
            .build()
    }
}

/** A Ktor client plugin validating every `/api/` request and response pair against [OpenApiSpec]; see its KDoc. */
val OpenApiConformance = createClientPlugin("OpenApiConformance") {
    on(Send) { request ->
        val call = proceed(request)
        val path = call.request.url.encodedPath
        if (!path.startsWith("/api/")) return@on call

        val saved = call.save() // buffer the body so the test can still read it after us
        val bodyText = saved.response.bodyAsText()

        val simpleRequest = SimpleRequest.Builder(call.request.method.value, path).apply {
            call.request.url.parameters.forEach { name, values -> values.forEach { withQueryParam(name, it) } }
            call.request.headers.forEach { name, values -> values.forEach { withHeader(name, it) } }
            // No request body on purpose: request-side validation is ignored (see LevelResolver).
        }.build()
        val simpleResponse = SimpleResponse.Builder(saved.response.status.value).apply {
            saved.response.headers.forEach { name, values -> values.forEach { withHeader(name, it) } }
            if (bodyText.isNotEmpty()) withBody(bodyText)
        }.build()

        val report = OpenApiSpec.validator.validate(simpleRequest, simpleResponse)
        if (report.hasErrors()) {
            val message = "OpenAPI conformance violation: ${call.request.method.value} $path -> ${saved.response.status.value}\n" +
                SimpleValidationReportFormat.getInstance().apply(report) + "\nresponse body: $bodyText"
            when (System.getProperty("openapi.conformance", "fail")) {
                "off" -> {}
                "warn" -> System.err.println(message)
                else -> throw AssertionError(message)
            }
        }
        saved
    }
}
