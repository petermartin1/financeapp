package com.financeapp.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.financeapp.ui.fileimport.WatchedFolderState

/** Chooses the folder watched for new bank files, or turns watching off (TODO 5.10). */
@Composable
fun WatchedFolderSection(state: WatchedFolderState, onChoose: () -> Unit, onTurnOff: () -> Unit) {
    ListItem(
        headlineContent = { Text("Watched folder") },
        supportingContent = {
            Column {
                Text(
                    if (state.folder == null) "Off. Choose a folder, such as Downloads, and the app offers to import new bank files that appear in it."
                    else "New bank files in ${state.folder} are offered for import."
                )
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        trailingContent = {
            Row {
                if (state.folder != null) TextButton(onClick = onTurnOff, enabled = !state.isChanging) { Text("Turn off") }
                TextButton(onClick = onChoose, enabled = !state.isChanging) { Text("Choose folder") }
            }
        }
    )
}
