package com.financeapp.ui.animations

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import kotlin.test.Test

class AnimatedCurrencyUiTest {

    @get:Rule
    val compose = createComposeRule()

    // Regression (TODO 0.1): the value was animated as a Float, which holds whole cents exactly
    // only up to 16,777,216, so large balances settled on the wrong cent ($1,234,567.92).
    @Test
    fun largeBalanceSettlesOnTheExactCent() {
        compose.setContent { MaterialTheme { AnimatedCurrency(amountCents = 123_456_789) } }
        compose.waitForIdle()
        compose.onNodeWithText("$1,234,567.89").assertExists()
    }

    @Test
    fun changedBalanceSettlesOnTheExactNewValue() {
        var amount by mutableLongStateOf(5_000)
        compose.setContent { MaterialTheme { AnimatedCurrency(amountCents = amount) } }
        compose.waitForIdle()
        compose.onNodeWithText("$50.00").assertExists()

        amount = 9_876_543_21
        compose.waitForIdle()
        compose.onNodeWithText("$9,876,543.21").assertExists()
    }

    @Test
    fun negativeBalanceKeepsItsSign() {
        compose.setContent { MaterialTheme { AnimatedCurrency(amountCents = -25_000_001) } }
        compose.waitForIdle()
        compose.onNodeWithText("-$250,000.01").assertExists()
    }
}
