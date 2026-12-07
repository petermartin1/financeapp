package com.financeapp.security.vault

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class GcmBoxTest {

    @Test
    fun `boxes with the same bytes in different arrays are equal and hash alike`() {
        val a = GcmBox(byteArrayOf(1, 2, 3), byteArrayOf(9, 8))
        val b = GcmBox(byteArrayOf(1, 2, 3), byteArrayOf(9, 8))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }

    @Test
    fun `a different nonce or ciphertext makes boxes unequal`() {
        val a = GcmBox(byteArrayOf(1, 2, 3), byteArrayOf(9, 8))
        assertNotEquals(a, GcmBox(byteArrayOf(1, 2, 4), byteArrayOf(9, 8)))
        assertNotEquals(a, GcmBox(byteArrayOf(1, 2, 3), byteArrayOf(9, 7)))
        assertNotEquals<Any>(a, "not a box")
    }
}
