package com.financeapp.ui.alerts

import com.financeapp.test.MapPreferencesStore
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

    @Test
    fun `thresholds and hidden alerts survive a reload`() = runTest {
        val store = MapPreferencesStore()
        val repo = AlertSettingsRepository(store)
        repo.setThreshold(7, 500_00)
        repo.setThreshold(8, 0)
        repo.dismiss("bill:1:2027-03-12")
        repo.snooze("low:7:2027-3", LocalDate(2027, 3, 17), today)

        val reloaded = AlertSettingsRepository(store).also { it.load() }.settings.value
        assertEquals(500_00, reloaded.thresholdFor(7))
        assertEquals(0, reloaded.thresholdFor(8))
        assertEquals(LOW_BALANCE_THRESHOLD_CENTS, reloaded.thresholdFor(9))
        assertTrue(reloaded.isHidden("bill:1:2027-03-12", LocalDate(2099, 1, 1)))
        assertTrue(reloaded.isHidden("low:7:2027-3", LocalDate(2027, 3, 16)))
        assertFalse(reloaded.isHidden("low:7:2027-3", LocalDate(2027, 3, 17)))
    }

    @Test
    fun `clearing a threshold restores the default and garbage in the store is ignored`() = runTest {
        val store = MapPreferencesStore()
        val repo = AlertSettingsRepository(store)
        repo.setThreshold(7, 500_00)
        repo.setThreshold(7, null)
        assertEquals(LOW_BALANCE_THRESHOLD_CENTS, repo.settings.value.thresholdFor(7))

        store.values["alert_low_balance_thresholds"] = "x=1;3=;4=abc;5=250"
        store.values["alert_hidden_until"] = "nothing;k|zz;ok|9"
        val loaded = AlertSettingsRepository(store).also { it.load() }.settings.value
        assertEquals(mapOf(5L to 250L), loaded.lowBalanceThresholds)
        assertEquals(mapOf("ok" to 9L), loaded.hiddenUntil)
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

    @Test
    fun `snoozing prunes lapsed snoozes`() = runTest {
        val repo = AlertSettingsRepository(MapPreferencesStore())
        repo.snooze("old", LocalDate(2027, 3, 1), today)
        repo.snooze("new", LocalDate(2027, 3, 20), today)
        assertEquals(setOf("new"), repo.settings.value.hiddenUntil.keys)
    }
}
