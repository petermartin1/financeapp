package com.financeapp.domain.reporting

import kotlin.test.Test
import kotlin.test.assertEquals

class RootCategoryTest {
    @Test
    fun `walks to the top-level ancestor`() {
        val parents = mapOf(3L to 2L, 2L to 1L)
        assertEquals(1L, rootCategoryId(3L) { parents[it] })
        assertEquals(1L, rootCategoryId(1L) { parents[it] })
    }

    @Test
    fun `a parent cycle terminates instead of looping forever`() {
        val parents = mapOf(1L to 2L, 2L to 1L)
        assertEquals(2L, rootCategoryId(1L) { parents[it] })
    }
}
