package com.financeapp.ui.categories

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.financeapp.domain.categorize.CategorySuggestion
import com.financeapp.ui.components.formatCurrency
import kotlin.math.roundToInt

/**
 * Review of the bulk auto-categorize suggestions (TODO 5.1): one row per uncategorized
 * transaction with its predicted category and confidence. Confident suggestions start ticked;
 * nothing is written until the user presses Apply.
 */
@Composable
fun AutoCategorizeDialog(
    state: AutoCategorizeUiState,
    onToggle: (Long) -> Unit,
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!state.isApplying) onDismiss() },
        title = { Text("Auto-categorize transactions") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when {
                    state.isScanning -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Text("Looking for uncategorized transactions...")
                    }
                    state.suggestions.isEmpty() -> Text(
                        "No suggestions. Every transaction already has a category, or none looks " +
                            "like anything you've categorized before."
                    )
                    else -> {
                        Text(
                            "${state.suggestions.size} uncategorized transaction(s) have a suggested category. " +
                                "Confident ones are ticked; review the rest before applying.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = onSelectAll) { Text("Select all") }
                            TextButton(onClick = onSelectNone) { Text("Select none") }
                        }
                        LazyColumn(
                            modifier = Modifier.weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(state.suggestions, key = { it.transactionId }) { suggestion ->
                                SuggestionRow(
                                    suggestion = suggestion,
                                    checked = suggestion.transactionId in state.selected,
                                    onToggle = { onToggle(suggestion.transactionId) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onApply,
                enabled = !state.isScanning && !state.isApplying && state.selected.isNotEmpty()
            ) {
                Text(if (state.selected.isEmpty()) "Apply" else "Apply ${state.selected.size}")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.isApplying) { Text("Cancel") }
        }
    )
}

@Composable
private fun SuggestionRow(
    suggestion: CategorySuggestion,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Column(modifier = Modifier.weight(1f)) {
            Text(
                suggestion.payeeName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${suggestion.date} · ${suggestion.accountName} · ${formatCurrency(suggestion.amount)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                suggestion.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(suggestion.categoryName, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${(suggestion.confidence * 100).roundToInt()}% sure",
                style = MaterialTheme.typography.bodySmall,
                color = if (suggestion.autoApply) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
