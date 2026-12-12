package com.financeapp.domain.model

enum class CategoryType {
    INCOME,
    EXPENSE,
    TRANSFER
}

data class Category(
    val id: Long = 0,
    val name: String,
    val parentId: Long? = null,
    val type: CategoryType,
    val icon: String? = null,
    val color: String? = null,
    /** Reported in the tax summary (TODO 2.4); its subcategories count under it. */
    val isTaxRelated: Boolean = false
)

/** What references a category, shown before it is deleted (TODO 0.6). */
data class CategoryUsage(
    val transactions: Int = 0,
    val splits: Int = 0,
    val budgets: Int = 0,
    val schedules: Int = 0,
    val templates: Int = 0,
    val payeeDefaults: Int = 0,
    val subcategories: Int = 0
) {
    val isUnused: Boolean
        get() = transactions == 0 && splits == 0 && budgets == 0 && schedules == 0 &&
            templates == 0 && payeeDefaults == 0 && subcategories == 0
}
