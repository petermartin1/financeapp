package com.financeapp.domain.matching

import com.financeapp.domain.model.TransactionWithDetails
import kotlin.math.abs

/**
 * Whether typed [query] finds this transaction, ignoring case: in its payee, the bank's text, memo,
 * category (its own or a split line's) or amount. An amount may be typed as shown, like "$1,234.56".
 */
fun TransactionWithDetails.matchesSearch(query: String): Boolean {
    val texts = listOf(payeeName, transaction.importedName, transaction.memo, categoryName) + splitCategoryNames
    if (texts.any { it != null && it.contains(query, ignoreCase = true) }) return true

    val typedAmount = query.filterNot { it == '$' || it == ',' || it.isWhitespace() }.removePrefix("-")
    if (typedAmount.none { it.isDigit() }) return false
    val cents = abs(transaction.amount)
    return "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}".contains(typedAmount)
}
