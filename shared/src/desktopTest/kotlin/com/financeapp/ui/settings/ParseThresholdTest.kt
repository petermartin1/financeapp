package com.financeapp.ui.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ParseThresholdTest {
    @Test
    fun `dollar amounts parse to cents`() {
        assertEquals(250_00L, parseThresholdCents("250"))
        assertEquals(250_50L, parseThresholdCents("$250.5"))
        assertEquals(1_234_05L, parseThresholdCents("1,234.05"))
        assertEquals(0L, parseThresholdCents("0"))
    }

    @Test
    fun `junk is rejected`() {
        assertNull(parseThresholdCents(""))
        assertNull(parseThresholdCents("-5"))
        assertNull(parseThresholdCents("1.234"))
        assertNull(parseThresholdCents("abc"))
    }
}
