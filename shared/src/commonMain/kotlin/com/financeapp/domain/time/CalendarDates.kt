package com.financeapp.domain.time

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Calendar dates (a transaction's date, a lot's acquired date, a statement date, a goal deadline, ...)
 * are stored as the epoch millis of **UTC midnight** of that date, never local midnight, so a stored
 * date reads back as the same day whatever the computer's time zone is now (TODO 0.10).
 * Instants (createdAt, lastSynced, price/snapshot timestamps) are not calendar dates and stay as-is.
 */
fun LocalDate.toStoredMillis(): Long = atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

/** The calendar date a stored [toStoredMillis] value stands for. */
fun Long.toCalendarDate(): LocalDate = Instant.fromEpochMilliseconds(this).toLocalDateTime(TimeZone.UTC).date
