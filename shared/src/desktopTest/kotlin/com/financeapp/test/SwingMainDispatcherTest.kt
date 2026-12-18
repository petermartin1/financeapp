package com.financeapp.test

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertTrue

class SwingMainDispatcherTest {
    @Test
    fun `runs coroutines on the Swing event thread, where Compose measures`() {
        val onEdt = runBlocking { withContext(SwingMainDispatcher) { SwingUtilities.isEventDispatchThread() } }
        assertTrue(onEdt, "view-model work on Main must run on the thread that composes, as in the app")
    }
}
