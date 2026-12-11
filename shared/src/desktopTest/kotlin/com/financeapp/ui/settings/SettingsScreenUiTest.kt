package com.financeapp.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.ui.theme.ThemeMode
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val chosen = mutableListOf<ThemeMode>()

    private fun show(mode: ThemeMode, onBack: () -> Unit = {}) =
        compose.setContent { MaterialTheme { SettingsScreen(currentThemeMode = mode, onThemeModeChange = { chosen += it }, onBack = onBack) } }

    @Test
    fun `the theme row names the current mode`() {
        show(ThemeMode.DARK)

        compose.onNodeWithText("Dark").assertExists()
        compose.onNodeWithText("Light").assertDoesNotExist()
    }

    @Test
    fun `the system mode is labelled System default`() {
        show(ThemeMode.SYSTEM)

        compose.onNodeWithText("System default").assertExists()
    }

    @Test
    fun `picking a theme reports exactly that mode and closes the dialog`() {
        show(ThemeMode.SYSTEM)
        compose.onNodeWithText("Theme").performClick()

        compose.onNodeWithText("Light").performClick()

        assertEquals(listOf(ThemeMode.LIGHT), chosen)
        compose.onNodeWithText("Cancel").assertDoesNotExist()
    }

    @Test
    fun `the dialog marks the current mode as selected`() {
        show(ThemeMode.LIGHT)
        compose.onNodeWithText("Theme").performClick()

        val radios = compose.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Selected))
        // Order follows ThemeMode.entries: SYSTEM, LIGHT, DARK.
        radios[0].assertIsNotSelected()
        radios[1].assertIsSelected()
        radios[2].assertIsNotSelected()
    }

    @Test
    fun `cancel closes the theme dialog without changing the theme`() {
        show(ThemeMode.DARK)
        compose.onNodeWithText("Theme").performClick()

        compose.onNodeWithText("Cancel").performClick()

        assertTrue(chosen.isEmpty())
        compose.onNodeWithText("Cancel").assertDoesNotExist()
    }

    @Test
    fun `About opens the version dialog and Close dismisses it`() {
        show(ThemeMode.SYSTEM)

        compose.onNodeWithText("About").performClick()
        compose.onNodeWithText("Version 1.0.0").assertExists()

        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Version 1.0.0").assertDoesNotExist()
    }

    @Test
    fun `back calls onBack`() {
        var back = 0
        show(ThemeMode.SYSTEM, onBack = { back++ })

        compose.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, back)
    }
}
