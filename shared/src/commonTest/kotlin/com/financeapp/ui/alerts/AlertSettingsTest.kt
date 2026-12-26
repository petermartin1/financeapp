package com.financeapp.ui.alerts

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.db.schema.AlertThresholds
import com.financeapp.test.MapPreferencesStore
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import com.financeapp.domain.model.AccountType
import com.financeapp.test.TestDataFactory
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AlertSettingsTest {
    private val today = LocalDate(2027, 3, 10)

    private lateinit var database: Database
    private lateinit var accounts: AccountRepositoryImpl
    private var checking = 0L
    private var savings = 0L

    @BeforeTest
    fun setup() = runTest {
        database = createTestDatabase()
        accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined)
        checking = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Checking", type = AccountType.CHECKING))
        savings = accounts.insertAccount(TestDataFactory.createTestAccount(name = "Savings", type = AccountType.SAVINGS))
    }

    @AfterTest
    fun teardown() {
        accounts.cleanup()
        database.clearAllTables()
    }

    private fun repo(store: MapPreferencesStore? = null) = AlertSettingsRepository(database, store, Dispatchers.Unconfined)

    @Test
    fun `thresholds and hidden alerts survive a reload from the database`() = runTest {
        val repo = repo()
        repo.setThreshold(checking, 500_00)
        repo.setThreshold(savings, 0)
        repo.dismiss("bill:1:2027-03-12")
        repo.snooze("low:7:2027-3", LocalDate(2027, 3, 17), today)

        val reloaded = repo().also { it.load() }.settings.value
        assertEquals(500_00, reloaded.thresholdFor(checking))
        assertEquals(0, reloaded.thresholdFor(savings))
        assertEquals(LOW_BALANCE_THRESHOLD_CENTS, reloaded.thresholdFor(9_999))
        assertTrue(reloaded.isHidden("bill:1:2027-03-12", LocalDate(2099, 1, 1)))
        assertTrue(reloaded.isHidden("low:7:2027-3", LocalDate(2027, 3, 16)))
        assertFalse(reloaded.isHidden("low:7:2027-3", LocalDate(2027, 3, 17)))
    }

    @Test
    fun `alert settings never reach the plaintext preferences file`() = runTest {
        val store = MapPreferencesStore()
        val repo = repo(store)
        repo.load()
        repo.setThreshold(checking, 500_00)
        repo.dismiss(alertKey(Alert.SubscriptionPriceIncrease(1, "Netflix", 15_49, 17_99, LocalDate(2027, 3, 1)), today))
        repo.snooze(alertKey(Alert.BudgetOverspent(2, "Groceries", 400_00, 450_00), today), LocalDate(2027, 3, 17), today)
        repo.setBillWindowDays(14)
        repo.load()
        assertEquals(emptyMap(), store.values)
    }

    @Test
    fun `the bill window survives a reload and defaults to 7 days`() = runTest {
        assertEquals(BILL_DUE_WINDOW_DAYS, repo().also { it.load() }.settings.value.billWindowDays)
        val repo = repo()
        repo.setBillWindowDays(21)
        assertEquals(21, repo.settings.value.billWindowDays)
        assertEquals(21, repo().also { it.load() }.settings.value.billWindowDays)
        repo.setBillWindowDays(3)
        assertEquals(3, repo().also { it.load() }.settings.value.billWindowDays)
    }

    @Test
    fun `a bill window outside 1 to 60 days is refused`() = runTest {
        val repo = repo()
        repo.setBillWindowDays(14)
        listOf(0, -1, 61, 10_000).forEach { bad ->
            assertFalse(repo.setBillWindowDays(bad), "accepted $bad")
        }
        assertEquals(14, repo.settings.value.billWindowDays)
        assertEquals(14, repo().also { it.load() }.settings.value.billWindowDays)
    }

    @Test
    fun `keys containing separators round-trip intact`() = runTest {
        val key = "price:A;B|C=D:2027-03-01"
        val other = "budget:x=1;y|2:2027-3"
        val repo = repo()
        repo.dismiss(key)
        repo.snooze(other, LocalDate(2027, 3, 17), today)
        val reloaded = repo().also { it.load() }.settings.value
        assertEquals(mapOf(key to AlertSettings.DISMISSED, other to LocalDate(2027, 3, 17).toEpochDays()), reloaded.hiddenUntil)
    }

    @Test
    fun `clearing a threshold restores the default, also after a reload`() = runTest {
        val repo = repo()
        repo.setThreshold(checking, 500_00)
        repo.setThreshold(checking, null)
        assertEquals(LOW_BALANCE_THRESHOLD_CENTS, repo.settings.value.thresholdFor(checking))
        assertEquals(emptyMap(), repo().also { it.load() }.settings.value.lowBalanceThresholds)
    }

    @Test
    fun `a threshold for an account that no longer exists is ignored, not a crash`() = runTest {
        val repo = repo()
        repo.setThreshold(9_999, 500_00)
        assertEquals(emptyMap(), repo().also { it.load() }.settings.value.lowBalanceThresholds)
    }

    @Test
    fun `deleting an account removes its threshold row`() = runTest {
        val repo = repo()
        repo.setThreshold(checking, 500_00)
        repo.setThreshold(savings, 200_00)
        accounts.deleteAccount(checking)
        assertEquals(1L, transaction(database) { AlertThresholds.selectAll().count() })
        assertEquals(mapOf(savings to 200_00L), repo().also { it.load() }.settings.value.lowBalanceThresholds)
    }

    @Test
    fun `old preference-file settings are moved into the database and removed from the file`() = runTest {
        val store = MapPreferencesStore()
        store.values["alert_low_balance_thresholds"] = "$checking=50000;9999=1;x=1;3=;4=abc;$savings=250"
        store.values["alert_hidden_until"] = "nothing;k|zz;bill:1:2027-03-12|${AlertSettings.DISMISSED};low:7:2027-3|20000"
        store.values["unrelated"] = "kept"

        val loaded = repo(store).also { it.load() }.settings.value
        assertEquals(mapOf(checking to 50000L, savings to 250L), loaded.lowBalanceThresholds)
        assertEquals(mapOf("bill:1:2027-03-12" to AlertSettings.DISMISSED, "low:7:2027-3" to 20000L), loaded.hiddenUntil)
        assertEquals(mapOf("unrelated" to "kept"), store.values)

        // It is in the database now: a repository with no preferences store sees the same.
        val fromDb = repo().also { it.load() }.settings.value
        assertEquals(loaded, fromDb)
    }

    @Test
    fun `snoozing prunes lapsed snoozes, in memory and in the database`() = runTest {
        val repo = repo()
        repo.snooze("old", LocalDate(2027, 3, 1), today)
        repo.snooze("new", LocalDate(2027, 3, 20), today)
        assertEquals(setOf("new"), repo.settings.value.hiddenUntil.keys)
        assertEquals(setOf("new"), repo().also { it.load() }.settings.value.hiddenUntil.keys)
    }

    @Test
    fun `without a database the settings live in memory only`() = runTest {
        val repo = AlertSettingsRepository()
        repo.load()
        repo.setThreshold(1, 500_00)
        repo.dismiss("k")
        assertEquals(500_00, repo.settings.value.thresholdFor(1))
        assertTrue(repo.settings.value.isHidden("k", today))
    }

    private fun awb(id: Long, name: String, balance: Long) = TestDataFactory.createTestAccountWithBalance(
        TestDataFactory.createTestAccount(id = id, name = name, type = AccountType.CHECKING), balance, balance
    )

    private fun alerts(settings: AlertSettings, vararg accounts: com.financeapp.domain.model.AccountWithBalance) =
        computeAlerts(today, accounts.toList(), emptyList(), emptyList(), emptyList(), emptyList(), settings)

    @Test
    fun `a per-account threshold replaces the 100 dollar default, for that account only`() {
        val a = awb(1, "Checking", 300_00)
        val b = awb(2, "Savings", 300_00)
        assertEquals(emptyList(), alerts(AlertSettings(), a, b))
        val raised = alerts(AlertSettings(lowBalanceThresholds = mapOf(1L to 500_00)), a, b)
        assertEquals(listOf(Alert.LowBalance(1, "Checking", 300_00)), raised)
        val lowered = alerts(AlertSettings(lowBalanceThresholds = mapOf(1L to 0)), awb(1, "Checking", 50_00))
        assertEquals(emptyList(), lowered)
        assertEquals(1, alerts(AlertSettings(lowBalanceThresholds = mapOf(1L to 0)), awb(1, "Checking", -1)).size)
    }

    @Test
    fun `a dismissed alert stays hidden and a snoozed one returns on its date`() {
        val low = awb(1, "Checking", 10_00)
        val key = alertKey(Alert.LowBalance(1, "Checking", 10_00), today)
        assertEquals(1, alerts(AlertSettings(), low).size)
        assertEquals(emptyList(), alerts(AlertSettings(hiddenUntil = mapOf(key to AlertSettings.DISMISSED)), low))
        assertEquals(emptyList(), alerts(AlertSettings(hiddenUntil = mapOf(key to today.toEpochDays() + 1)), low))
        assertEquals(1, alerts(AlertSettings(hiddenUntil = mapOf(key to today.toEpochDays())), low).size)
    }

    @Test
    fun `a low balance dismissed in March comes back in April`() {
        val key = alertKey(Alert.LowBalance(1, "Checking", 10_00), today)
        val settings = AlertSettings(hiddenUntil = mapOf(key to AlertSettings.DISMISSED))
        val april = computeAlerts(LocalDate(2027, 4, 1), listOf(awb(1, "Checking", 10_00)), emptyList(), emptyList(), emptyList(), emptyList(), settings)
        assertEquals(1, april.size)
    }

}
