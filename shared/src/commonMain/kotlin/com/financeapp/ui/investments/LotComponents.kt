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
import com.financeapp.domain.model.LotSale
import com.financeapp.ui.components.parseDecimalToCents
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import com.financeapp.ui.components.forms.DatePickerField
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import com.financeapp.ui.components.ConfirmDeleteDialog
import com.financeapp.ui.components.formatCentsToDecimal
import com.financeapp.ui.components.parseNonNegativeCents
import com.financeapp.ui.components.parsePositiveShares
import kotlin.math.roundToLong

/** Under a lot whose purchase date is unknown (TODO 0.44b): what to do about it. */
internal const val LOT_DATE_UNKNOWN_PROMPT =
    "Edit this lot to enter the date you bought these shares. Until then, gains on them may be counted as the wrong term."

/** In the lot editor for a lot whose purchase date is unknown (TODO 0.44b). */
internal const val LOT_EDITOR_DATE_UNKNOWN_WARNING =
    "Purchase date unknown. The date below is a placeholder: enter the date you bought these shares. Saving confirms the date."

@Composable
fun ManageLotsDialog(
    holding: Holding,
    analytics: List<LotAnalytics>,
    onDismiss: () -> Unit,
    onAddLot: (LocalDate, String?, Double, Long, String?, Boolean) -> Unit,
    onUpdateLot: (HoldingLot, LocalDate, String?, Double, Long, String?) -> Unit,
    onDeleteLot: (Long) -> Unit,
    // Recorded sales of this holding, newest first, and the sell action (TODO 3.1). The Sell
    // button shows only when [onSell] is given.
    sales: List<LotSale> = emptyList(),
    onSell: ((SaleInput) -> Unit)? = null,
    // Undoes the sale a row belongs to, given any of its row ids (TODO 3.5). Each sale row gets an
    // Undo button, which asks first, only when this is given.
    onUndoSale: ((Long) -> Unit)? = null,
    // Marks a lot, by id, as having its basis reported to the IRS or not (TODO 3.6).
    onSetLotCovered: ((Long, Boolean) -> Unit)? = null
) {
    val lots = analytics.map { it.lot }
    var showEditor by remember { mutableStateOf(false) }
    var showSell by remember { mutableStateOf(false) }
    var undoing by remember { mutableStateOf<LotSale?>(null) }
    val undoAction: ((LotSale) -> Unit)? = onUndoSale?.let { { sale: LotSale -> undoing = sale } }
    var editingLot by remember { mutableStateOf<HoldingLot?>(null) }
    var deletingLot by remember { mutableStateOf<HoldingLot?>(null) }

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
                                onDelete = { deletingLot = analytic.lot },
                                onSetCovered = onSetLotCovered?.let { set -> { covered -> set(analytic.lot.id, covered) } }
                            )
                        }
                        if (sales.isNotEmpty()) {
                            item {
                                Text(
                                    "Sales",
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            }
                            items(sales) { sale -> SaleRow(sale, onUndo = undoAction?.let { { it(sale) } }) }
                        }
                    }
                }
                if (analytics.isEmpty() && sales.isNotEmpty()) {
                    Text("Sales", style = MaterialTheme.typography.titleSmall)
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        items(sales) { sale -> SaleRow(sale, onUndo = undoAction?.let { { it(sale) } }) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            editingLot = null
                            showEditor = true
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Add Lot")
                    }
                    if (onSell != null) {
                        OutlinedButton(
                            onClick = { showSell = true },
                            enabled = lots.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Sell Shares")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        }
    )

    deletingLot?.let { lot ->
        ConfirmDeleteDialog(
            title = "Delete this lot?",
            message = "The ${formatHoldingShares(lot.shares)} shares of ${holding.symbol} bought ${formatLotDate(lot.acquiredDate)} " +
                "are removed from the holding. This can't be undone. If you sold them, use Sell Shares instead.",
            onConfirm = { onDeleteLot(lot.id); deletingLot = null },
            onDismiss = { deletingLot = null }
        )
    }

    val undoTarget = undoing
    if (undoTarget != null && onUndoSale != null) {
        UndoSaleDialog(
            symbol = holding.symbol,
            rows = rowsOfSale(undoTarget, sales),
            onDismiss = { undoing = null },
            onConfirm = {
                onUndoSale(undoTarget.id)
                undoing = null
            }
        )
    }

    if (showSell && onSell != null) {
        SellSharesDialog(
            symbol = holding.symbol,
            lots = lots,
            initialDate = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date,
            onDismiss = { showSell = false },
            onConfirm = {
                onSell(it)
                showSell = false
            }
        )
    }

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
            initialDateUnknown = editingLot?.dateUnknown == true,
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
    onDelete: () -> Unit,
    // Shows a "Basis reported to the IRS" checkbox when given (TODO 3.6).
    onSetCovered: ((Boolean) -> Unit)? = null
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
                    if (lot.dateUnknown) {
                        Text(
                            text = "Purchase date unknown",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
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
                    Text(formatHoldingCurrency(analytics.adjustedCostBasis), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (lot.dateUnknown) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = LOT_DATE_UNKNOWN_PROMPT,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (analytics.washSaleAdjustment != 0L) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Includes ${formatHoldingCurrency(analytics.washSaleAdjustment)} wash-sale adjustment" +
                        (analytics.washHoldingStart?.let { "; holding period from ${formatLocalDate(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
            if (onSetCovered != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .toggleable(value = lot.covered, role = Role.Checkbox, onValueChange = onSetCovered)
                ) {
                    Checkbox(checked = lot.covered, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Basis reported to the IRS", style = MaterialTheme.typography.bodySmall)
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
    // The lot's purchase date is unknown (TODO 0.44b): say the date is a placeholder to replace.
    initialDateUnknown: Boolean = false,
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
                if (initialDateUnknown) {
                    Text(
                        LOT_EDITOR_DATE_UNKNOWN_WARNING,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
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
            val isValid = parsePositiveShares(shares) != null && parseNonNegativeCents(costBasis) != null
            TextButton(
                onClick = {
                    val shareValue = parsePositiveShares(shares) ?: return@TextButton
                    val costValue = parseNonNegativeCents(costBasis) ?: return@TextButton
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

/** What the Sell Shares dialog collects (TODO 3.1). [lotId] null means oldest lots first (FIFO). */
data class SaleInput(
    val date: LocalDate,
    val shares: Double,
    val proceeds: Long,
    val lotId: Long?,
    val depositToCash: Boolean
)

/**
 * Records a sale: date, shares, total proceeds after fees, which lot to sell from (oldest first by
 * default) and whether the proceeds go to the account's cash (on by default, mirroring "Paid from
 * this account's cash" on a purchase). Save is enabled only for a sale the chosen lots can cover.
 */
@Composable
fun SellSharesDialog(
    symbol: String,
    lots: List<HoldingLot>,
    initialDate: LocalDate,
    onDismiss: () -> Unit,
    onConfirm: (SaleInput) -> Unit
) {
    var date by remember { mutableStateOf(initialDate) }
    var shares by remember { mutableStateOf("") }
    var proceeds by remember { mutableStateOf("") }
    var lotId by remember { mutableStateOf<Long?>(null) }
    var depositToCash by remember { mutableStateOf(true) }

    val available = saleSharesAvailable(lots, date, lotId)
    val shareValue = parsePositiveShares(shares)
    val proceedsValue = parseDecimalToCents(proceeds)?.takeIf { it >= 0 }
    val tooMany = shareValue != null && shareValue > available + 1e-6
    val isValid = shareValue != null && !tooMany && proceedsValue != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sell $symbol") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())
            ) {
                DatePickerField(
                    selectedDate = date,
                    onDateSelected = { date = it },
                    label = "Sale Date",
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = shares,
                    onValueChange = { shares = it },
                    label = { Text("Shares Sold *") },
                    singleLine = true,
                    isError = tooMany,
                    supportingText = { Text("${formatHoldingShares(available)} shares available") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = proceeds,
                    onValueChange = { proceeds = it },
                    label = { Text("Proceeds after fees *") },
                    prefix = { Text("$") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Sell from", style = MaterialTheme.typography.labelLarge)
                SaleLotOption("Oldest lots first (FIFO)", selected = lotId == null) { lotId = null }
                lots.forEach { lot ->
                    val label = buildString {
                        append(formatLotDate(lot.acquiredDate))
                        append(" · ")
                        append(formatHoldingShares(lot.shares))
                        append(" sh")
                        lot.purpose?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                        if (lot.dateUnknown) append(" · date unknown")
                    }
                    SaleLotOption(label, selected = lotId == lot.id) { lotId = lot.id }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = depositToCash, role = Role.Checkbox, onValueChange = { depositToCash = it })
                ) {
                    Checkbox(checked = depositToCash, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Deposit proceeds to this account's cash", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!isValid) return@TextButton
                    onConfirm(SaleInput(date, shareValue!!, proceedsValue!!, lotId, depositToCash))
                },
                enabled = isValid
            ) {
                Text("Record Sale")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun SaleLotOption(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Shares a sale on [date] can take: the chosen lot's, or every lot bought by then (FIFO). A lot whose
 * purchase date is unknown counts on any date, as its stored date is only a placeholder.
 */
internal fun saleSharesAvailable(lots: List<HoldingLot>, date: LocalDate, lotId: Long?): Double =
    lots.filter { (lotId == null || it.id == lotId) && (it.dateUnknown || it.acquiredDate.toLocalDate() <= date) }.sumOf { it.shares }

/**
 * The rows of the sale [sale] belongs to (TODO 3.5): those sharing its group, or just [sale] for
 * one recorded before undo support.
 */
internal fun rowsOfSale(sale: LotSale, sales: List<LotSale>): List<LotSale> =
    if (sale.saleGroupId == null) listOf(sale) else sales.filter { it.saleGroupId == sale.saleGroupId }

/** What undoing a sale will do, for the confirmation (TODO 3.5). */
internal fun undoSaleMessage(symbol: String, rows: List<LotSale>): String {
    val first = rows.first()
    val lots = if (rows.size == 1) "the lot they came from" else "the ${rows.size} lots they came from"
    val restore = "Puts the ${formatHoldingShares(rows.sumOf { it.shares })} shares of $symbol sold on " +
        "${formatLotDate(first.saleDate)} back in $lots and deletes the sale's record."
    val cash = when {
        rows.any { it.cashTransactionId != null } ->
            "The ${formatHoldingCurrency(rows.sumOf { it.proceeds })} \"Sell $symbol\" deposit is removed from this account's cash."
        first.saleGroupId == null ->
            "This sale was recorded before undo was available, so a \"Sell $symbol\" deposit it made stays in the register; delete it there if needed."
        else -> "No cash deposit was recorded with this sale."
    }
    return "$restore\n\n$cash"
}

/** Asks before undoing a sale (TODO 3.5); [rows] are all the lot rows of that one sale. */
@Composable
fun UndoSaleDialog(symbol: String, rows: List<LotSale>, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Undo Sale?") },
        text = { Text(undoSaleMessage(symbol, rows)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Undo Sale") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** One recorded sale: shares, dates, proceeds and the realized gain or loss; [onUndo] adds an Undo button. */
@Composable
fun SaleRow(sale: LotSale, onUndo: (() -> Unit)? = null) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Sold ${formatHoldingShares(sale.shares)} on ${formatLotDate(sale.saleDate)}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "Bought ${formatLotDate(sale.acquiredDate)}" + (if (sale.dateUnknown) " (date unknown)" else "") +
                        (sale.lotPurpose?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(formatHoldingCurrency(sale.proceeds), style = MaterialTheme.typography.bodyMedium)
                val gain = sale.gainLoss
                Text(
                    buildGainLossLabel(gain, null),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (gain >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
            if (onUndo != null) {
                TextButton(onClick = onUndo) { Text("Undo") }
            }
        }
    }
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

/** At least 4 decimals and up to 8, so a small or fractional holding is never shown as more or less than it is. */
internal fun formatHoldingShares(shares: Double): String {
    val decimals = java.math.BigDecimal.valueOf(shares).setScale(8, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros().scale().coerceIn(4, 8)
    return String.format(Locale.ROOT, "%,.${decimals}f", shares)
}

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
    java.math.BigDecimal.valueOf(lot.shares).let { if (it.scale() < 4) it.setScale(4) else it }.toPlainString() to formatCentsToDecimal(lot.costBasis)
