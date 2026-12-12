package com.financeapp.ui.budget

import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** How far through the viewed month we are, for the budget pace marker (TODO 2.8). */
@OptIn(ExperimentalCoroutinesApi::class)
class BudgetPaceTest {

    @Test
    fun `the current month reports the share of its days that have started`() {
        assertEquals(50, monthElapsedPercent(LocalDate(2026, 6, 15), 2026, 6))   // 15 of 30
        assertEquals(3, monthElapsedPercent(LocalDate(2026, 1, 1), 2026, 1))     // 1 of 31
        assertEquals(100, monthElapsedPercent(LocalDate(2024, 2, 29), 2024, 2))  // leap day
        assertEquals(96, monthElapsedPercent(LocalDate(2025, 2, 27), 2025, 2))  // 27 of 28
    }

    @Test
    fun `other months have no pace`() {
        assertNull(monthElapsedPercent(LocalDate(2026, 6, 15), 2026, 5))
        assertNull(monthElapsedPercent(LocalDate(2026, 6, 15), 2026, 7))
        assertNull(monthElapsedPercent(LocalDate(2026, 6, 15), 2025, 6))
    }

    @Test
    fun `budget used is spent over what is available, and zero available has none`() {
        assertEquals(24, budgetUsedPercent(spent = 123_45, available = 500_00))
        assertEquals(150, budgetUsedPercent(spent = 150_50, available = 100_00))
        assertNull(budgetUsedPercent(spent = 10_00, available = 0))
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
    }

    @AfterTest
    fun teardown() {
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    @Test
    fun `the view model shows pace only while viewing the current month`() = runTest(dispatcher) {
        val vm = BudgetViewModel(BudgetRepositoryImpl(database, dispatcher), today = { LocalDate(2026, 6, 15) })
        try {
            assertEquals(50, vm.uiState.first { !it.isLoading }.monthElapsedPercent)

            vm.previousMonth()
            assertNull(vm.uiState.first { !it.isLoading && it.selectedMonth == 5 }.monthElapsedPercent)
        } finally {
            vm.cleanup()
        }
    }
}
