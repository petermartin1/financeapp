package com.financeapp.test

import kotlinx.coroutines.CoroutineDispatcher
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext

/**
 * Dispatchers.Main for desktop UI tests: the Swing event thread, as in the app, where Compose also
 * composes and measures. Don't give the view models a thread of their own: the compose test rule's
 * composition dispatcher is unconfined, so collectAsState writes Compose state on whichever thread
 * the view model emitted from, and a write from another thread can change a LazyColumn's item count
 * while the UI thread measures it ("Index 3, size 3", TODO 0.72/0.73).
 */
object SwingMainDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = SwingUtilities.invokeLater(block)
}
