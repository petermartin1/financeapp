package com.financeapp.ui.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.performScrollTo
import kotlin.test.Test
import kotlin.test.assertEquals

class AppNavigationRailUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val allLabels = listOf("Dashboard", "Accounts", "Budget", "Reports", "Scheduled", "Subscriptions", "Goals", "Templates",
        "Categories", "Payees", "Tags", "Investments", "Import", "Connections", "Backup", "Settings")

    @Test
    fun `every destination navigates to its own route`() {
        val routes = mutableListOf<String>()
        // Half density so the whole rail fits the 768px test window without scrolling.
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(0.5f)) {
                MaterialTheme { AppNavigationRail(currentRoute = "dashboard", onNavigate = { routes += it }) }
            }
        }

        allLabels.forEach { compose.onNodeWithText(it).performClick() }

        assertEquals(
            listOf("dashboard", "accounts", "budget", "reports", "scheduled", "subscriptions", "goals", "templates",
                "categories", "payees", "tags", "investments", "import", "connections", "backup", "settings"),
            routes
        )
    }

    @Test
    fun `every destination is reachable in a 768px-tall window`() {
        val routes = mutableListOf<String>()
        compose.setContent { MaterialTheme { AppNavigationRail(currentRoute = "dashboard", onNavigate = { routes += it }) } }
        val settings = compose.onNodeWithText("Settings")
        runCatching { settings.performScrollTo() } // a scrollable rail is one possible fix
        settings.performClick()
        assertEquals(listOf("settings"), routes)
    }

    @Test
    fun `every compact-rail destination is reachable in a 768px-tall window`() {
        val routes = mutableListOf<String>()
        compose.setContent { MaterialTheme { CompactAppNavigationRail(currentRoute = "dashboard", onNavigate = { routes += it }) } }
        val settings = compose.onNodeWithContentDescription("Settings")
        runCatching { settings.performScrollTo() }
        settings.performClick()
        assertEquals(listOf("settings"), routes)
    }

    @Test
    fun `only the current route is highlighted`() {
        compose.setContent { MaterialTheme { AppNavigationRail(currentRoute = "reports", onNavigate = {}) } }
        compose.onNodeWithText("Reports").assertIsSelected()
        compose.onNodeWithText("Dashboard").assertIsNotSelected()
    }

    @Test
    fun `the search button opens search`() {
        var searches = 0
        compose.setContent { MaterialTheme { AppNavigationRail(currentRoute = "dashboard", onNavigate = {}, onSearchClick = { searches++ }) } }
        compose.onNodeWithContentDescription("Search transactions").performClick()
        assertEquals(1, searches)
    }

    @Test
    fun `compact rail navigates by icon and marks the current route`() {
        val routes = mutableListOf<String>()
        compose.setContent { MaterialTheme { CompactAppNavigationRail(currentRoute = "goals", onNavigate = { routes += it }) } }
        compose.onNodeWithContentDescription("Goals").assertIsSelected()
        compose.onNodeWithContentDescription("Payees").performClick()
        assertEquals(listOf("payees"), routes)
    }

    @Test
    fun `groups split the destinations into rail sections`() {
        assertEquals(listOf("dashboard", "accounts"), AppDestinations.getByGroup(NavigationGroup.MAIN).map { it.route })
        assertEquals(listOf("import", "connections", "backup", "settings"), AppDestinations.getByGroup(NavigationGroup.SETTINGS).map { it.route })
    }
}
