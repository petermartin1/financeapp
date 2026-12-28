package com.financeapp.ui.reports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.financeapp.domain.repository.InvestmentRepository

/** What the Identical Symbols dialog shows (TODO 3.6). */
data class IdenticalSymbolsUiState(
    /** Each group of symbols treated as substantially identical. */
    val groups: List<List<String>> = emptyList(),
    /** Symbols held or sold that are in no group yet, by name. */
    val available: List<String> = emptyList(),
    /** Symbols in a group that are no longer held and were never sold, such as after a symbol change. */
    val unused: Set<String> = emptySet()
)

internal suspend fun loadIdenticalSymbols(investments: InvestmentRepository): IdenticalSymbolsUiState {
    val groups = investments.getIdenticalSymbolGroups()
    val used = (investments.getAllHeldLots().map { it.symbol } + investments.getAllSales().map { it.symbol } +
        investments.getShortTrades().sales.map { it.symbol })
        .map { it.trim().uppercase() }.toSet()
    val grouped = groups.flatten().toSet()
    return IdenticalSymbolsUiState(groups, (used - grouped).sorted(), grouped - used)
}

/** The line on the report saying which symbols are treated as identical, or null when none are. */
internal fun identicalSymbolsNote(groups: List<List<String>>): String? =
    if (groups.isEmpty()) null
    else "Treated as identical for wash sales: " + groups.joinToString("; ") { it.joinToString(", ") }

/**
 * Lets the user say which symbols are substantially identical for wash sales (TODO 3.6). Only symbols
 * already held or sold are offered, so a mistyped one can't be declared; nothing is suggested.
 */
@Composable
internal fun IdenticalSymbolsDialog(
    state: IdenticalSymbolsUiState,
    onAdd: (Set<String>) -> Unit,
    onRemove: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var picked by remember { mutableStateOf(emptySet<String>()) }
    // One that was picked and has since joined a group isn't offered any more.
    val selected = picked intersect state.available.toSet()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Identical Symbols") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Symbols in one group are treated as substantially identical: a loss on one is a wash sale when another is " +
                        "bought within 30 days, in any account. Whether two funds are is for you or your tax adviser to decide. " +
                        "A group applies to every year, including years you have already filed.",
                    style = MaterialTheme.typography.bodySmall
                )
                state.groups.forEach { group ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            group.joinToString(", ") { if (it in state.unused) "$it (not held or sold)" else it },
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { onRemove(group) }) { Text("Remove") }
                    }
                }
                Text("New group", style = MaterialTheme.typography.labelLarge)
                if (state.available.size < 2) {
                    Text(
                        "A group needs two symbols you hold or have sold that aren't in a group yet.",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    state.available.forEach { symbol ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().toggleable(
                                value = symbol in selected,
                                role = Role.Checkbox,
                                onValueChange = { picked = if (it) selected + symbol else selected - symbol }
                            )
                        ) {
                            Checkbox(checked = symbol in selected, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Text(symbol)
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            onAdd(selected)
                            picked = emptySet()
                        },
                        enabled = selected.size >= 2
                    ) { Text("Treat as Identical") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}
