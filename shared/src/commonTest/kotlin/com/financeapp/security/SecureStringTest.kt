package com.financeapp.security

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SecureStringTest {

    private val nul = Char(0)

    @Test
    fun `changing the array returned by value does not change the stored secret`() {
        val secret = SecureString("hunter2")
        val copy = secret.value
        copy.fill('x')
        assertEquals("hunter2", secret.toUnsafeString())
    }

    @Test
    fun `zeroing the caller's source array after construction does not wipe the secret`() {
        val source = charArrayOf('p', 'i', 'n')
        val secret = SecureString(source)
        source.fill(nul)
        assertEquals("pin", secret.toUnsafeString())
    }

    @Test
    fun `every accessor refuses to read a cleared secret`() {
        val secret = SecureString("token")
        secret.clear()
        assertFailsWith<IllegalStateException> { secret.value }
        assertFailsWith<IllegalStateException> { secret.length }
        assertFailsWith<IllegalStateException> { secret.isEmpty }
        assertFailsWith<IllegalStateException> { secret.toUnsafeString() }
    }

    @Test
    fun `close clears the secret like clear does`() {
        val secret = SecureString("token")
        secret.close()
        assertFailsWith<IllegalStateException> { secret.toUnsafeString() }
    }

    @Test
    fun `use hands the block the secret and then wipes both the copy and the secret`() {
        val secret = SecureString("s3cret")
        var seen = ""
        var handed: CharArray? = null
        val result = secret.use { chars ->
            seen = String(chars)
            handed = chars
            chars.size
        }
        assertEquals("s3cret", seen)
        assertEquals(6, result)
        assertTrue(handed!!.all { it == nul }, "the copy given to the block must be zeroed afterwards")
        assertFailsWith<IllegalStateException> { secret.toUnsafeString() }
    }

    @Test
    fun `use still wipes the secret when the block throws`() {
        val secret = SecureString("s3cret")
        var handed: CharArray? = null
        assertFailsWith<IllegalArgumentException> {
            secret.use { chars ->
                handed = chars
                throw IllegalArgumentException("boom")
            }
        }
        assertTrue(handed!!.all { it == nul })
        assertFailsWith<IllegalStateException> { secret.value }
    }

    @Test
    fun `clearing twice is harmless`() {
        val secret = SecureString("x")
        secret.clear()
        secret.clear()
        assertFailsWith<IllegalStateException> { secret.length }
    }

    @Test
    fun `an empty secret reports length zero and isEmpty`() {
        val empty = SecureString.empty()
        assertEquals(0, empty.length)
        assertTrue(empty.isEmpty)
        assertEquals("", empty.toUnsafeString())
    }

    @Test
    fun `length counts characters, including accented ones`() {
        val secret = SecureString.fromString("pässwörd")
        assertEquals(8, secret.length)
        assertEquals(false, secret.isEmpty)
    }
}
