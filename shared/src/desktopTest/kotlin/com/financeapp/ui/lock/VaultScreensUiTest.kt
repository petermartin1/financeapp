package com.financeapp.ui.lock

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import com.financeapp.security.vault.PasswordStrength
import com.financeapp.security.vault.RecoveryKey
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultScreensUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val strong = "correct horse battery staple"

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
    private fun button(text: String) = compose.onNode(hasClickAction() and hasText(text))

    // --- Setup ---

    private var created: String? = null

    private fun showSetup() = compose.setContent {
        MaterialTheme { VaultSetupScreen(PasswordStrength::evaluate) { created = String(it) } }
    }

    @Test
    fun `a failed create shows its error on the setup screen`() {
        compose.setContent {
            MaterialTheme { VaultSetupScreen(PasswordStrength::evaluate, "Couldn't create your vault: disk full.") {} }
        }
        compose.onNodeWithText("Couldn't create your vault: disk full.").assertExists()
    }

    @Test
    fun `a failed migration shows its error on the migrate screen`() {
        compose.setContent {
            MaterialTheme { VaultMigrateScreen(PasswordStrength::evaluate, "Couldn't secure your data: disk full.") {} }
        }
        compose.onNodeWithText("Couldn't secure your data: disk full.").assertExists()
    }

    @Test
    fun `create stays disabled until a password is entered`() {
        showSetup()
        button("Create").assertIsNotEnabled()
    }

    @Test
    fun `a weak password shows why and cannot be submitted`() {
        showSetup()
        field("Master password").performTextInput("short")
        field("Confirm password").performTextInput("short")
        compose.onNodeWithText("Use at least 12 characters or a 4-word passphrase.").assertExists()
        button("Create").assertIsNotEnabled()
    }

    @Test
    fun `mismatched passwords are flagged and cannot be submitted`() {
        showSetup()
        field("Master password").performTextInput(strong)
        field("Confirm password").performTextInput("$strong!")
        compose.onNodeWithText("Looks good").assertExists()
        compose.onNodeWithText("Passwords don't match.").assertExists()
        button("Create").assertIsNotEnabled()
    }

    @Test
    fun `a strong, confirmed password creates the vault with exactly that password`() {
        showSetup()
        field("Master password").performTextInput(strong)
        field("Confirm password").performTextInput(strong)
        compose.onNodeWithText("Passwords don't match.").assertDoesNotExist()
        button("Create").assertIsEnabled().performClick()
        assertEquals(strong, created)
    }

    @Test
    fun `pressing Done in the confirm field submits only a valid form`() {
        showSetup()
        field("Master password").performTextInput(strong)
        field("Confirm password").performTextInput("nope")
        field("Confirm password").performImeAction()
        assertNull(created)

        field("Confirm password").performTextClearance()
        field("Confirm password").performTextInput(strong)
        field("Confirm password").performImeAction()
        assertEquals(strong, created)
    }

    @Test
    fun `the migrate screen secures the existing data with the chosen password`() {
        var migrated: String? = null
        compose.setContent { MaterialTheme { VaultMigrateScreen(PasswordStrength::evaluate) { migrated = String(it) } } }
        compose.onNodeWithText("Secure your data").assertExists()
        field("Master password").performTextInput(strong)
        field("Confirm password").performTextInput(strong)
        button("Secure").performClick()
        assertEquals(strong, migrated)
    }

    // --- Unlock ---

    private var unlocked: String? = null
    private var recovered: Pair<String, String>? = null

    private fun showUnlock(error: String? = null) = compose.setContent {
        MaterialTheme {
            VaultUnlockScreen(
                error = error,
                onUnlock = { unlocked = String(it) },
                onRecover = { code, pw -> recovered = code to String(pw) }
            )
        }
    }

    @Test
    fun `unlock is disabled until a password is typed, then sends it`() {
        showUnlock()
        button("Unlock").assertIsNotEnabled()
        field("Master password").performImeAction()
        assertNull(unlocked, "Done with an empty field must not try to unlock")

        field("Master password").performTextInput("my password")
        button("Unlock").assertIsEnabled().performClick()
        assertEquals("my password", unlocked)
    }

    @Test
    fun `pressing Done in the password field unlocks`() {
        showUnlock()
        field("Master password").performTextInput("my password")
        field("Master password").performImeAction()
        assertEquals("my password", unlocked)
    }

    @Test
    fun `the unlock error is shown to the user`() {
        showUnlock(error = "Incorrect password.")
        compose.onNodeWithText("Incorrect password.").assertExists()
    }

    @Test
    fun `the recovery form is hidden until asked for and can be cancelled`() {
        showUnlock()
        field("New master password").assertDoesNotExist()
        button("Forgot password?").performClick()
        field("New master password").assertExists()
        button("Cancel recovery").performClick()
        field("New master password").assertDoesNotExist()
    }

    @Test
    fun `recovery needs a key and a strong, confirmed new password`() {
        showUnlock()
        button("Forgot password?").performClick()
        val reset = button("Reset password & unlock")
        reset.assertIsNotEnabled()

        field("New master password").performTextInput("weak")
        compose.onNodeWithText("Use at least 12 characters or a 4-word passphrase.").assertExists()
        field("New master password").performTextClearance()
        field("New master password").performTextInput(strong)
        field("Confirm new password").performTextInput(strong)
        reset.assertIsNotEnabled()   // still no recovery key

        field("Recovery key (XXXX-XXXX-…)").performTextInput("ABCD-EFGH")
        reset.assertIsEnabled().performClick()
        assertEquals("ABCD-EFGH" to strong, recovered)
    }

    @Test
    fun `a mismatched new password blocks recovery, even via Done`() {
        showUnlock()
        button("Forgot password?").performClick()
        field("Recovery key (XXXX-XXXX-…)").performTextInput("ABCD-EFGH")
        field("New master password").performTextInput(strong)
        field("Confirm new password").performTextInput("something else entirely")
        compose.onNodeWithText("Passwords don't match.").assertExists()
        field("Confirm new password").performImeAction()
        assertNull(recovered)

        field("Confirm new password").performTextClearance()
        field("Confirm new password").performTextInput(strong)
        field("Confirm new password").performImeAction()
        assertEquals("ABCD-EFGH" to strong, recovered)
    }

    // --- Recovery key dialog ---

    private class FakeClipboard : ClipboardManager {
        var copied: AnnotatedString? = null
        override fun getText() = copied
        override fun setText(annotatedString: AnnotatedString) { copied = annotatedString }
    }

    @Test
    fun `the recovery key can't be dismissed until the user confirms saving it`() {
        val key = RecoveryKey.generate()
        var dismissed = false
        compose.setContent { MaterialTheme { RecoveryKeyDialog(key) { dismissed = true } } }

        compose.onNodeWithText(key.display).assertExists()
        button("Done").assertIsNotEnabled()
        compose.onNode(isToggleable()).performClick()
        button("Done").assertIsEnabled().performClick()
        assertTrue(dismissed)
    }

    @Test
    fun `Copy puts the full recovery key on the clipboard`() {
        val key = RecoveryKey.generate()
        val clipboard = FakeClipboard()
        compose.setContent {
            CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                MaterialTheme { RecoveryKeyDialog(key) {} }
            }
        }
        button("Copy").performClick()
        assertEquals(key.display, clipboard.copied?.text)
    }

    @Test
    fun `the password field has the keyboard when the lock and setup screens open`() {
        val screen = androidx.compose.runtime.mutableStateOf(0)
        compose.setContent {
            MaterialTheme {
                if (screen.value == 0) VaultUnlockScreen(null, {}, { _, _ -> }) else VaultSetupScreen(PasswordStrength::evaluate) {}
            }
        }
        compose.waitForIdle()
        field("Master password").assertIsFocused()
        screen.value = 1
        compose.waitForIdle()
        field("Master password").assertIsFocused()
    }
}
