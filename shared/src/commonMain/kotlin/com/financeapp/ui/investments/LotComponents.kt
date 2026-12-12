package com.financeapp.ui.investments

import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import java.util.Locale

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.LotAnalytics
import com.financeapp.ui.components.forms.DatePickerField
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import com.financeapp.ui.components.parsePositiveCents
import com.financeapp.ui.components.parsePositiveShares
import kotlin.math.roundToLong

@Composable
fun ManageLotsDialog(
    holding: Holding,
    analytics: List<LotAnalytics>,
    onDismiss: () -> Unit,
    onAddLot: (LocalDate, String?, Double, Long, String?, Boolean) -> Unit,
    onUpdateLot: (HoldingLot, LocalDate, String?, Double, Long, String?) -> Unit,
    onDeleteLot: (Long) -> Unit
) {
    val lots = analytics.map { it.lot }
    var showEditor by remember { mutableStateOf(false) }
    var editingLot by remember { mutableStateOf<HoldingLot?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Lots · ${holding.symbol}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (analytics.isEmpty()) {
                    Text(
                        text = "No lots recorded for this holding yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        items(analytics) { analytic ->
                            LotRow(
                                analytics = analytic,
                                onEdit = {
                                    editingLot = analytic.lot
                                    showEditor = true
                                },
                                onDelete = { onDeleteLot(analytic.lot.id) }
                            )
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        editingLot = null
                        showEditor = true
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add Lot")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )

    if (showEditor) {
        val initialDate = editingLot?.acquiredDate?.toLocalDate()
            ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val initialPurpose = editingLot?.purpose ?: ""
        val (initialShares, initialCost) = editingLot?.let { lotEditorPrefill(it) } ?: ("" to "")
        val initialNotes = editingLot?.notes ?: ""
        LotEditorDialog(
            title = if (editingLot == null) "Add Lot" else "Edit Lot",
            initialDate = initialDate,
            initialPurpose = initialPurpose,
            initialShares = initialShares,
            initialCostBasis = initialCost,
            initialNotes = initialNotes,
            showPaidFromCash = editingLot == null,
            onDismiss = { showEditor = false },
            onConfirm = { date, purpose, shares, costBasis, notes, paidFromCash ->
                if (editingLot == null) {
                    onAddLot(date, purpose, shares, costBasis, notes, paidFromCash)
                } else {
                    onUpdateLot(editingLot!!, date, purpose, shares, costBasis, notes)
                }
                showEditor = false
            }
        )
    }
}

@Composable
fun LotRow(
    analytics: LotAnalytics,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val lot = analytics.lot
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = formatLotDate(lot.acquiredDate),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = lot.purpose ?: "No purpose",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit lot")
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete lot",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("Shares", style = MaterialTheme.typography.labelSmall)
                    Text(formatHoldingShares(lot.shares), style = MaterialTheme.typography.bodyMedium)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Cost Basis", style = MaterialTheme.typography.labelSmall)
                    Text(formatHoldingCurrency(lot.costBasis), style = MaterialTheme.typography.bodyMedium)
                }
            }

            analytics.marketValue?.let { marketValue ->
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Market Value", style = MaterialTheme.typography.labelSmall)
                        Text(
                            formatHoldingCurrency(marketValue),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Gain/Loss", style = MaterialTheme.typography.labelSmall)
                        val gain = analytics.gainLoss ?: 0L
                        val color = if (gain >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        Text(
                            buildGainLossLabel(gain, analytics.gainLossPercent),
                            style = MaterialTheme.typography.bodyMedium,
                            color = color
                        )
                    }
                }
            }
            lot.notes?.takeIf { it.isNotBlank() }?.let { note ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun LotEditorDialog(
    title: String,
    initialDate: LocalDate,
    initialPurpose: String,
    initialShares: String,
    initialCostBasis: String,
    initialNotes: String,
    showPaidFromCash: Boolean = false,
    onDismiss: () -> Unit,
    // The last argument is whether the cost was paid from the account's cash; always false when
    // [showPaidFromCash] is off (editing an existing lot never writes a cash transaction).
    onConfirm: (LocalDate, String?, Double, Long, String?, Boolean) -> Unit
) {
    var date by remember { mutableStateOf(initialDate) }
    var purpose by remember { mutableStateOf(initialPurpose) }
    var shares by remember { mutableStateOf(initialShares) }
    var costBasis by remember { mutableStateOf(initialCostBasis) }
    var notes by remember { mutableStateOf(initialNotes) }
    var paidFromCash by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DatePickerField(
                    selectedDate = date,
                    onDateSelected = { date = it },
                    label = "Acquired Date",
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = purpose,
                    onValueChange = { purpose = it },
                    label = { Text("Purpose / Lot Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = shares,
                    onValueChange = { shares = it },
                    label = { Text("Shares *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = costBasis,
                    onValueChange = { costBasis = it },
                    label = { Text("Cost Basis *") },
                    prefix = { Text("$") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                )

                if (showPaidFromCash) {
                    PaidFromCashCheckbox(checked = paidFromCash, onCheckedChange = { paidFromCash = it })
                }
            }
        },
        confirmButton = {
            val isValid = parsePositiveShares(shares) != null && parsePositiveCents(costBasis) != null
            TextButton(
                onClick = {
                    val shareValue = parsePositiveShares(shares) ?: return@TextButton
                    val costValue = parsePositiveCents(costBasis) ?: return@TextButton
                    onConfirm(
                        date,
                        purpose.ifBlank { null },
                        shareValue,
                        costValue,
                        notes.ifBlank { null },
                        showPaidFromCash && paidFromCash
                    )
                },
                enabled = isValid
            ) {
                Text("Save")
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
 * "Paid from this account's cash": when on, adding the purchase also debits the investment
 * account's cash by its cost, so funding the account and buying don't count the money twice in
 * net worth. Turn it off to enter a position already held (TODO 0.4).
 */
@Composable
internal fun PaidFromCashCheckbox(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(8.dp))
        Text("Paid from this account's cash", style = MaterialTheme.typography.bodyMedium)
    }
}

private fun buildGainLossLabel(gainLoss: Long, percent: Double?): String {
    val sign = if (gainLoss >= 0) "+" else "-"
    val absValue = formatHoldingCurrency(kotlin.math.abs(gainLoss))
    val pct = percent?.let { " ${if (it >= 0) "+" else "-"}${String.format(Locale.ROOT, "%.2f", kotlin.math.abs(it))}%" } ?: ""
    return "$sign$absValue$pct"
}

internal fun formatHoldingCurrency(cents: Long): String {
    val absCents = kotlin.math.abs(cents)
    val wholeDollars = absCents / 100
    val centsPart = absCents % 100
    return "$${String.format(Locale.ROOT, "%,d", wholeDollars)}.${centsPart.toString().padStart(2, '0')}"
}

internal fun formatHoldingShares(shares: Double): String =
    String.format(Locale.ROOT, "%,.4f", shares)

internal fun formatLotDate(timestamp: Long): String =
    formatLocalDate(timestamp.toLocalDate())

internal fun formatLocalDate(date: LocalDate): String {
    val monthName = date.month.name.lowercase().replaceFirstChar { it.uppercase() }
    return "$monthName ${date.dayOfMonth}, ${date.year}"
}

/** A lot's acquired date: stored as UTC midnight of the calendar date (TODO 0.10). */
internal fun Long.toLocalDate(): LocalDate = toCalendarDate()

internal fun LocalDate.toEpochMillis(): Long = toStoredMillis()

/** Text pre-filled into the lot editor for [lot]: (shares, cost basis in dollars). */
internal fun lotEditorPrefill(lot: HoldingLot): Pair<String, String> =
    String.format(Locale.ROOT, "%.4f", lot.shares) to String.format(Locale.ROOT, "%.2f", lot.costBasis / 100.0)
