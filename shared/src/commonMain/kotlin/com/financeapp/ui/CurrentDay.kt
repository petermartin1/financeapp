package com.financeapp.ui

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.datetime.LocalDate

private const val DAY_CHECK_INTERVAL_MS = 60_000L

/** Emits [today], then again each time the date changes, so a view left open overnight moves to the new day. */
internal fun currentDayFlow(today: () -> LocalDate): Flow<LocalDate> = flow {
    while (true) {
        emit(today())
        delay(DAY_CHECK_INTERVAL_MS)
    }
}.distinctUntilChanged()
