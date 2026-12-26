package com.financeapp.ui

import java.awt.Component
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import kotlin.test.Test
import kotlin.test.assertEquals

class UserActivityTest {

    /** Stands in for a dialog: a component that isn't part of the main window. */
    private val dialog = object : Component() {}

    // Key presses go through the same listener but need a focused window, which a headless test has not.
    private fun scroll() = dialog.dispatchEvent(
        MouseWheelEvent(dialog, MouseEvent.MOUSE_WHEEL, 0L, 0, 1, 1, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 1)
    )
    private fun moveMouse() = dialog.dispatchEvent(MouseEvent(dialog, MouseEvent.MOUSE_MOVED, 0L, 0, 1, 1, 0, false))

    @Test
    fun `mouse use outside the main window counts as activity until watching stops`() {
        var activity = 0
        val stop = watchUserActivity { activity++ }
        scroll()
        moveMouse()
        assertEquals(2, activity)

        stop()
        scroll()
        assertEquals(2, activity)
    }
}
