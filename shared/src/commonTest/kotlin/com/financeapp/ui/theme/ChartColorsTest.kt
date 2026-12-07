package com.financeapp.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals

class ChartColorsTest {
    @Test
    fun `category colors wrap around after twelve`() {
        assertEquals(Color(0xFF2196F3), ChartColors.forCategoryIndex(0))
        assertEquals(Color(0xFF673AB7), ChartColors.forCategoryIndex(11))
        assertEquals(Color(0xFF2196F3), ChartColors.forCategoryIndex(12))
        assertEquals(Color(0xFF4CAF50), ChartColors.forCategoryIndex(13))
    }
}
