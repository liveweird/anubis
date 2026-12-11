package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ImageReference
import ch.nokillswit.anubis.checks.ImageReferences
import ch.nokillswit.anubis.registry.HubImage
import kotlin.test.Test
import kotlin.test.assertEquals

/** An image reference read as text: Docker Hub or not, the tag it names, and whether a digest pins it. */
class ImageReferencesTest {
    private val digest = "sha256:${"0123456789abcdef".repeat(4)}"

    private fun hub(namespace: String, name: String, tag: String, pinned: Boolean = false) =
        ImageReference.OnHub(HubImage(namespace, name), tag, pinned)

    @Test
    fun `a reference with no host, docker io or index docker io is Docker Hub, an official image under library`() {
        assertEquals(hub("library", "node", "latest"), ImageReferences.parse("node"))
        assertEquals(hub("library", "node", "24-alpine"), ImageReferences.parse("node:24-alpine"))
        assertEquals(hub("library", "node", "24-alpine", pinned = true), ImageReferences.parse("node:24-alpine@$digest"))
        assertEquals(hub("library", "eclipse-temurin", "21.0.13_9-jdk-noble"), ImageReferences.parse("eclipse-temurin:21.0.13_9-jdk-noble"))
        assertEquals(hub("wiremock", "wiremock", "3.13.2"), ImageReferences.parse("wiremock/wiremock:3.13.2"))
        assertEquals(hub("wiremock", "wiremock", "latest"), ImageReferences.parse("wiremock/wiremock"))
        assertEquals(hub("library", "node", "24"), ImageReferences.parse("docker.io/library/node:24"))
        assertEquals(hub("library", "node", "24"), ImageReferences.parse("index.docker.io/node:24"))
        assertEquals(hub("wiremock", "wiremock", "3", pinned = true), ImageReferences.parse("docker.io/wiremock/wiremock:3@$digest"))
        assertEquals(hub("library", "a.b", "1"), ImageReferences.parse("a.b:1"))
        assertEquals(hub("library", "node", ""), ImageReferences.parse("node:"))
    }

    @Test
    fun `a digest pins only when it is a sha256 one, and a digest with no tag names no version`() {
        assertEquals(false, ImageReferences.parse("node:24@sha256:abc").pinned)
        assertEquals(false, ImageReferences.parse("node:24@").pinned)
        assertEquals(false, ImageReferences.parse("node:24@sha512:${"a".repeat(128)}").pinned)
        val noTag = { pinned: Boolean -> ImageReference.Elsewhere("a digest with no tag names no version", pinned) }
        assertEquals(noTag(true), ImageReferences.parse("node@$digest"))
        assertEquals(noTag(false), ImageReferences.parse("node@x"))
    }

    @Test
    fun `any other registry is never asked, and a path that is not a repository is none`() {
        val other = { host: String -> ImageReference.Elsewhere("a registry other than Docker Hub ($host) is not measured", pinned = false) }
        assertEquals(other("ghcr.io"), ImageReferences.parse("ghcr.io/org/app:1"))
        assertEquals(other("localhost:5000"), ImageReferences.parse("localhost:5000/app"))
        assertEquals(other("localhost"), ImageReferences.parse("localhost/app:1"))
        assertEquals(other("registry.example.com:5000"), ImageReferences.parse("registry.example.com:5000/a/b:1"))
        assertEquals(other("docker.io.evil.test"), ImageReferences.parse("docker.io.evil.test/library/node:24"))
        assertEquals(other("?"), ImageReferences.parse("exa\"mple.com/x:1"))
        assertEquals(
            ImageReference.Elsewhere("the reference is not a Docker Hub repository name", pinned = false),
            ImageReferences.parse("a/b/c:1"),
        )
        assertEquals(
            ImageReference.Elsewhere("the reference is not a Docker Hub repository name", pinned = false),
            ImageReferences.parse("docker.io/a/b/c:1"),
        )
    }

    @Test
    fun `a registry host is compared in any case, a repository name is not`() {
        assertEquals(hub("library", "node", "24"), ImageReferences.parse("Docker.IO/library/node:24"))
        assertEquals(hub("library", "node", "24"), ImageReferences.parse("INDEX.DOCKER.IO/node:24"))
        assertEquals(hub("wiremock", "wiremock", "3", pinned = true), ImageReferences.parse("Docker.Io/wiremock/wiremock:3@$digest"))
        assertEquals(
            ImageReference.Elsewhere("a registry other than Docker Hub (Docker.IO.evil.test) is not measured", pinned = false),
            ImageReferences.parse("Docker.IO.evil.test/library/node:24"),
        )
    }
}
