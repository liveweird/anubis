package ch.nokillswit.anubis.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AccountTest {
    private val account = Account.of("Owner@Anubis.test", "s3cret pass")

    @Test
    fun `the right email and password are valid`() {
        assertEquals(Credentials.VALID, account.check("Owner@Anubis.test", "s3cret pass"))
    }

    @Test
    fun `the email is compared without regard to case and padding, the password exactly`() {
        assertEquals(Credentials.VALID, account.check("  OWNER@anubis.TEST ", "s3cret pass"))
        assertEquals(Credentials.WRONG_PASSWORD, account.check("owner@anubis.test", "S3cret pass"))
        assertEquals(Credentials.WRONG_PASSWORD, account.check("owner@anubis.test", " s3cret pass"))
    }

    @Test
    fun `a wrong email is unknown whatever the password, and the right password does not rescue it`() {
        assertEquals(Credentials.UNKNOWN_EMAIL, account.check("nobody@anubis.test", "s3cret pass"))
        assertEquals(Credentials.UNKNOWN_EMAIL, account.check("nobody@anubis.test", "wrong"))
        assertEquals(Credentials.UNKNOWN_EMAIL, account.check("", ""))
    }

    @Test
    fun `an account prints no part of what it holds`() {
        val text = account.toString()

        assertFalse("s3cret" in text || "anubis" in text.lowercase(), text)
    }
}
