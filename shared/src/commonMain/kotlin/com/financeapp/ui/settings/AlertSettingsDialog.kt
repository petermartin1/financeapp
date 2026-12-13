package com.financeapp.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.financeapp.ui.alerts.AlertsViewModel

/** Parses a dollar amount like "250" or "250.5" into cents; null when blank or not a non-negative amount. */
internal fun parseThresholdCents(text: String): Long? {
    val t = text.trim().removePrefix("$").replace(",", "")
    if (t.isEmpty() || !Regex("""\d+(\.\d{0,2})?""").matches(t)) return null
    val (whole, frac) = t.split('.').let { it[0] to (it.getOrNull(1) ?: "") }
    return whole.toLongOrNull()?.let { it * 100 + frac.padEnd(2, '0').toLong() }
}

/** Per-account low-balance thresholds (TODO 4.7). A blank field restores the default. */
@Composable
fun AlertSettingsDialog(viewModel: AlertsViewModel, onDismiss: () -> Unit) {
    val state by viewModel.uiState.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Alert settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Alert when a checking, savings or cash account falls below:")
                state.thresholds.forEach { row ->
                    var text by remember(row.accountId) {
                        mutableStateOf(if (row.isCustom) "%d.%02d".format(row.thresholdCents / 100, row.thresholdCents % 100) else "")
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(row.name, modifier = Modifier.weight(1f))
                        OutlinedTextField(
                            value = text,
                            onValueChange = {
                                text = it
                                // Blank restores the default; unparseable input is left alone until fixed.
                                if (it.isBlank()) viewModel.setLowBalanceThreshold(row.accountId, null)
                                else parseThresholdCents(it)?.let { c -> viewModel.setLowBalanceThreshold(row.accountId, c) }
                            },
                            placeholder = { Text("100.00 (default)") },
                            prefix = { Text("$") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}
