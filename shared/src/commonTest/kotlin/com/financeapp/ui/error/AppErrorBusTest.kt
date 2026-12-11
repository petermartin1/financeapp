package com.financeapp.ui.error

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AppErrorBusTest {

    private val logged = mutableListOf<String>()

    @BeforeTest fun setUp() { CrashLog.sink = { logged += it } }
    @AfterTest fun tearDown() { CrashLog.sink = {} }

    @Test
    fun `a reported message reaches the UI and the crash log`() = runTest {
        val shown = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { AppErrorBus.messages.collect { shown += it } }

        AppErrorBus.report("Couldn't save the transaction.")

        assertEquals(listOf("Couldn't save the transaction."), shown)
        assertEquals(1, logged.size)
        assertTrue(logged[0].endsWith("  Couldn't save the transaction."), logged[0])
        assertFalse(logged[0].contains('\n'), "a message without a throwable is a single line")
    }

    @Test
    fun `an exception with no message still shows a readable notice`() = runTest {
        val shown = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { AppErrorBus.messages.collect { shown += it } }

        AppErrorBus.report(RuntimeException())
        AppErrorBus.report(RuntimeException("   "))

        assertEquals(List(2) { "Something went wrong. Please try again." }, shown)
    }

    @Test
    fun `a failing crash-log sink never breaks the caller`() {
        CrashLog.sink = { throw java.io.IOException("disk full") }
        CrashLog.record("anything", IllegalStateException("x"))   // must not throw
        AppErrorBus.report("still fine")
    }
}
