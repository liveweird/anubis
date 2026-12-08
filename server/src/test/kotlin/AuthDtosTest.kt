package ch.nokillswit.anubis.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthDtosTest {
    @Test
    fun `no sign-in shape prints a password or a token`() {
        val texts = listOf(
            LoginRequest("me@anubis.test", "pw-secret").toString(),
            RefreshRequest("refresh-secret").toString(),
            LogoutRequest("refresh-secret").toString(),
            LoginResponse("access-secret", 1, "refresh-secret", 2).toString(),
            TokenPair("access-secret", 1, "refresh-secret", 2).toString(),
        )

        for (text in texts) {
            assertFalse("secret" in text, text)
        }
        assertFalse("me@anubis.test" in texts[0], "the email may hold a password typed in the wrong box: ${texts[0]}")
        assertEquals("LoginRequest(email=***, password=***)", texts[0])
        assertTrue("expiresAt=1" in texts[3] && "refreshExpiresAt=2" in texts[4])
    }

    @Test
    fun `a logout without a token says so`() {
        assertEquals("LogoutRequest(refreshToken=null)", LogoutRequest().toString())
    }

    @Test
    fun `a pair becomes its response field for field`() {
        assertEquals(LoginResponse("a", 1, "r", 2), TokenPair("a", 1, "r", 2).toResponse())
    }
}
