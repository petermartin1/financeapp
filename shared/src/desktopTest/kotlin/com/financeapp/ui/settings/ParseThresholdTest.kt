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

    @Test
    fun billWindowAcceptsWholeDaysFromOneToSixty() {
        kotlin.test.assertEquals(1, parseBillWindowDays("1"))
        kotlin.test.assertEquals(14, parseBillWindowDays(" 14 "))
        kotlin.test.assertEquals(60, parseBillWindowDays("60"))
        listOf("", "0", "61", "-3", "7.5", "abc", "1000", "007x").forEach {
            kotlin.test.assertNull(parseBillWindowDays(it), "accepted '$it'")
        }
    }
}
