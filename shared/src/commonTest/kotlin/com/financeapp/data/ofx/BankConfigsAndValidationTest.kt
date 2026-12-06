package com.financeapp.data.ofx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BankConfigsTest {

    @Test
    fun `every configured bank is reached over HTTPS`() {
        assertTrue(BankConfigs.ALL_BANKS.isNotEmpty())
        BankConfigs.ALL_BANKS.forEach { assertTrue(it.ofxUrl.startsWith("https://"), it.name) }
    }

    @Test
    fun `every configured bank pin is a well-formed SHA-256 pin`() {
        BankConfigs.ALL_BANKS.flatMap { it.certificatePins }.forEach {
            assertTrue(BankConfigs.isValidCertificatePin(it), it)
        }
    }

    @Test
    fun `banks are found by their exact display name only`() {
        assertEquals("11075", BankConfigs.getByName("Alliant Credit Union")?.fiId)
        assertEquals("7776", BankConfigs.getByName("Fidelity Investments")?.fiId)
        assertNull(BankConfigs.getByName("alliant credit union"))
        assertNull(BankConfigs.getByName(""))
    }

    @Test
    fun `a pin needs the sha256 prefix, 43 base64 characters and one padding character`() {
        val body = "A".repeat(43)
        assertTrue(BankConfigs.isValidCertificatePin("sha256/$body="))
        assertTrue(BankConfigs.isValidCertificatePin("sha256/" + "+/09azAZ".repeat(5) + "abc="))
        assertFalse(BankConfigs.isValidCertificatePin("sha1/$body="))
        assertFalse(BankConfigs.isValidCertificatePin("sha256/" + "A".repeat(42) + "="))
        assertFalse(BankConfigs.isValidCertificatePin("sha256/" + "A".repeat(44) + "="))
        assertFalse(BankConfigs.isValidCertificatePin("sha256/$body"))
        assertFalse(BankConfigs.isValidCertificatePin("sha256/" + "A".repeat(42) + "-="))
    }
}

class BankInputValidationTest {

    private val nul = Char(0).toString()

    @Test
    fun `a user id up to 128 characters is accepted, one more is not`() {
        assertTrue(validateUserId("u".repeat(128)).isSuccess)
        assertIs<SecurityException>(validateUserId("u".repeat(129)).exceptionOrNull())
    }

    @Test
    fun `a blank user id is refused`() {
        assertEquals("User ID cannot be empty", validateUserId("   ").exceptionOrNull()?.message)
    }

    @Test
    fun `shell metacharacters in a user id are refused`() {
        listOf(";", "&", "|", "$", "`", "\\", "\"", "'", "<", ">", "\n", "\r", nul).forEach { c ->
            assertTrue(validateUserId("alice${c}x").isFailure, "accepted ${c.toList()}")
        }
        assertTrue(validateUserId("alice.smith-01@example_com").isSuccess)
    }

    @Test
    fun `a password must be 8 to 256 characters`() {
        assertTrue(validatePassword("12345678").isSuccess)
        assertTrue(validatePassword("p".repeat(256)).isSuccess)
        assertEquals("Password must be at least 8 characters", validatePassword("1234567").exceptionOrNull()?.message)
        assertEquals("Password exceeds maximum length", validatePassword("p".repeat(257)).exceptionOrNull()?.message)
    }

    @Test
    fun `a password may contain shell punctuation but not line breaks or NUL`() {
        assertTrue(validatePassword("pa\$\$w;rd&|<>'\"").isSuccess)
        listOf("\n", "\r", nul).forEach { c ->
            assertEquals("Password contains invalid characters", validatePassword("password${c}1").exceptionOrNull()?.message)
        }
    }

    @Test
    fun `a bank name is required and limited to safe characters`() {
        assertTrue(validateBankName("Alliant Credit Union").isSuccess)
        assertTrue(validateBankName("").isFailure)
        assertTrue(validateBankName("Bank; drop").isFailure)
        assertTrue(validateBankName("b".repeat(129)).isFailure)
    }
}
