package com.financeapp.ui.transactions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType

/**
 * Editable split lines (M20): each line has a category, an amount and an optional memo. Amounts
 * go the transaction's way; a leading minus makes a line go the other way (0.31).
 * [check] is the caller's [checkSplitDraft] result; its problem (or "fully assigned") is shown
 * under the lines so the user can see what's left before saving.
 */
@Composable
fun SplitEditor(
    lines: List<SplitLineDraft>,
    onLinesChange: (List<SplitLineDraft>) -> Unit,
    categories: List<Category>,
    check: SplitDraftCheck,
    modifier: Modifier = Modifier,
    /** The category type offered first in each line's menu. */
    likelyType: CategoryType = CategoryType.EXPENSE
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        lines.forEachIndexed { index, line ->
            SplitLineRow(
                line = line,
                categories = categories,
                likelyType = likelyType,
                onChange = { updated -> onLinesChange(lines.toMutableList().also { it[index] = updated }) },
                onRemove = { onLinesChange(lines.filterIndexed { i, _ -> i != index }) },
                canRemove = lines.size > 2
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onLinesChange(lines + SplitLineDraft()) }) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add line")
            }
            Spacer(Modifier.weight(1f))
            Text(
                check.problem ?: "Fully assigned",
                style = MaterialTheme.typography.bodySmall,
                color = if (check.problem == null) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SplitLineRow(
    line: SplitLineDraft,
    categories: List<Category>,
    likelyType: CategoryType,
    onChange: (SplitLineDraft) -> Unit,
    onRemove: () -> Unit,
    canRemove: Boolean
) {
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = it },
            modifier = Modifier.weight(1.3f)
        ) {
            OutlinedTextField(
                value = categories.find { it.id == line.categoryId }?.name ?: "",
                onValueChange = {},
                readOnly = true,
                label = { Text("Category") },
                placeholder = { Text("Uncategorized") },
                singleLine = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable)
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text("Uncategorized") },
                    onClick = { onChange(line.copy(categoryId = null)); expanded = false }
                )
                CategoryMenuItems(categories, likelyType) { category ->
                    onChange(line.copy(categoryId = category.id))
                    expanded = false
                }
            }
        }
        OutlinedTextField(
            value = line.amountText,
            onValueChange = { value ->
                if (value.isEmpty() || value.matches(Regex("^-?\\d*\\.?\\d{0,2}$"))) onChange(line.copy(amountText = value))
            },
            label = { Text("Amount") },
            prefix = { Text("$") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.width(120.dp)
        )
        OutlinedTextField(
            value = line.memo,
            onValueChange = { onChange(line.copy(memo = it)) },
            label = { Text("Memo") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onRemove, enabled = canRemove) {
            Icon(Icons.Default.Close, contentDescription = "Remove line")
        }
    }
}

/** Menu items for every category: those of [likelyType] first, then the other types under their names. */
@Composable
internal fun CategoryMenuItems(categories: List<Category>, likelyType: CategoryType, onPick: (Category) -> Unit) {
    val byType = categories.groupBy { it.type }
    (listOf(likelyType) + (CategoryType.entries - likelyType)).forEach { type ->
        val ofType = byType[type].orEmpty()
        if (type != likelyType && ofType.isNotEmpty()) {
            Text(
                "${type.name.lowercase().replaceFirstChar { it.uppercase() }} categories",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)
            )
        }
        ofType.forEach { category ->
            DropdownMenuItem(text = { Text(category.name) }, onClick = { onPick(category) })
        }
    }
}
