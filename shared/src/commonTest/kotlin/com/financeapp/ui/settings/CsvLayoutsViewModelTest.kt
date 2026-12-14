package com.financeapp.ui.settings

import com.financeapp.data.fileimport.CsvColumnRef
import com.financeapp.data.fileimport.CsvHeaders
import com.financeapp.data.fileimport.DateFormat
import com.financeapp.data.fileimport.SavedCsvLayout
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.CsvLayoutRepositoryImpl
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class CsvLayoutsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest fun setup() = Dispatchers.setTestMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetTestMain()

    private fun layout(accountId: Long, headers: List<String>, lastUsedAt: Long) = SavedCsvLayout(
        accountId = accountId, headerSignature = CsvHeaders.signature(headers), headers = headers,
        date = CsvColumnRef(headers[0], 0), description = CsvColumnRef(headers[1], 1), amount = CsvColumnRef(headers[2], 2),
        dateFormat = DateFormat.MM_DD_YYYY, flipSigns = false, lastUsedAt = lastUsedAt
    )

    @Test
    fun `saved layouts are listed by account and institution with their headers, and can be deleted`() = runTest(dispatcher) {
        val db = createTestDatabase()
        val accounts = AccountRepositoryImpl(db, dispatcher)
        val layouts = CsvLayoutRepositoryImpl(db, dispatcher)
        val visa = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Visa", institution = "Chase"))
        val cash = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Cash", institution = null))
        layouts.saveLayout(layout(visa, listOf("Transaction Date", "Description", "Amount"), lastUsedAt = 2))
        val cashId = layouts.saveLayout(layout(cash, listOf("Date", "Payee", "Amount"), lastUsedAt = 1))

        val vm = CsvLayoutsViewModel(layouts, accounts)
        advanceUntilIdle()

        assertEquals(
            listOf(
                CsvLayoutItem(vm.items.value[0].id, "Visa (Chase)", "Transaction Date, Description, Amount"),
                CsvLayoutItem(cashId, "Cash", "Date, Payee, Amount")
            ),
            vm.items.value
        )

        vm.delete(cashId)
        advanceUntilIdle()
        assertEquals(listOf("Visa (Chase)"), vm.items.value.map { it.title })
        accounts.cleanup()
    }
}
