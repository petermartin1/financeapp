package com.financeapp.security.vault

import kotlin.test.*

class PasswordStrengthTest {

    @Test
    fun `rejects short passwords`() {
        assertFalse(PasswordStrength.evaluate("Ab1!xyz".toCharArray()).acceptable) // 7 chars
    }

    @Test
    fun `accepts a 12+ character mixed password`() {
        assertTrue(PasswordStrength.evaluate("Tr0ub4dour!xQ".toCharArray()).acceptable)
    }

    @Test
    fun `accepts a four-word passphrase even if each word is simple`() {
        assertTrue(PasswordStrength.evaluate("correct horse battery staple".toCharArray()).acceptable)
    }

    @Test
    fun `rejects a long but trivially repetitive password`() {
        assertFalse(PasswordStrength.evaluate("aaaaaaaaaaaaaa".toCharArray()).acceptable)
    }

    @Test
    fun `rejects a common password`() {
        assertFalse(PasswordStrength.evaluate("password1234".toCharArray()).acceptable)
    }

    // --- TODO 0.52 ---

    @Test
    fun `rejects a passphrase that repeats one word`() {
        assertFalse(PasswordStrength.evaluate("abc abc abc abc".toCharArray()).acceptable)
    }

    @Test
    fun `rejects a short chunk repeated to length`() {
        assertFalse(PasswordStrength.evaluate("abc1abc1abc1abc1".toCharArray()).acceptable)
    }

    @Test
    fun `a passphrase needs four different words`() {
        assertFalse(PasswordStrength.evaluate("cat dog cat dog".toCharArray()).acceptable)
        assertTrue(PasswordStrength.evaluate("cat dog owl elk".toCharArray()).acceptable)
    }
}
