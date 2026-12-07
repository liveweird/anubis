package ch.nokillswit.anubis

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Testcontainers Postgres and the store's compose Postgres must be the SAME bytes (Hammurabi's pin test, ported). The tag alone
 * is mutable; the digest selects the bytes, so the test asserts the full `image:` reference matches, not just the version.
 */
class StoreImagePinTest {
    private val compose = File(System.getProperty("repo.root"), "ops/postgres/compose.yaml")

    @Test
    fun `the Testcontainers postgres image is the one the store's compose file pins`() {
        assertTrue(compose.exists(), "${compose.path} not found")
        val image = Regex("""image:\s*(postgres:\S+)""").find(compose.readText())?.groupValues?.get(1)
        assertTrue(image != null && "@sha256:" in image, "the compose file must pin a postgres image by digest: $image")
        assertEquals(image, PostgresTestSupport.IMAGE)
    }
}
