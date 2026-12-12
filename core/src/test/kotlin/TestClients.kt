package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.engine.Clients
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.registry.ImageRegistry
import ch.nokillswit.anubis.registry.MavenRepository
import ch.nokillswit.anubis.registry.NpmRegistry

/** The catalog's outside clients as fakes, each replaceable by the one a test needs. */
internal fun testClients(
    github: GitHub = FakeGitHub(),
    maven: MavenRepository = FakeMavenRepository(),
    npm: NpmRegistry = FakeNpmRegistry(),
    images: ImageRegistry = FakeImageRegistry(),
    artifacts: CiArtifacts = FakeArtifacts(),
) = Clients(github, maven, npm, images, artifacts)
