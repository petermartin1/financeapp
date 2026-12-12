package com.financeapp.test

import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TODO 0.69: a view model a test forgets about must not keep running into the next test. */
@OptIn(ExperimentalCoroutinesApi::class)
class TestMainTest {

    private fun foreverLoop(): Job = supervisedViewModelScope().launch {
        while (true) delay(60_000)   // like DashboardViewModel's month check
    }

    @Test
    fun resetTestMainStopsViewModelCoroutinesOnAStandardTestDispatcher() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setTestMain(dispatcher)
        val loop = foreverLoop()
        dispatcher.scheduler.runCurrent()
        assertTrue(loop.isActive)

        Dispatchers.resetTestMain()

        assertTrue(loop.isCompleted, "the leaked loop must be finished before Main is reset")
    }

    @Test
    fun resetTestMainStopsViewModelCoroutinesOnAnUnconfinedTestDispatcher() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        val loop = foreverLoop()
        assertTrue(loop.isActive)

        Dispatchers.resetTestMain()

        assertTrue(loop.isCompleted)
    }

    @Test
    fun aViewModelCreatedOutsideATestMainIsNotTiedToOne() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        Dispatchers.resetTestMain()
        // No parent is left behind, so a later scope is standalone (as in the app), not born cancelled.
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        val loop = foreverLoop()
        assertFalse(loop.isCancelled)
        Dispatchers.resetTestMain()
    }
}
