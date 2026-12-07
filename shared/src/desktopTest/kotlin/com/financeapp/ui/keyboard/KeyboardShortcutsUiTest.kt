package com.financeapp.ui.keyboard

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class KeyboardShortcutsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val fired = mutableListOf<String>()

    private fun setUpShortcuts() {
        val shortcuts = listOf(
            CommonShortcuts.save { fired += "save" },
            CommonShortcuts.delete { fired += "delete" },
            CommonShortcuts.help { fired += "help" }
        )
        compose.setContent {
            val focus = remember { FocusRequester() }
            Box(Modifier.size(100.dp).testTag("root").handleKeyboardShortcuts(shortcuts).focusRequester(focus).focusable())
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
        compose.waitForIdle()
    }

    @Test
    fun `ctrl or cmd with the key fires a ctrl-cmd shortcut`() {
        setUpShortcuts()
        compose.onNodeWithTag("root").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.S) } }
        compose.onNodeWithTag("root").performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.S) } }
        assertEquals(listOf("save", "save"), fired)
    }

    @Test
    fun `the bare key does not fire a modified shortcut, and a modifier blocks a bare one`() {
        setUpShortcuts()
        compose.onNodeWithTag("root").performKeyInput { pressKey(Key.S) }
        compose.onNodeWithTag("root").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Delete) } }
        assertEquals(emptyList(), fired)
        compose.onNodeWithTag("root").performKeyInput { pressKey(Key.Delete) }
        assertEquals(listOf("delete"), fired)
    }

    @Test
    fun `shift must match exactly`() {
        setUpShortcuts()
        compose.onNodeWithTag("root").performKeyInput { withKeyDown(Key.CtrlLeft) { withKeyDown(Key.ShiftLeft) { pressKey(Key.S) } } }
        assertEquals(emptyList(), fired)
        compose.onNodeWithTag("root").performKeyInput { withKeyDown(Key.MetaLeft) { withKeyDown(Key.ShiftLeft) { pressKey(Key.Slash) } } }
        assertEquals(listOf("help"), fired)
    }

    @Test
    fun `help dialog groups shortcuts by category with their key labels`() {
        var dismissed = 0
        compose.setContent {
            MaterialTheme {
                ShortcutsHelpDialog(
                    shortcuts = listOf(CommonShortcuts.save {}, CommonShortcuts.newItem {}, CommonShortcuts.escape {}),
                    onDismiss = { dismissed++ },
                    useMacStyle = false
                )
            }
        }
        compose.onNodeWithText("Keyboard Shortcuts").assertExists()
        compose.onNodeWithText("Actions").assertExists()
        compose.onNodeWithText("General").assertExists()
        compose.onNodeWithText("Ctrl+S").assertExists()
        compose.onNodeWithText("Ctrl+N").assertExists()
        compose.onNodeWithText("Esc").assertExists()
        compose.onNodeWithText("Press Ctrl+Shift+/ anytime to show this help").assertExists()
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun `help visibility can be toggled through the returned setter`() {
        compose.setContent {
            val (showHelp, setShowHelp) = rememberShortcutsHelp(emptyList())
            TextButton(onClick = { setShowHelp(!showHelp) }) { Text(if (showHelp) "Hide help" else "Show help") }
        }
        compose.onNodeWithText("Show help").performClick()
        compose.onNodeWithText("Hide help").performClick()
        compose.onNodeWithText("Show help").assertExists()
    }
}
