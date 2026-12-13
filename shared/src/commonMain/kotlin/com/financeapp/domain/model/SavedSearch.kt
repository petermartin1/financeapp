package com.financeapp.domain.model

import kotlinx.datetime.LocalDate

/**
 * A named register search (TODO 5.4): the search text plus the filter sheet's settings. Amounts are
 * cents and compare against the transaction's absolute amount; the date range is inclusive and either
 * end may be open (null).
 */
data class SavedSearch(
    val id: Long = 0,
    val name: String,
    val query: String = "",
    val categoryId: Long? = null,
    val showCleared: Boolean = true,
    val showUncleared: Boolean = true,
    val minAmount: Long? = null,
    val maxAmount: Long? = null,
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null
) {
    companion object {
        const val MAX_NAME_LENGTH = 100
    }
}
