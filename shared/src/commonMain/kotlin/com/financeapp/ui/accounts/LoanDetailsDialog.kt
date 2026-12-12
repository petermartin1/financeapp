package com.financeapp.ui.accounts

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
 * Loan/mortgage details (TODO 2.3): repayment terms, the next payment's interest/principal split,
 * the payoff projection (optionally with extra principal), the amortization schedule, and
 * recording the next payment from another account.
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
                        error = state.error,
                        onSave = { rate, payment, months, day ->
                            if (viewModel.saveTerms(rate, payment, months, day)) editing = false
                        }
                    )
                } else {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(
                            "${formatRateMilliPercent(terms.annualRateMilliPercent)} · ${formatCurrency(terms.monthlyPaymentCents)} a month on day ${terms.paymentDayOfMonth}",
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { editing = true }) { Text("Edit terms") }
                    }
                    LoanProjectionSection(state, viewModel)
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
    error: String?,
    onSave: (rate: String, payment: String, months: String, day: String) -> Unit
) {
    var rate by remember { mutableStateOf(initialRate) }
    var payment by remember { mutableStateOf(initialPayment) }
    var months by remember { mutableStateOf("") }
    var day by remember { mutableStateOf(initialDay) }
    OutlinedTextField(rate, { rate = it }, label = { Text("Interest rate (%)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        payment, { payment = it },
        label = { Text("Monthly payment (principal + interest)") },
        prefix = { Text("$") }, singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        months, { months = it },
        label = { Text("Or months left (calculates the payment)") },
        singleLine = true, modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(day, { day = it }, label = { Text("Payment day of month") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    Button(onClick = { onSave(rate, payment, months, day) }) { Text("Save terms") }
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
    Text("Next payment ${formatDate(next.date)}: ${formatCurrency(next.paymentCents)}", fontWeight = FontWeight.SemiBold)
    Text("Interest: ${formatCurrency(next.interestCents)}")
    Text("Principal: ${formatCurrency(next.principalCents)}")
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
        Button(onClick = { fromId?.let(viewModel::recordNextPayment) }, enabled = fromId != null) {
            Text("Record payment")
        }
    }

    Text("Schedule", style = MaterialTheme.typography.titleSmall)
    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
        items(projection.rows, key = { it.number }) { row -> ScheduleRow(row) }
    }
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

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

private fun formatDate(date: LocalDate): String = "${MONTHS[date.monthNumber - 1]} ${date.dayOfMonth}, ${date.year}"

private fun centsToPlain(cents: Long): String = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"
