package com.financeapp.data.repository

import com.financeapp.test.MapPreferencesStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PreferencesRepositoryImplTest {

    private val store = MapPreferencesStore()
    private val prefs = PreferencesRepositoryImpl(store)

    @Test
    fun `nothing is saved before the user picks a theme or layout`() = runTest {
        assertNull(prefs.getThemeMode())
        assertNull(prefs.getDashboardConfig())
    }

    @Test
    fun `theme and dashboard layout are saved under separate keys`() = runTest {
        prefs.setThemeMode("DARK")
        prefs.setDashboardConfig("""{"widgets":["netWorth"]}""")

        assertEquals("DARK", prefs.getThemeMode())
        assertEquals("""{"widgets":["netWorth"]}""", prefs.getDashboardConfig())
        assertEquals(mapOf("theme_mode" to "DARK", "dashboard_config" to """{"widgets":["netWorth"]}"""), store.values)
    }

    @Test
    fun `saving again replaces the earlier value`() = runTest {
        prefs.setThemeMode("DARK")
        prefs.setThemeMode("LIGHT")
        assertEquals("LIGHT", prefs.getThemeMode())
    }

    @Test
    fun `only the exact value true counts as the initial scan being done`() = runTest {
        store.values["subscriptions_initial_scan_done"] = "TRUE"
        assertEquals(false, prefs.isSubscriptionInitialScanDone())
        prefs.markSubscriptionInitialScanDone()
        assertEquals(true, prefs.isSubscriptionInitialScanDone())
    }
}
