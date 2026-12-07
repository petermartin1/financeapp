package com.financeapp.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import org.junit.Rule
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class HoverCardUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the tooltip appears only after hovering for the delay`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                HoverTooltip(text = "Cleared by the bank", delayMillis = 500, modifier = Modifier.testTag("target")) {
                    Box(Modifier.size(80.dp)) { Text("C") }
                }
            }
        }
        compose.onNodeWithTag("target").performMouseInput { moveTo(center) }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithText("Cleared by the bank").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Cleared by the bank").assertExists()
    }

    @Test
    fun `moving the mouse away hides the tooltip`() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(300.dp)) {
                    HoverCard(hoverContent = { Text("Rich details") }, delayMillis = 100, modifier = Modifier.testTag("target")) {
                        Box(Modifier.size(80.dp))
                    }
                }
            }
        }
        compose.onNodeWithTag("target").performMouseInput { moveTo(center) }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Rich details").assertExists()
        compose.onNodeWithTag("target").performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(250.dp.toPx(), 250.dp.toPx())); exit() }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Rich details").assertDoesNotExist()
    }
}
