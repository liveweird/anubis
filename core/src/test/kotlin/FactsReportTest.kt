package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.CiFacts
import ch.nokillswit.anubis.model.DocsFacts
import ch.nokillswit.anubis.model.GradleFacts
import ch.nokillswit.anubis.model.NpmPackage
import ch.nokillswit.anubis.model.RepoFacts
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.report.FactsReport
import kotlin.test.Test
import kotlin.test.assertEquals

class FactsReportTest {
    @Test
    fun `the facts report names each lockfile, count and flag, and sorts traits and languages by name`() {
        val facts = RepoFacts(
            traits = setOf(Trait.VITE, Trait.NPM, Trait.KOTLIN, Trait.DOCKER, Trait.COMPOSE),
            languages = mapOf(Trait.TYPESCRIPT to 7, Trait.KOTLIN to 12),
            gradle = GradleFacts(listOf(".", "core"), null),
            npm = listOf(NpmPackage("web", "package-lock.json", listOf("react", "vite")), NpmPackage("e2e", null, emptyList())),
            openApiSpecs = listOf("a.yaml", "b.yaml"),
            e2e = listOf("web"),
            docs = DocsFacts(claudeMd = false, readme = true, claudeDocs = listOf("a.md", "b.md"), markdownFiles = 9),
            ci = CiFacts(listOf("ci.yml", "release.yml"), budgets = false, dependabot = true),
            dockerfiles = listOf("Dockerfile", "e2e/app.dockerfile"),
            composeFiles = listOf("compose.yaml", "e2e/compose.sso.yaml"),
        )
        assertEquals(
            """
            flow  facts
              traits    compose, docker, kotlin, npm, vite
              languages kotlin 12, typescript 7
              gradle    modules ., core; version catalog none
              npm       web (lockfile package-lock.json, 2 dependencies), e2e (lockfile none, 0 dependencies)
              openapi   a.yaml, b.yaml
              e2e       web
              docs      CLAUDE.md no, README.md yes, .claude/docs a.md, b.md, 9 markdown file(s)
              ci        workflows ci.yml, release.yml; budgets no; dependabot yes
              docker    Dockerfile, e2e/app.dockerfile
              compose   compose.yaml, e2e/compose.sso.yaml

            """.trimIndent(),
            FactsReport.render(RepoRef.of("/src/flow"), facts),
        )
    }
}
