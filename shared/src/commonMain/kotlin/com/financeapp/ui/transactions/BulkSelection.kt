package com.financeapp.ui.transactions

/**
 * The bulk selection restricted to rows currently visible. Applied whenever the filtered list
 * changes, so bulk actions (and their counts) only ever cover what the user can see (M16).
 */
internal fun visibleSelection(selected: Set<Long>, visibleIds: List<Long>): Set<Long> =
    selected intersect visibleIds.toSet()
