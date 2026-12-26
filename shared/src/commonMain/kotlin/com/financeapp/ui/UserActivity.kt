package com.financeapp.ui

import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.AWTEventListener

/**
 * Calls [onActivity] for every key press and mouse action in any of the app's windows. Dialogs can be
 * windows of their own, so watching only the main window's content would count typing in one as idle.
 * Returns a function that stops watching.
 */
internal fun watchUserActivity(onActivity: () -> Unit): () -> Unit {
    val listener = AWTEventListener { onActivity() }
    val toolkit = Toolkit.getDefaultToolkit()
    toolkit.addAWTEventListener(
        listener,
        AWTEvent.KEY_EVENT_MASK or AWTEvent.MOUSE_EVENT_MASK or
            AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_WHEEL_EVENT_MASK
    )
    return { toolkit.removeAWTEventListener(listener) }
}
