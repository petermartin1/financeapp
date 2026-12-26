package com.financeapp.ui.transactions

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.TagRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.ui.components.forms.CategoryPicker
import org.koin.compose.koinInject

/**
 * Dialog for bulk categorizing selected transactions
 */
@Composable
fun BulkCategorizeDialog(
    selectedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Long?) -> Unit,
    /** How many of the selected rows are split; they are skipped, since their lines hold the categories. */
    splitCount: Int = 0
) {
    val categoryRepository: CategoryRepository = koinInject()
    val categories by categoryRepository.getAllCategories().collectAsState(emptyList())

    var selectedCategory by remember { mutableStateOf<Category?>(null) }
    // Nothing is chosen at first, so Apply can't write a category (or "None") nobody picked.
    var picked by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Categorize $selectedCount Transaction(s)") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "Select a category to apply to all selected transactions:",
                    style = MaterialTheme.typography.bodyMedium
                )

                CategoryPicker(
                    selectedCategory = selectedCategory,
                    categories = categories,
                    onCategorySelected = { selectedCategory = it; picked = true },
                    showNone = true,
                    unchosenText = if (picked) null else "Choose a category",
                    modifier = Modifier.fillMaxWidth()
                )

                if (splitCount > 0) {
                    Text(
                        text = if (splitCount == 1) "1 split transaction is left as it is. Open it to change its lines' categories."
                        else "$splitCount split transactions are left as they are. Open one to change its lines' categories.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedCategory?.id) },
                enabled = picked && splitCount < selectedCount
            ) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Dialog for bulk tagging selected transactions
 */
@Composable
fun BulkTagDialog(
    selectedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (List<Long>) -> Unit
) {
    val tagRepository: TagRepository = koinInject()
    val allTags by tagRepository.getAllTags().collectAsState(emptyList())

    var selectedTagIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tag $selectedCount Transaction(s)") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Select tags to add to all selected transactions:",
                    style = MaterialTheme.typography.bodyMedium
                )

                // Tag selection chips
                if (allTags.isEmpty()) {
                    Text(
                        text = "No tags available. Create tags first in the Tags screen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        allTags.forEach { tag ->
                            FilterChip(
                                selected = tag.id in selectedTagIds,
                                onClick = {
                                    selectedTagIds = if (tag.id in selectedTagIds) {
                                        selectedTagIds - tag.id
                                    } else {
                                        selectedTagIds + tag.id
                                    }
                                },
                                label = { Text(tag.name) }
                            )
                        }
                    }
                }

                Text(
                    text = "Note: Tags will be added to existing tags on each transaction.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedTagIds.toList()) },
                enabled = selectedTagIds.isNotEmpty()
            ) {
                Text("Add Tags")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Asks before deleting [transactions], one or many. Warns when reconciled ones are involved,
 * including the other side of a transfer, which is deleted with it.
 */
@Composable
internal fun DeleteTransactionsDialog(
    transactions: List<Transaction>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    bulk: Boolean = false
) {
    val transactionRepository: TransactionRepository = koinInject()
    val ids = transactions.map { it.id }
    var reconciledOtherSides by remember(ids) { mutableStateOf<Int?>(null) }
    LaunchedEffect(ids) {
        // A transfer selected from both sides counts once, as a reconciled row.
        reconciledOtherSides = (transactionRepository.getReconciledTransferSides(ids) - ids.toSet()).size
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (bulk) "Delete Transactions" else "Delete Transaction") },
        text = {
            Text(listOfNotNull(
                "Are you sure you want to delete ${if (bulk) "${transactions.size} transaction(s)" else "this transaction"}? " +
                    "This action cannot be undone.",
                reconciledDeleteWarning(transactions, reconciledOtherSides ?: 0)
            ).joinToString("\n\n"))
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = reconciledOtherSides != null, // not before the warning could be shown
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) {
                Text("Delete")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
