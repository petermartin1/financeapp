package com.financeapp.test

import com.financeapp.ui.viewModelScopeParent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/*
 * Use these instead of Dispatchers.setMain / resetMain in tests (TODO 0.69).
 *
 * Every view model launches on Dispatchers.Main, and the test Main dispatcher forwards to whatever
 * dispatcher the *current* test installed. A view model a test forgets about keeps running after
 * the test: its next resume lands on the next test's dispatcher (DashboardViewModel's month-check
 * loop made a later runTest spin forever), and a resume from Dispatchers.IO that overlaps the next
 * setMain fails that test with "Dispatchers.Main is used concurrently with setting it".
 *
 * setTestMain makes every view model created until resetTestMain a child of one job;
 * resetTestMain cancels them all and waits for them to finish before it resets Main.
 */

@Volatile
private var mainDispatcher: CoroutineDispatcher? = null

@OptIn(ExperimentalCoroutinesApi::class)
fun Dispatchers.setTestMain(dispatcher: CoroutineDispatcher) {
    viewModelScopeParent?.cancel()   // a previous test that never reset
    viewModelScopeParent = SupervisorJob()
    mainDispatcher = dispatcher
    setMain(dispatcher)
}

@OptIn(ExperimentalCoroutinesApi::class)
fun Dispatchers.resetTestMain() {
    val parent = viewModelScopeParent
    viewModelScopeParent = null
    if (parent != null) stopViewModels(parent, mainDispatcher)
    mainDispatcher = null
    resetMain()
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun stopViewModels(parent: Job, dispatcher: CoroutineDispatcher?) {
    parent.cancel()
    val scheduler = (dispatcher as? TestDispatcher)?.scheduler
    // A cancelled coroutine still has to resume once (on Main) to finish. On a test dispatcher that
    // resume is queued, so run the queue until every view-model scope has completed. A coroutine
    // blocked in a database call on Dispatchers.IO finishes when the call returns.
    val done = runBlocking {
        withTimeoutOrNull(10_000) {
            while (parent.children.any()) {
                scheduler?.runCurrent()
                delay(5)
            }
            true
        }
    }
    check(done == true) { "view-model coroutines were still running 10 s after the test ended" }
}
