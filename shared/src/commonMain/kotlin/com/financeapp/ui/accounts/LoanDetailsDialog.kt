package com.financeapp.ui.accounts

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.financeapp.domain.loans.AmortizationRow
import com.financeapp.domain.loans.formatRateMilliPercent
import com.financeapp.ui.components.formatCurrency
import kotlinx.datetime.LocalDate

/**
 * Loan/mortgage details (TODO 2.3, 2.9): repayment terms with optional escrow, the next payment's
 * interest/principal/escrow split, the payoff projection (optionally with extra principal), the
 * amortization schedule, adjustable-rate changes, recording the next payment from another account,
 * and scheduling it monthly so each payment splits itself when entered.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoanDetailsDialog(
    viewModel: LoanViewModel,
    accountId: Long,
    onDismiss: () -> Unit
) {
    LaunchedEffect(accountId) { viewModel.load(accountId) }
    val state by viewModel.uiState.collectAsState()
    var editing by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Loan details: ${state.accountName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Owed: ${formatCurrency(state.owedCents)}", style = MaterialTheme.typography.titleMedium)
                val terms = state.terms
                if (state.isLoading) {
                    CircularProgressIndicator()
                } else if (terms == null || editing) {
                    LoanTermsForm(
                        initialRate = terms?.let { formatRateMilliPercent(it.annualRateMilliPercent).removeSuffix("%") }.orEmpty(),
                        initialPayment = terms?.let { centsToPlain(it.monthlyPaymentCents) }.orEmpty(),
                        initialDay = terms?.paymentDayOfMonth?.toString() ?: "1",
                        initialEscrow = terms?.escrowCents?.takeIf { it > 0 }?.let(::centsToPlain).orEmpty(),
                        error = state.error,
                        onSave = { rate, payment, months, day, escrow ->
                            if (viewModel.saveTerms(rate, payment, months, day, escrow)) editing = false
                        }
                    )
                } else {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        val escrowText = if (terms.escrowCents > 0) " + ${formatCurrency(terms.escrowCents)} escrow" else ""
                        Text(
                            "${formatRateMilliPercent(terms.annualRateMilliPercent)} · ${formatCurrency(terms.monthlyPaymentCents)} a month$escrowText on day ${terms.paymentDayOfMonth}",
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { editing = true }) { Text("Edit terms") }
                    }
                    LoanProjectionSection(state, viewModel)
                    RateChangesSection(state, viewModel)
                }
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun LoanTermsForm(
    initialRate: String,
    initialPayment: String,
    initialDay: String,
    initialEscrow: String,
    error: String?,
    onSave: (rate: String, payment: String, months: String, day: String, escrow: String) -> Unit
) {
    var rate by remember { mutableStateOf(initialRate) }
    var payment by remember { mutableStateOf(initialPayment) }
    var months by remember { mutableStateOf("") }
    var day by remember { mutableStateOf(initialDay) }
    var escrow by remember { mutableStateOf(initialEscrow) }
    OutlinedTextField(rate, { rate = it }, label = { Text("Interest rate (%)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        payment, { payment = it; months = "" },
        label = { Text("Monthly payment (principal + interest)") },
        prefix = { Text("$") }, singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        months, { months = it; payment = "" }, // one or the other, so it's clear which is used
        label = { Text("Or months left (calculates the payment)") },
        singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(day, { day = it }, label = { Text("Payment day of month") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        escrow, { escrow = it },
        label = { Text("Escrow each month (taxes, insurance)") },
        prefix = { Text("$") }, singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    Button(onClick = { onSave(rate, payment, months, day, escrow) }) { Text("Save terms") }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoanProjectionSection(state: LoanUiState, viewModel: LoanViewModel) {
    if (state.owedCents == 0L) {
        Text("Paid off", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        return
    }
    val projection = state.projection
    if (projection == null) {
        Text(
            "The payment doesn't cover the monthly interest, so this loan would never be paid off. Edit the terms.",
            color = MaterialTheme.colorScheme.error
        )
        return
    }
    val next = projection.rows.first()
    val escrow = state.terms?.escrowCents ?: 0L
    Text("Next payment ${formatDate(next.date)}: ${formatCurrency(next.paymentCents + escrow)}", fontWeight = FontWeight.SemiBold)
    Text("Interest: ${formatCurrency(next.interestCents)}")
    Text("Principal: ${formatCurrency(next.principalCents)}")
    if (escrow > 0) Text("Escrow: ${formatCurrency(escrow)}")
    Text("Payoff: ${projection.payoffDate?.let(::formatDate)} (${projection.paymentCount} payments)")
    Text("Interest remaining: ${formatCurrency(projection.totalInterestCents)}")

    var extraText by remember { mutableStateOf("") }
    OutlinedTextField(
        extraText,
        { extraText = it; viewModel.setExtraPrincipal(it) },
        label = { Text("Extra principal each month") },
        prefix = { Text("$") }, singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    state.extraProjection?.let { extra ->
        Text(
            "With extra: payoff ${extra.payoffDate?.let(::formatDate)} (${extra.paymentCount} payments), saves ${formatCurrency(state.interestSavedCents)} interest",
            color = MaterialTheme.colorScheme.primary
        )
    }

    // Record the next payment from another account
    var fromId by remember(state.paymentAccounts) { mutableStateOf(state.paymentAccounts.firstOrNull()?.id) }
    var expanded by remember { mutableStateOf(false) }
    if (state.paymentAccounts.isEmpty()) {
        Text("Add a checking or savings account to record payments from.", style = MaterialTheme.typography.bodySmall)
    } else {
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
            OutlinedTextField(
                value = state.paymentAccounts.firstOrNull { it.id == fromId }?.name.orEmpty(),
                onValueChange = {},
                readOnly = true,
                label = { Text("Pay from") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable)
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                state.paymentAccounts.forEach { account ->
                    DropdownMenuItem(text = { Text(account.name) }, onClick = { fromId = account.id; expanded = false })
                }
            }
        }
        Button(onClick = { fromId?.let(viewModel::recordNextPayment) }, enabled = fromId != null && !state.isRecordingPayment) {
            Text("Record payment")
        }
        val scheduled = state.scheduledPayment
        if (scheduled != null) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    "Scheduled from ${scheduled.fromAccountName}, next ${formatDate(scheduled.nextDate)}. Each payment splits itself when entered.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = viewModel::cancelScheduledPayments) { Text("Stop schedule") }
            }
        } else {
            OutlinedButton(onClick = { fromId?.let(viewModel::schedulePayments) }, enabled = fromId != null) {
                Text("Schedule monthly payment")
            }
        }
    }

    Text("Schedule", style = MaterialTheme.typography.titleSmall)
    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
        items(projection.rows, key = { it.number }) { row -> ScheduleRow(row) }
    }
}

/** Adjustable-rate (ARM) changes (TODO 2.9): each applies to payments dated on or after it. */
@Composable
private fun RateChangesSection(state: LoanUiState, viewModel: LoanViewModel) {
    Text("Rate changes", style = MaterialTheme.typography.titleSmall)
    if (state.rateChanges.isEmpty()) {
        Text("None. For an adjustable-rate loan, add each new rate from the date it applies.", style = MaterialTheme.typography.bodySmall)
    }
    state.rateChanges.forEach { change ->
        val label = formatDate(change.effectiveDate)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                "From $label: ${formatRateMilliPercent(change.annualRateMilliPercent)}" +
                    (change.monthlyPaymentCents?.let { " (payment ${formatCurrency(it)})" } ?: ""),
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { viewModel.deleteRateChange(change.id) }) {
                Icon(Icons.Default.Delete, contentDescription = "Remove rate change from $label")
            }
        }
    }
    var date by remember { mutableStateOf("") }
    var rate by remember { mutableStateOf("") }
    var payment by remember { mutableStateOf("") }
    OutlinedTextField(date, { date = it }, label = { Text("Rate change date (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(rate, { rate = it }, label = { Text("New rate (%)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        payment, { payment = it },
        label = { Text("New payment (optional, principal + interest)") },
        prefix = { Text("$") }, singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    OutlinedButton(onClick = {
        if (viewModel.addRateChange(date, rate, payment)) { date = ""; rate = ""; payment = "" }
    }) { Text("Add rate change") }
}

@Composable
private fun ScheduleRow(row: AmortizationRow) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        val style = MaterialTheme.typography.bodySmall
        Text("${row.number}. ${formatDate(row.date)}", style = style, modifier = Modifier.weight(1.4f))
        Text("Int ${formatCurrency(row.interestCents)}", style = style, modifier = Modifier.weight(1f))
        Text("Prin ${formatCurrency(row.principalCents)}", style = style, modifier = Modifier.weight(1f))
        Text("Left ${formatCurrency(row.remainingCents)}", style = style, modifier = Modifier.weight(1.2f))
    }
}

private fun formatDate(date: LocalDate): String = formatDateShort(date)

private fun centsToPlain(cents: Long): String = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"
