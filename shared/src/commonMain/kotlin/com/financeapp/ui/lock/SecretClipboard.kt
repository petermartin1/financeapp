package com.financeapp.ui.lock

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long a copied secret stays on the clipboard. */
internal const val SECRET_CLIPBOARD_MS = 60_000L

/** Outlives the dialog the secret was copied from, which is usually closed within the minute. */
private val clipboardScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** Copies [secret], then clears the clipboard after [SECRET_CLIPBOARD_MS] if it still holds it. */
internal fun copySecretBriefly(
    secret: String,
    read: () -> String?,
    write: (String) -> Unit,
    scope: CoroutineScope = clipboardScope
): Job {
    write(secret)
    return scope.launch {
        delay(SECRET_CLIPBOARD_MS)
        runCatching { if (read() == secret) write("") }
    }
}
