package com.financeapp.ui.transactions

import java.util.Locale

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.AmountEditContext
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Tag
import com.financeapp.domain.model.TransactionWithDetails
import kotlin.math.abs
import com.financeapp.ui.components.parsePositiveCents
import com.financeapp.ui.components.formatCentsToDecimal
import kotlin.math.roundToLong
import com.financeapp.ui.categories.CategoriesViewModel
import com.financeapp.ui.tags.TagsViewModel
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTransactionDialog(
    onDismiss: () -> Unit,
    onConfirm: (
        amount: Long,
        payee: String?,
        categoryId: Long?,
        memo: String?,
        date: LocalDate,
        isCleared: Boolean,
        tagIds: List<Long>,
        splits: List<SplitItem>
    ) -> Unit,
    currentAccountId: Long = 0,
    accounts: List<Account> = emptyList(),
    onTransfer: ((amount: Long, toAccountId: Long, memo: String?, date: LocalDate) -> Unit)? = null,
    prefill: TransactionPrefill? = null
) {
    val categoriesViewModel: CategoriesViewModel = koinInject()
    val categoriesState by categoriesViewModel.uiState.collectAsState()
    val tagsViewModel: TagsViewModel = koinInject()
    val tagsState by tagsViewModel.uiState.collectAsState()
    val payeeRepository: com.financeapp.domain.repository.PayeeRepository = koinInject()
    val allPayees by payeeRepository.getAllPayees().collectAsState(initial = emptyList())

    var amountText by remember { mutableStateOf(prefill?.amount?.takeIf { it != 0L }?.let { formatCentsToDecimal(abs(it)) } ?: "") }
    // 0=Expense, 1=Income, 2=Transfer
    var transactionType by remember { mutableStateOf(if ((prefill?.amount ?: 0L) > 0L) 1 else 0) }
    var payee by remember { mutableStateOf("") }
    var payeeExpanded by remember { mutableStateOf(false) }
    var memo by remember { mutableStateOf(prefill?.memo ?: "") }
    var isCleared by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf<Category?>(null) }
    var categoryExpanded by remember { mutableStateOf(false) }
    var selectedToAccount by remember { mutableStateOf<Account?>(null) }
    var toAccountExpanded by remember { mutableStateOf(false) }
    var selectedTagIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showDatePicker by remember { mutableStateOf(false) }
    var isSplit by remember { mutableStateOf(false) }
    var splitLines by remember { mutableStateOf(listOf(SplitLineDraft(), SplitLineDraft())) }

    // Default to today
    val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    var selectedDate by remember { mutableStateOf(today) }

    // A template's payee and category are ids; apply them once the lists have loaded.
    var prefillPayeeApplied by remember { mutableStateOf(prefill?.payeeId == null) }
    LaunchedEffect(allPayees) {
        if (!prefillPayeeApplied) {
            allPayees.firstOrNull { it.id == prefill?.payeeId }?.let {
                if (payee.isEmpty()) payee = it.name
                prefillPayeeApplied = true
            }
        }
    }
    var prefillCategoryApplied by remember { mutableStateOf(prefill?.categoryId == null) }
    LaunchedEffect(categoriesState.categories) {
        if (!prefillCategoryApplied) {
            categoriesState.categories.firstOrNull { it.id == prefill?.categoryId }?.let { category ->
                prefillCategoryApplied = true
                val type = when (category.type) {
                    CategoryType.EXPENSE -> 0
                    CategoryType.INCOME -> 1
                    else -> null
                }
                // Only when the template's amount sign doesn't contradict the category's type.
                if (type != null && (prefill?.amount == null || prefill.amount == 0L || type == transactionType)) {
                    transactionType = type
                    if (selectedCategory == null) selectedCategory = category
                }
            }
        }
    }

    // Filter categories based on expense/income
    val availableCategories = categoriesState.categories.filter {
        when (transactionType) {
            0 -> it.type == CategoryType.EXPENSE
            1 -> it.type == CategoryType.INCOME
            else -> false
        }
    }

    val signedAmount = parsePositiveCents(amountText)?.let { if (transactionType == 0) -it else it }
    val splitCheck = checkSplitDraft(signedAmount ?: 0L, splitLines)
    val splitActive = isSplit && transactionType != 2

    // Filter out current account from transfer targets
    val transferAccounts = accounts.filter { it.id != currentAccountId }

    // Filter payees based on text input for autocomplete
    val filteredPayees = remember(payee, allPayees) {
        if (payee.isBlank()) {
            allPayees.take(10) // Show first 10 when empty
        } else {
            allPayees.filter { it.name.contains(payee, ignoreCase = true) }.take(10)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Transaction") },
        text = {
            Column(
                modifier = Modifier.width(560.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Transaction type toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = transactionType == 0,
                        onClick = {
                            if (transactionType != 0) splitLines = splitLines.map { it.copy(categoryId = null) }
                            transactionType = 0
                            selectedCategory = null
                        },
                        label = { Text("Expense") }
                    )
                    FilterChip(
                        selected = transactionType == 1,
                        onClick = {
                            if (transactionType != 1) splitLines = splitLines.map { it.copy(categoryId = null) }
                            transactionType = 1
                            selectedCategory = null
                        },
                        label = { Text("Income") }
                    )
                    if (onTransfer != null && transferAccounts.isNotEmpty()) {
                        FilterChip(
                            selected = transactionType == 2,
                            onClick = {
                                transactionType = 2
                                selectedCategory = null
                            },
                            label = { Text("Transfer") }
                        )
                    }
                }

                OutlinedTextField(
                    value = amountText,
                    onValueChange = { value ->
                        // Only allow digits and one decimal point
                        if (value.isEmpty() || value.matches(Regex("^\\d*\\.?\\d{0,2}$"))) {
                            amountText = value
                        }
                    },
                    label = { Text("Amount") },
                    prefix = { Text("$") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )

                if (transactionType == 2) {
                    // Transfer: show account selector
                    ExposedDropdownMenuBox(
                        expanded = toAccountExpanded,
                        onExpandedChange = { toAccountExpanded = it }
                    ) {
                        OutlinedTextField(
                            value = selectedToAccount?.name ?: "",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Transfer To") },
                            placeholder = { Text("Select account") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = toAccountExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        )

                        ExposedDropdownMenu(
                            expanded = toAccountExpanded,
                            onDismissRequest = { toAccountExpanded = false }
                        ) {
                            transferAccounts.forEach { account ->
                                DropdownMenuItem(
                                    text = { Text(account.name) },
                                    onClick = {
                                        selectedToAccount = account
                                        toAccountExpanded = false
                                    }
                                )
                            }
                        }
                    }
                } else {
                    // Regular transaction: show payee (free text with suggestions)
                    Column {
                        OutlinedTextField(
                            value = payee,
                            onValueChange = {
                                payee = it
                                payeeExpanded = it.isNotEmpty() && filteredPayees.isNotEmpty()
                            },
                            label = { Text("Payee") },
                            placeholder = { Text("Type payee name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        // Show suggestions as chips below the field
                        if (payeeExpanded && filteredPayees.isNotEmpty()) {
                            Text(
                                text = "Suggestions:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                filteredPayees.take(5).forEach { payeeItem ->
                                    SuggestionChip(
                                        onClick = {
                                            payee = payeeItem.name
                                            payeeExpanded = false
                                        },
                                        label = { Text(payeeItem.name) }
                                    )
                                }
                            }
                        }
                    }

                    SplitToggle(
                        isSplit = isSplit,
                        onToggle = {
                            if (!isSplit) {
                                // Start the first line from the chosen category.
                                splitLines = listOf(SplitLineDraft(categoryId = selectedCategory?.id), SplitLineDraft())
                            }
                            isSplit = !isSplit
                        }
                    )
                    if (isSplit) {
                        SplitEditor(
                            lines = splitLines,
                            onLinesChange = { splitLines = it },
                            categories = availableCategories,
                            check = splitCheck
                        )
                    } else if (availableCategories.isNotEmpty()) {
                        // Category dropdown
                        ExposedDropdownMenuBox(
                            expanded = categoryExpanded,
                            onExpandedChange = { categoryExpanded = it }
                        ) {
                            OutlinedTextField(
                                value = selectedCategory?.name ?: "",
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Category") },
                                placeholder = { Text("Select category") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryExpanded) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            )

                            ExposedDropdownMenu(
                                expanded = categoryExpanded,
                                onDismissRequest = { categoryExpanded = false }
                            ) {
                                availableCategories.forEach { category ->
                                    DropdownMenuItem(
                                        text = { Text(category.name) },
                                        onClick = {
                                            selectedCategory = category
                                            categoryExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = memo,
                    onValueChange = { memo = it },
                    label = { Text("Memo (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Date picker
                OutlinedTextField(
                    value = "${selectedDate.monthNumber}/${selectedDate.dayOfMonth}/${selectedDate.year}",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Date") },
                    trailingIcon = {
                        IconButton(onClick = { showDatePicker = true }) {
                            Icon(Icons.Default.DateRange, contentDescription = "Select date")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                // Tags selector
                if (tagsState.tags.isNotEmpty()) {
                    Column {
                        Text(
                            text = "Tags",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(tagsState.tags) { tag ->
                                FilterChip(
                                    selected = selectedTagIds.contains(tag.id),
                                    onClick = {
                                        selectedTagIds = if (selectedTagIds.contains(tag.id)) {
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
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isCleared,
                        onCheckedChange = { isCleared = it }
                    )
                    Text("Cleared")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val cents = parsePositiveCents(amountText) ?: return@TextButton

                    if (transactionType == 2 && onTransfer != null && selectedToAccount != null) {
                        // Transfer
                        onTransfer(
                            cents,
                            selectedToAccount!!.id,
                            memo.ifBlank { null },
                            selectedDate
                        )
                    } else {
                        // Regular transaction
                        var amount = cents
                        if (transactionType == 0) amount = -amount // Expense is negative

                        onConfirm(
                            amount,
                            payee.ifBlank { null },
                            if (splitActive) null else selectedCategory?.id,
                            memo.ifBlank { null },
                            selectedDate,
                            isCleared,
                            selectedTagIds.toList(),
                            if (splitActive) splitCheck.splits.orEmpty() else emptyList()
                        )
                    }
                },
                enabled = parsePositiveCents(amountText) != null &&
                    (transactionType != 2 || selectedToAccount != null) &&
                    (!splitActive || splitCheck.splits != null)
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )

    // Date picker dialog
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = selectedDate.toEpochDays() * 24 * 60 * 60 * 1000L
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val days = millis / (24 * 60 * 60 * 1000L)
                        selectedDate = LocalDate.fromEpochDays(days.toInt())
                    }
                    showDatePicker = false
                }) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditTransactionDialog(
    transaction: TransactionWithDetails,
    onDismiss: () -> Unit,
    onSave: (
        categoryId: Long?,
        memo: String?,
        date: LocalDate,
        isCleared: Boolean,
        tagIds: List<Long>,
        /** New split lines; empty = remove the split; null = splits untouched. */
        splits: List<SplitItem>?,
        /** Signed cents, the transaction's own direction kept (TODO 0.44c). */
        amount: Long
    ) -> Unit,
    onDelete: () -> Unit,
    initialTagIds: List<Long> = emptyList()
) {
    val categoriesViewModel: CategoriesViewModel = koinInject()
    val categoriesState by categoriesViewModel.uiState.collectAsState()
    val tagsViewModel: TagsViewModel = koinInject()
    val tagsState by tagsViewModel.uiState.collectAsState()

    val txn = transaction.transaction
    val isExpense = txn.amount < 0

    var memo by remember { mutableStateOf(txn.memo ?: "") }
    var isCleared by remember { mutableStateOf(txn.isCleared) }
    var selectedCategory by remember {
        mutableStateOf(categoriesState.categories.find { it.id == txn.categoryId })
    }
    var categoryExpanded by remember { mutableStateOf(false) }
    var selectedTagIds by remember { mutableStateOf(initialTagIds.toSet()) }
    var showDatePicker by remember { mutableStateOf(false) }
    var selectedDate by remember { mutableStateOf(txn.date) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var showRemoveSplitConfirmation by remember { mutableStateOf(false) }
    var showUnreconcileConfirmation by remember { mutableStateOf(false) }
    var reconciledAmountWarning by remember { mutableStateOf<String?>(null) }

    // The amount is edited unsigned, in the transaction's own direction (TODO 0.44c). Whether it can
    // change at all (trades are locked) and which transfer side follows load with the splits.
    var amountText by remember { mutableStateOf(formatCentsToDecimal(abs(txn.amount))) }
    var amountContext by remember { mutableStateOf<AmountEditContext?>(null) }
    val amountEditable = amountContext?.let { it.lockedReason == null } ?: false
    val newAmount: Long? = if (!amountEditable) txn.amount
        else parsePositiveCents(amountText)?.takeIf { it != 0L }?.let { if (isExpense) -it else it }

    // Existing split lines, loaded once; the split switch appears after they load so saving can
    // never clobber splits it hasn't seen.
    val transactionRepository: com.financeapp.domain.repository.TransactionRepository = koinInject()
    var initialSplits by remember { mutableStateOf<List<SplitItem>?>(null) }
    var isSplit by remember { mutableStateOf(false) }
    var splitLines by remember { mutableStateOf(listOf(SplitLineDraft(), SplitLineDraft())) }
    LaunchedEffect(txn.id) {
        amountContext = transactionRepository.getAmountEditContext(txn.id)
        val loaded = transactionRepository.getSplitsByTransactionIds(listOf(txn.id))[txn.id].orEmpty()
        if (loaded.isNotEmpty()) {
            splitLines = splitDraftsFrom(loaded, txn.amount)
            isSplit = true
        }
        initialSplits = loaded
    }
    // A changed total shows the difference as unassigned in the split editor until the lines add up (0.44c).
    val splitCheck = checkSplitDraft(newAmount ?: txn.amount, splitLines, txn.id)

    // Attachments are saved as soon as they're added or removed, independent of Save/Cancel (TODO 5.5).
    val attachmentsViewModel: AttachmentsViewModel = koinInject()
    LaunchedEffect(txn.id) { attachmentsViewModel.load(txn.id) }
    DisposableEffect(attachmentsViewModel) { onDispose { attachmentsViewModel.cleanup() } }

    // Keep the selected category in sync with the live list (R21): resolve it once categories
    // load, and drop it if it was deleted elsewhere while this dialog was open so we never save
    // a stale category id.
    LaunchedEffect(categoriesState.categories) {
        val current = selectedCategory
        if (current != null) {
            if (categoriesState.categories.none { it.id == current.id }) {
                selectedCategory = null
            }
        } else if (txn.categoryId != null) {
            selectedCategory = categoriesState.categories.find { it.id == txn.categoryId }
        }
    }

    // Filter categories based on expense/income
    val availableCategories = categoriesState.categories.filter {
        if (isExpense) it.type == CategoryType.EXPENSE else it.type == CategoryType.INCOME
    }

    fun save() {
        val loaded = initialSplits
        onSave(
            selectedCategory?.id,
            memo.ifBlank { null },
            selectedDate,
            isCleared,
            selectedTagIds.toList(),
            when {
                loaded == null -> null
                isSplit -> splitCheck.splits
                loaded.isNotEmpty() -> emptyList()
                else -> null
            },
            newAmount ?: txn.amount
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Transaction") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Display payee and amount (read-only)
                Text(
                    text = transactionDisplayTitle(transaction.payeeName, txn.importedName, txn.memo),
                    style = MaterialTheme.typography.titleMedium
                )
                if (amountEditable) {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { value ->
                            if (value.isEmpty() || value.matches(Regex("^\\d*\\.?\\d{0,2}$"))) amountText = value
                        },
                        label = { Text("Amount") },
                        prefix = { Text("$") },
                        singleLine = true,
                        isError = newAmount == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    amountContext?.transferAccountName?.let { other ->
                        Text(
                            text = "The other side of this transfer, in $other, changes to match.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Text(
                        text = "$${String.format(Locale.ROOT, "%.2f", abs(txn.amount) / 100.0)}",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (isExpense) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    amountContext?.lockedReason?.let { reason ->
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                txn.importedName?.takeIf { it.isNotBlank() }?.let { imported ->
                    Text(
                        text = "Imported as: $imported",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (initialSplits != null) {
                    SplitToggle(
                        isSplit = isSplit,
                        onToggle = {
                            if (isSplit && !initialSplits.isNullOrEmpty()) {
                                // Turning off saved splits deletes them on Save: ask first (0.31).
                                showRemoveSplitConfirmation = true
                            } else {
                                if (!isSplit && initialSplits.isNullOrEmpty()) {
                                    splitLines = listOf(SplitLineDraft(categoryId = selectedCategory?.id), SplitLineDraft())
                                }
                                isSplit = !isSplit
                            }
                        }
                    )
                }
                if (isSplit) {
                    SplitEditor(
                        lines = splitLines,
                        onLinesChange = { splitLines = it },
                        categories = availableCategories,
                        check = splitCheck
                    )
                } else if (availableCategories.isNotEmpty()) {
                    // Category dropdown
                    ExposedDropdownMenuBox(
                        expanded = categoryExpanded,
                        onExpandedChange = { categoryExpanded = it }
                    ) {
                        OutlinedTextField(
                            value = selectedCategory?.name ?: "",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Category") },
                            placeholder = { Text("Select category") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        )

                        ExposedDropdownMenu(
                            expanded = categoryExpanded,
                            onDismissRequest = { categoryExpanded = false }
                        ) {
                            availableCategories.forEach { category ->
                                DropdownMenuItem(
                                    text = { Text(category.name) },
                                    onClick = {
                                        selectedCategory = category
                                        categoryExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = memo,
                    onValueChange = { memo = it },
                    label = { Text("Memo") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Date picker
                OutlinedTextField(
                    value = "${selectedDate.monthNumber}/${selectedDate.dayOfMonth}/${selectedDate.year}",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Date") },
                    trailingIcon = {
                        IconButton(onClick = { showDatePicker = true }) {
                            Icon(Icons.Default.DateRange, contentDescription = "Select date")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                // Tags selector
                if (tagsState.tags.isNotEmpty()) {
                    Column {
                        Text(
                            text = "Tags",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(tagsState.tags) { tag ->
                                FilterChip(
                                    selected = selectedTagIds.contains(tag.id),
                                    onClick = {
                                        selectedTagIds = if (selectedTagIds.contains(tag.id)) {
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
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isCleared,
                        onCheckedChange = { checked ->
                            // Un-clearing a reconciled transaction un-reconciles it on Save (0.33).
                            if (!checked && txn.isReconciled) showUnreconcileConfirmation = true else isCleared = checked
                        }
                    )
                    Text("Cleared")
                }

                AttachmentsSection(attachmentsViewModel)

                // Delete button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start
                ) {
                    TextButton(
                        onClick = { showDeleteConfirmation = true },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Delete Transaction")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // A new amount on a reconciled row (or a transfer whose other side is reconciled)
                    // asks first; saving then leaves it cleared but not reconciled (0.44c).
                    val warning = if (newAmount == txn.amount) null else reconciledAmountChangeWarning(
                        thisReconciled = txn.isReconciled && isCleared,
                        otherReconciled = amountContext?.transferReconciled == true,
                        otherAccountName = amountContext?.transferAccountName
                    )
                    if (warning != null) reconciledAmountWarning = warning else save()
                },
                enabled = newAmount != null && (!isSplit || splitCheck.splits != null)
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

    if (showUnreconcileConfirmation) {
        AlertDialog(
            onDismissRequest = { showUnreconcileConfirmation = false },
            title = { Text("Un-reconcile Transaction?") },
            text = {
                Text("This transaction is reconciled. Marking it uncleared also un-reconciles it when you save " +
                    "and changes your reconciled balance.")
            },
            confirmButton = {
                TextButton(onClick = { isCleared = false; showUnreconcileConfirmation = false }) {
                    Text("Un-reconcile")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnreconcileConfirmation = false }) { Text("Keep reconciled") }
            }
        )
    }

    reconciledAmountWarning?.let { warning ->
        AlertDialog(
            onDismissRequest = { reconciledAmountWarning = null },
            title = { Text("Change a reconciled amount?") },
            text = { Text(warning) },
            confirmButton = {
                TextButton(onClick = { reconciledAmountWarning = null; save() }) { Text("Change amount") }
            },
            dismissButton = {
                TextButton(onClick = { reconciledAmountWarning = null }) { Text("Keep editing") }
            }
        )
    }

    if (showRemoveSplitConfirmation) {
        AlertDialog(
            onDismissRequest = { showRemoveSplitConfirmation = false },
            title = { Text("Remove the split?") },
            text = {
                Text("This transaction's ${initialSplits?.size ?: 0} split lines will be deleted when you save, " +
                    "and the whole amount will go to a single category.")
            },
            confirmButton = {
                TextButton(onClick = { isSplit = false; showRemoveSplitConfirmation = false }) {
                    Text("Remove split")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveSplitConfirmation = false }) { Text("Keep split") }
            }
        )
    }

    // Date picker dialog
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = selectedDate.toEpochDays() * 24 * 60 * 60 * 1000L
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val days = millis / (24 * 60 * 60 * 1000L)
                        selectedDate = LocalDate.fromEpochDays(days.toInt())
                    }
                    showDatePicker = false
                }) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    // Delete confirmation dialog
    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text("Delete Transaction") },
            text = {
                Text(listOfNotNull(
                    "Are you sure you want to delete this transaction? This action cannot be undone.",
                    reconciledDeleteWarning(listOf(txn))
                ).joinToString("\n\n"))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmation = false
                        onDelete()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/** "Split" / "Use one category" switch shown above the category field. */
@Composable
private fun SplitToggle(isSplit: Boolean, onToggle: () -> Unit) {
    FilterChip(
        selected = isSplit,
        onClick = onToggle,
        label = { Text("Split across categories") }
    )
}

/**
 * Starting values for [AddTransactionDialog], e.g. from a transaction template. [amount] is signed
 * cents (negative = expense); payee and category are ids resolved once their lists load.
 */
data class TransactionPrefill(
    val amount: Long? = null,
    val payeeId: Long? = null,
    val categoryId: Long? = null,
    val memo: String? = null
)
