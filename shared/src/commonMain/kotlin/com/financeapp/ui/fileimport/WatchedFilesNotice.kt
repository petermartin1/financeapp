package com.financeapp.ui.fileimport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Offers the first of the watched folder's waiting files, above whatever screen is open (TODO 5.10). */
@Composable
fun WatchedFilesNotice(
    offers: List<WatchedFileOffer>,
    onImport: (WatchedFileOffer) -> Unit,
    onIgnore: (WatchedFileOffer) -> Unit,
    modifier: Modifier = Modifier
) {
    val offer = offers.firstOrNull() ?: return
    Card(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(offer.message, style = MaterialTheme.typography.bodyMedium)
                val others = offers.size - 1
                if (others > 0) {
                    Text(
                        if (others == 1) "1 more file is waiting" else "$others more files are waiting",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            TextButton(onClick = { onIgnore(offer) }) { Text("Ignore") }
            Button(onClick = { onImport(offer) }) { Text("Import") }
        }
    }
}
