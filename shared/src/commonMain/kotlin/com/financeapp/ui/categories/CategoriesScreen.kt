package com.financeapp.ui.categories

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.CategoryUsage
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Bulk auto-categorize of existing transactions (TODO 5.1); the action is hidden when null. */
    autoCategorize: AutoCategorizeViewModel? = null
) {
    val viewModel: CategoriesViewModel = koinInject()
    val uiState by viewModel.uiState.collectAsState()
    val pendingDelete by viewModel.pendingDelete.collectAsState()
    var showAddDialog by remember { mutableStateOf(false) }
    val autoState = autoCategorize?.uiState?.collectAsState()?.value
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()

    LaunchedEffect(autoState?.appliedCount) {
        val count = autoState?.appliedCount ?: return@LaunchedEffect
        // Shown from its own scope: clearing the result re-keys this effect and would cancel it.
        snackbarScope.launch {
            snackbarHostState.showSnackbar(if (count == 1) "Categorized 1 transaction" else "Categorized $count transactions")
        }
        autoCategorize.clearResult()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Categories") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (autoCategorize != null) {
                        TextButton(onClick = { autoCategorize.start() }) { Text("Auto-categorize") }
                    }
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add Category")
                    }
                }
            )
        },
        modifier = modifier
    ) { padding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else if (uiState.categories.isEmpty()) {
            EmptyCategoriesContent(
                onAddClick = { showAddDialog = true },
                modifier = Modifier.padding(padding)
            )
        } else {
            CategoriesList(
                categories = uiState.categories,
                onDeleteCategory = { viewModel.requestDelete(it) },
                onTaxRelatedChange = { category, tax -> viewModel.setTaxRelated(category, tax) },
                modifier = Modifier.padding(padding)
            )
        }
    }

    pendingDelete?.let { pending ->
        DeleteCategoryDialog(
            category = pending.category,
            usage = pending.usage,
            targets = uiState.categories.filter { it.id != pending.category.id && it.type == pending.category.type },
            onDismiss = { viewModel.cancelDelete() },
            onConfirm = { viewModel.confirmDelete(it) }
        )
    }

    if (autoCategorize != null && autoState?.isOpen == true) {
        AutoCategorizeDialog(
            state = autoState,
            onToggle = autoCategorize::toggle,
            onSelectAll = autoCategorize::selectAll,
            onSelectNone = autoCategorize::selectNone,
            onApply = autoCategorize::apply,
            onDismiss = autoCategorize::dismiss
        )
    }

    if (showAddDialog) {
        AddCategoryDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { name, type, color ->
                viewModel.addCategory(name, type, null, null, color)
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun EmptyCategoriesContent(
    onAddClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "No categories yet",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Add categories to organize your transactions",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(onClick = onAddClick) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Add Category")
        }
    }
}

@Composable
private fun CategoriesList(
    categories: List<Category>,
    onDeleteCategory: (Category) -> Unit,
    onTaxRelatedChange: (Category, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val groupedCategories = categories.groupBy { it.type }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CategoryType.entries.forEach { type ->
            val typeCategories = groupedCategories[type] ?: emptyList()
            if (typeCategories.isNotEmpty()) {
                item {
                    Text(
                        text = type.displayName(),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }

                items(typeCategories) { category ->
                    CategoryCard(
                        category = category,
                        onDelete = { onDeleteCategory(category) },
                        onTaxRelatedChange = { onTaxRelatedChange(category, it) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryCard(
    category: Category,
    onDelete: () -> Unit,
    onTaxRelatedChange: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Color indicator
                category.color?.let { color ->
                    Surface(
                        modifier = Modifier.size(12.dp),
                        shape = MaterialTheme.shapes.small,
                        color = parseColor(color)
                    ) {}
                }
                Text(
                    text = category.name,
                    style = MaterialTheme.typography.bodyLarge
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                // Included in the tax summary report (TODO 2.4).
                FilterChip(
                    selected = category.isTaxRelated,
                    onClick = { onTaxRelatedChange(!category.isTaxRelated) },
                    label = { Text("Tax") }
                )
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

private fun plural(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

internal fun CategoryUsage.describe(): List<String> = buildList {
    if (transactions > 0) add(plural(transactions, "transaction"))
    if (splits > 0) add(plural(splits, "split line"))
    if (budgets > 0) add(plural(budgets, "monthly budget"))
    if (schedules > 0) add(plural(schedules, "scheduled transaction"))
    if (templates > 0) add(plural(templates, "template"))
    if (payeeDefaults > 0) add(plural(payeeDefaults, "payee default"))
    if (subcategories > 0) add(plural(subcategories, "subcategory", "subcategories"))
}

@Composable
private fun DeleteCategoryDialog(
    category: Category,
    usage: CategoryUsage,
    targets: List<Category>,
    onDismiss: () -> Unit,
    onConfirm: (reassignTo: Long?) -> Unit
) {
    var target by remember { mutableStateOf<Category?>(null) }
    var menuOpen by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete \"${category.name}\"?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val uses = usage.describe()
                if (uses.isEmpty()) {
                    Text("Nothing uses this category.")
                } else {
                    Text("Used by " + uses.joinToString(", ") + ".")
                    if (usage.subcategories > 0) {
                        Text(
                            "Subcategories become top-level categories.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (targets.isNotEmpty()) {
                        Box {
                            OutlinedButton(onClick = { menuOpen = true }) {
                                Text(target?.let { "Move to ${it.name}" } ?: "Leave uncategorized")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Keep uncategorized") },
                                    onClick = { target = null; menuOpen = false }
                                )
                                targets.forEach { t ->
                                    DropdownMenuItem(
                                        text = { Text("Move to ${t.name}") },
                                        onClick = { target = t; menuOpen = false }
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        if (target == null) {
                            if (usage.budgets > 0) "Its items become uncategorized and its budgets are deleted."
                            else "Its items become uncategorized."
                        } else {
                            "Everything moves to ${target!!.name}. Budgets for the same period are added together, " +
                                "unless one category is inside the other: then the parent's budget is kept."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(target?.id) }) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun CategoryType.displayName(): String = when (this) {
    CategoryType.INCOME -> "Income"
    CategoryType.EXPENSE -> "Expense"
    CategoryType.TRANSFER -> "Transfer"
}

@Composable
private fun parseColor(hex: String): androidx.compose.ui.graphics.Color {
    return try {
        val colorInt = hex.removePrefix("#").toLong(16)
        androidx.compose.ui.graphics.Color(
            red = ((colorInt shr 16) and 0xFF) / 255f,
            green = ((colorInt shr 8) and 0xFF) / 255f,
            blue = (colorInt and 0xFF) / 255f
        )
    } catch (e: Exception) {
        MaterialTheme.colorScheme.primary
    }
}
