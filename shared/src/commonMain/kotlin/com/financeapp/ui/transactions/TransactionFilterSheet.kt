package com.financeapp.ui.transactions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.SavedSearch
import com.financeapp.ui.components.forms.DatePickerField
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import com.financeapp.ui.categories.CategoriesViewModel
import org.koin.compose.koinInject
import com.financeapp.ui.components.parseDecimalToCents
import com.financeapp.ui.components.formatCentsToDecimal
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionFilterSheet(
    currentFilter: TransactionFilter,
    onApply: (TransactionFilter) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    savedSearches: List<SavedSearch> = emptyList(),
    onApplySaved: (SavedSearch) -> Unit = {},
    onSaveSearch: (name: String, filter: TransactionFilter) -> Unit = { _, _ -> },
    onDeleteSaved: (SavedSearch) -> Unit = {},
    today: () -> LocalDate = { Clock.System.todayIn(TimeZone.currentSystemDefault()) }
) {
    val categoriesViewModel: CategoriesViewModel = koinInject()
    val categoriesState by categoriesViewModel.uiState.collectAsState()

    var showCleared by remember { mutableStateOf(currentFilter.showCleared) }
    var showUncleared by remember { mutableStateOf(currentFilter.showUncleared) }
    var selectedCategoryId by remember { mutableStateOf(currentFilter.categoryId) }
    var minAmountText by remember {
        mutableStateOf(currentFilter.minAmount?.let { formatCentsToDecimal(it) } ?: "")
    }
    var maxAmountText by remember {
        mutableStateOf(currentFilter.maxAmount?.let { formatCentsToDecimal(it) } ?: "")
    }
    var categoryExpanded by remember { mutableStateOf(false) }
    // Date range (TODO 5.4): off means any date. Turning it on starts at this month so far.
    var limitDates by remember {
        mutableStateOf(currentFilter.startDate != null || currentFilter.endDate != null)
    }
    var startDate by remember {
        mutableStateOf(currentFilter.startDate ?: today().let { LocalDate(it.year, it.month, 1) })
    }
    var endDate by remember { mutableStateOf(currentFilter.endDate ?: maxOf(today(), startDate)) }
    var saveName by remember { mutableStateOf("") }

    fun editedFilter(): TransactionFilter {
        val minAmount = if (minAmountText.isNotBlank()) parseDecimalToCents(minAmountText) else null
        val maxAmount = if (maxAmountText.isNotBlank()) parseDecimalToCents(maxAmountText) else null
        return currentFilter.copy(
            showCleared = showCleared,
            showUncleared = showUncleared,
            categoryId = selectedCategoryId,
            minAmount = minAmount,
            maxAmount = maxAmount,
            startDate = if (limitDates) startDate else null,
            endDate = if (limitDates) endDate else null
        )
    }

    val selectedCategory = categoriesState.categories.find { it.id == selectedCategoryId }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Filter Transactions",
            style = MaterialTheme.typography.titleLarge
        )

        // Cleared status
        Text(
            text = "Status",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = showCleared,
                onClick = { showCleared = !showCleared },
                label = { Text("Cleared") }
            )
            FilterChip(
                selected = showUncleared,
                onClick = { showUncleared = !showUncleared },
                label = { Text("Uncleared") }
            )
        }

        // Category filter
        if (categoriesState.categories.isNotEmpty()) {
            ExposedDropdownMenuBox(
                expanded = categoryExpanded,
                onExpandedChange = { categoryExpanded = it }
            ) {
                OutlinedTextField(
                    value = selectedCategory?.name ?: "All categories",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Category") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                )

                ExposedDropdownMenu(
                    expanded = categoryExpanded,
                    onDismissRequest = { categoryExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("All categories") },
                        onClick = {
                            selectedCategoryId = null
                            categoryExpanded = false
                        }
                    )
                    categoriesState.categories.forEach { category ->
                        DropdownMenuItem(
                            text = { Text(category.name) },
                            onClick = {
                                selectedCategoryId = category.id
                                categoryExpanded = false
                            }
                        )
                    }
                }
            }
        }

        // Amount range
        Text(
            text = "Amount Range",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = minAmountText,
                onValueChange = { value ->
                    if (value.isEmpty() || value.matches(Regex("^\\d*\\.?\\d{0,2}$"))) {
                        minAmountText = value
                    }
                },
                label = { Text("Min") },
                prefix = { Text("$") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = maxAmountText,
                onValueChange = { value ->
                    if (value.isEmpty() || value.matches(Regex("^\\d*\\.?\\d{0,2}$"))) {
                        maxAmountText = value
                    }
                },
                label = { Text("Max") },
                prefix = { Text("$") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
        }

        // Date range
        Text(
            text = "Dates",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FilterChip(
            selected = limitDates,
            onClick = { limitDates = !limitDates },
            label = { Text("Limit to dates") }
        )
        if (limitDates) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                DatePickerField(
                    selectedDate = startDate,
                    onDateSelected = { startDate = it },
                    label = "From",
                    modifier = Modifier.weight(1f),
                    maxDate = endDate
                )
                DatePickerField(
                    selectedDate = endDate,
                    onDateSelected = { endDate = it },
                    label = "To",
                    modifier = Modifier.weight(1f),
                    minDate = startDate
                )
            }
        }

        // Saved searches
        if (savedSearches.isNotEmpty()) {
            Text(
                text = "Saved searches",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            savedSearches.forEach { search ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onApplySaved(search) }, modifier = Modifier.weight(1f)) {
                        Text(search.name, modifier = Modifier.fillMaxWidth())
                    }
                    IconButton(onClick = { onDeleteSaved(search) }) {
                        Icon(Icons.Default.Close, contentDescription = "Delete saved search ${search.name}")
                    }
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = saveName,
                onValueChange = { if (it.length <= SavedSearch.MAX_NAME_LENGTH) saveName = it },
                label = { Text("Save as") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { onSaveSearch(saveName.trim(), editedFilter()) },
                enabled = saveName.isNotBlank()
            ) {
                Text("Save search")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onClear,
                modifier = Modifier.weight(1f)
            ) {
                Text("Clear")
            }
            Button(
                onClick = { onApply(editedFilter()) },
                modifier = Modifier.weight(1f)
            ) {
                Text("Apply")
            }
        }
    }
}
