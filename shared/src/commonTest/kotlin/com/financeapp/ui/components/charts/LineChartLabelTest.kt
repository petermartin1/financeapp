package com.financeapp.ui.components.charts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LineChartLabelTest {
    @Test
    fun `a year of daily points draws only the labels that fit`() {
        val spacing = 800f / 364
        val step = labelStep(spacing, labelWidth = 40f)

        assertTrue(step * spacing >= 40f, "labels would overlap")
        assertTrue((step - 1) * spacing < 40f, "more labels would have fit")
    }

    @Test
    fun `every label is drawn when they all fit`() {
        assertEquals(1, labelStep(pointSpacing = 100f, labelWidth = 40f))
        assertEquals(1, labelStep(pointSpacing = 0f, labelWidth = 40f))
    }
}
