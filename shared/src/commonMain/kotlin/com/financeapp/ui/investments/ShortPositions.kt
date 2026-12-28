package com.financeapp.ui.investments

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.OtherGain
import com.financeapp.domain.model.ShortPosition
import com.financeapp.domain.model.ShortSale
import com.financeapp.domain.model.ShortTrades
import com.financeapp.domain.time.toCalendarDate
import com.financeapp.ui.components.formatCurrency

/** On a short sale with no price (TODO 3.7). */
internal const val SHORT_NO_PRICE_NOTE = "No price: counted at what it was sold for"

/** An open short sale among the holdings: what buying the shares back would cost, as a negative value (TODO 3.7). */
@Composable
internal fun ShortPositionItem(position: ShortPosition, onUpdatePrice: () -> Unit, onUseQuotesAgain: () -> Unit) {
    var showMenu by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text("${position.symbol} (sold short)", fontWeight = FontWeight.Bold) },
        supportingContent = {
            Column {
                Text(position.name.orEmpty())
                Text(
                    "${formatHoldingShares(position.shares)} shares owed @ ${position.currentPrice?.let { formatCurrency(it) } ?: "—"} · " +
                        "sold for ${formatCurrency(position.proceeds)}",
                    style = MaterialTheme.typography.bodySmall
                )
                if (position.isManualPrice) ManualPriceLabel()
                Text(
                    position.accountName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (position.currentPrice == null) {
                    Text(SHORT_NO_PRICE_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (position.alsoHeld) {
                    Text(
                        "${position.symbol} is also held: special tax rules apply that the app doesn't work out",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Text(formatCurrency(-position.liability), fontWeight = FontWeight.Bold)
                val gain = position.gainLoss
                Text(
                    gain?.let { formatCurrency(it) } ?: "—",
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        gain == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        gain >= 0 -> Color(0xFF4CAF50)
                        else -> Color(0xFFF44336)
                    }
                )
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More for ${position.symbol} sold short")
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(text = { Text("Update Price") }, onClick = { showMenu = false; onUpdatePrice() })
                        if (position.isManualPrice) {
                            DropdownMenuItem(text = { Text("Use quotes again") }, onClick = { showMenu = false; onUseQuotesAgain() })
                        }
                    }
                }
            }
        }
    )
    HorizontalDivider()
}

/** One undo waiting for a yes: what it says and what it does. */
private class PendingUndo(val message: String, val run: () -> Unit)

/** Every recorded short sale and cover, each with an Undo that asks first (TODO 3.7). */
@Composable
internal fun ShortTradesDialog(
    trades: ShortTrades,
    accountNames: Map<Long, String>,
    onUndoSale: (Long) -> Unit,
    onUndoCover: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    var pending by remember { mutableStateOf<PendingUndo?>(null) }
    val covers = remember(trades) { trades.covers.groupBy { it.groupId ?: -it.id }.values.toList() }

    @Composable
    fun TradeRow(title: String, detail: String, accountId: Long, undo: PendingUndo) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title)
                Text(
                    listOfNotNull(detail, accountNames[accountId]).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = { pending = undo }) { Text("Undo") }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Short Trades") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (covers.isNotEmpty()) item { Text("Covers", style = MaterialTheme.typography.titleSmall) }
                items(covers) { rows ->
                    TradeRow(
                        coverTitle(rows), "Cost ${formatCurrency(rows.sumOf { it.costBasis })} · Gain or loss ${formatCurrency(rows.sumOf { it.gainLoss })}",
                        rows.first().accountId,
                        PendingUndo("The shares are owed again, and the Buy to cover transaction is deleted.") { onUndoCover(rows.first().id) }
                    )
                }
                if (trades.sales.isNotEmpty()) item { Text("Short sales", style = MaterialTheme.typography.titleSmall) }
                items(trades.sales) { short ->
                    TradeRow(
                        "${formatHoldingShares(short.soldShares)} ${short.symbol} sold short ${short.openedDate.toCalendarDate()}", shortSaleDetail(short),
                        short.accountId,
                        PendingUndo("The short sale and its Sell short transaction are deleted.") { onUndoSale(short.id) }
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )

    pending?.let { undo ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Undo Trade?") },
            text = { Text(undo.message) },
            confirmButton = { TextButton(onClick = { pending = null; undo.run() }) { Text("Undo Trade") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
        )
    }
}

private fun coverTitle(rows: List<OtherGain>): String =
    "${formatHoldingShares(rows.sumOf { it.shares })} ${rows.first().symbol} covered ${rows.first().gainDate.toCalendarDate()}"

private fun shortSaleDetail(short: ShortSale): String =
    "Sold for ${formatCurrency(short.soldProceeds)} · " + if (short.isOpen) "${formatHoldingShares(short.shares)} still owed" else "covered"
