package com.financeapp.ui.lock

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SecretClipboardTest {

    private var clipboard = ""

    @Test
    fun `a copied secret is cleared after a minute`() = runTest {
        copySecretBriefly("SECRET", { clipboard }, { clipboard = it }, this)
        advanceTimeBy(SECRET_CLIPBOARD_MS - 1)
        assertEquals("SECRET", clipboard)
        advanceTimeBy(1); runCurrent()
        assertEquals("", clipboard)
    }

    @Test
    fun `something copied since is left alone`() = runTest {
        copySecretBriefly("SECRET", { clipboard }, { clipboard = it }, this)
        clipboard = "my shopping list"
        advanceTimeBy(SECRET_CLIPBOARD_MS + 1); runCurrent()
        assertEquals("my shopping list", clipboard)
    }
}
