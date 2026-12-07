package com.financeapp.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.ui.components.branding.AboutDialog
import com.financeapp.ui.components.branding.AppIcon
import com.financeapp.ui.components.branding.AppLogo
import com.financeapp.ui.components.branding.AppLogoWithName
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class FinanceThemeUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `light and dark modes install different primary colors`() {
        var light = Color.Unspecified
        var dark = Color.Unspecified
        compose.setContent {
            FinanceAppTheme(ThemeMode.LIGHT) { light = MaterialTheme.colorScheme.primary }
            FinanceAppTheme(ThemeMode.DARK) { dark = MaterialTheme.colorScheme.primary }
        }
        compose.waitForIdle()
        assertEquals(Color(0xFF1976D2), light)
        assertEquals(Color(0xFF90CAF9), dark)
    }

    @Test
    fun `system mode follows the operating system setting`() {
        var system = Color.Unspecified
        var osDark = false
        compose.setContent {
            osDark = isSystemInDarkTheme()
            FinanceAppTheme(ThemeMode.SYSTEM) { system = MaterialTheme.colorScheme.background }
        }
        compose.waitForIdle()
        assertEquals(if (osDark) Color(0xFF121212) else Color(0xFFFAFAFA), system)
    }

    @Test
    fun `income and account colors switch with the theme`() {
        var lightIncome = Color.Unspecified
        var darkIncome = Color.Unspecified
        var lightAccounts = emptyList<Color>()
        var darkAccounts = emptyList<Color>()
        compose.setContent {
            FinanceAppTheme(ThemeMode.LIGHT) {
                val s = MaterialTheme.colorScheme
                lightIncome = s.income
                lightAccounts = listOf(s.accountChecking, s.accountSavings, s.accountCredit, s.accountInvestment, s.accountCash, s.budgetSafe, s.budgetWarning, s.budgetDanger)
            }
            FinanceAppTheme(ThemeMode.DARK) {
                val s = MaterialTheme.colorScheme
                darkIncome = s.income
                darkAccounts = listOf(s.accountChecking, s.accountSavings, s.accountCredit, s.accountInvestment, s.accountCash, s.budgetSafe, s.budgetWarning, s.budgetDanger)
            }
        }
        compose.waitForIdle()
        assertEquals(Color(0xFF4CAF50), lightIncome)
        assertEquals(Color(0xFFA5D6A7), darkIncome)
        assertEquals(
            listOf(Color(0xFF2196F3), Color(0xFF4CAF50), Color(0xFFFF9800), Color(0xFF9C27B0), Color(0xFF795548), Color(0xFF4CAF50), Color(0xFFFF9800), Color(0xFFF44336)),
            lightAccounts
        )
        assertEquals(
            listOf(Color(0xFF90CAF9), Color(0xFFA5D6A7), Color(0xFFFFCC80), Color(0xFFCE93D8), Color(0xFFBCAAA4), Color(0xFFA5D6A7), Color(0xFFFFCC80), Color(0xFFEF9A9A)),
            darkAccounts
        )
    }

    @Test
    fun `expense, loss and over-budget colors are the theme's error color`() {
        val colors = mutableListOf<Color>()
        compose.setContent {
            FinanceAppTheme(ThemeMode.LIGHT) {
                val s = MaterialTheme.colorScheme
                colors += listOf(s.expense, s.negativeChange, s.budgetExceeded, s.positiveChange, s.neutral)
            }
        }
        compose.waitForIdle()
        assertEquals(listOf(Color(0xFFD32F2F), Color(0xFFD32F2F), Color(0xFFD32F2F), Color(0xFF4CAF50), Color(0xFF49454F)), colors.take(5))
    }

    @Test
    fun `the theme installs the finance typography`() {
        var weight: FontWeight? = null
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { weight = MaterialTheme.typography.displayLarge.fontWeight } }
        compose.waitForIdle()
        assertEquals(FontWeight.Bold, weight)
    }
}

class BrandingUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun pixel(tag: String, fx: Float, fy: Float): Color {
        val map = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
        return map[(map.width * fx).toInt(), (map.height * fy).toInt()]
    }

    @Test
    fun `about dialog shows the version and both close controls dismiss it`() {
        var dismissed = 0
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { AboutDialog(onDismiss = { dismissed++ }) } }
        compose.onNodeWithText("Version 1.0.0").assertExists()
        compose.onNodeWithText("FinanceApp").assertExists()
        compose.onNodeWithText("Personal Finance Management").assertExists()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Close").performClick()
        assertEquals(2, dismissed)
    }

    @Test
    fun `logo name hides the tagline unless asked`() {
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { AppLogoWithName() } }
        compose.onNodeWithText("FinanceApp").assertExists()
        compose.onNodeWithText("Personal Finance Management").assertDoesNotExist()
    }

    @Test
    fun `logo ring is drawn in the theme's primary color, light or dark`() {
        var dark by mutableStateOf(false)
        compose.setContent {
            FinanceAppTheme(if (dark) ThemeMode.DARK else ThemeMode.LIGHT) { AppLogo(Modifier.testTag("logo"), size = 100.dp) }
        }
        // The ring is centered at radius 0.45 * size; sample at 12 o'clock on it.
        assertEquals(Color(0xFF1976D2), pixel("logo", 0.5f, 0.05f))
        dark = true
        compose.waitForIdle()
        assertEquals(Color(0xFF90CAF9), pixel("logo", 0.5f, 0.05f))
    }

    @Test
    fun `app icon fills its circle with the tint and draws a white dollar stroke`() {
        compose.setContent { MaterialTheme { AppIcon(Modifier.testTag("icon"), size = 100.dp, tint = Color.Red) } }
        assertEquals(Color.Red, pixel("icon", 0.2f, 0.5f))
        assertEquals(Color.White, pixel("icon", 0.5f, 0.5f))
        assertEquals(0f, pixel("icon", 0.01f, 0.01f).alpha, "outside the circle stays transparent")
    }
}
