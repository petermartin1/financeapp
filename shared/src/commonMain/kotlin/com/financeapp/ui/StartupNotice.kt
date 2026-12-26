package com.financeapp.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** A problem found before the app opened that the user has to know about. */
sealed class StartupNotice(val title: String, val message: String) {
    /** A staged restore couldn't be applied; [onCancelRestore] drops it. */
    class RestoreFailed(reason: String, val onCancelRestore: () -> Unit) : StartupNotice(
        "Your backup wasn't restored",
        "$reason The app will open your current data. The restore will be tried again the next time you open the " +
            "app, and will then replace what is here now (a copy is kept)."
    )

    /** The data can't be opened safely: the app can only be closed. */
    class CannotOpen(message: String) : StartupNotice("Your data can't be opened", message)
}

@Composable
fun StartupNoticeDialog(notice: StartupNotice, onQuit: () -> Unit) {
    var open by remember { mutableStateOf(true) }
    if (!open) return
    AlertDialog(
        onDismissRequest = {},
        title = { Text(notice.title) },
        text = { Text(notice.message) },
        confirmButton = {
            when (notice) {
                is StartupNotice.RestoreFailed -> TextButton(onClick = { open = false }) { Text("Try again next time") }
                is StartupNotice.CannotOpen -> TextButton(onClick = onQuit) { Text("Quit") }
            }
        },
        dismissButton = {
            if (notice is StartupNotice.RestoreFailed) {
                TextButton(onClick = { notice.onCancelRestore(); open = false }) { Text("Cancel the restore") }
            }
        }
    )
}
