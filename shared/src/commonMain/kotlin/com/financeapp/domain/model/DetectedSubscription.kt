package com.financeapp.domain.model

import kotlinx.datetime.LocalDate

enum class SubscriptionStatus { CANDIDATE, CONFIRMED, DISMISSED }

enum class SubscriptionOrigin { DETECTED, MANUAL }

data class DetectedSubscription(
    val id: Long = 0,
    val payeeId: Long?,
    val displayName: String,
    val matchKey: String,
    val cadence: TransactionFrequency,
    val status: SubscriptionStatus,
    val medianAmountCents: Long,
    val minAmountCents: Long,
    val maxAmountCents: Long,
    val isVariable: Boolean,
    val occurrenceCount: Int,
    val firstSeen: LocalDate,
    val lastSeen: LocalDate,
    val nextExpectedDate: LocalDate,
    val confidence: Int,
    val isActive: Boolean,
    val origin: SubscriptionOrigin = SubscriptionOrigin.DETECTED,
    val scheduledTransactionId: Long? = null,
    /** Near-miss tier (TODO 4.4): two charges, or a cadence just outside tolerance. */
    val isPossible: Boolean = false
)

/** A near-miss the user hasn't confirmed or dismissed yet; listed apart and not counted. */
val DetectedSubscription.isUnconfirmedPossible: Boolean
    get() = isPossible && status == SubscriptionStatus.CANDIDATE

/**
 * True when a charge of [amountCents] (positive) could be this subscription's: between half and twice
 * its usual amount. Tells it apart from other purchases at the same store, while allowing price changes.
 */
fun DetectedSubscription.isNearUsualAmount(amountCents: Long): Boolean = isNearUsualAmount(amountCents, medianAmountCents)

internal fun isNearUsualAmount(amountCents: Long, usualCents: Long): Boolean =
    amountCents > 0 && amountCents * 2 >= usualCents && amountCents <= usualCents * 2

/** This subscription's typical charge expressed per month (yearly / 12, weekly * 52 / 12, ...). */
fun DetectedSubscription.monthlyEquivalentCents(): Long = when (cadence) {
    TransactionFrequency.DAILY -> medianAmountCents * 30
    TransactionFrequency.WEEKLY -> medianAmountCents * 52 / 12
    TransactionFrequency.BIWEEKLY -> medianAmountCents * 26 / 12
    TransactionFrequency.MONTHLY -> medianAmountCents
    TransactionFrequency.YEARLY -> medianAmountCents / 12
}

/**
 * Subscriptions still being charged: not dismissed, not looking cancelled, and not an
 * unconfirmed "possible" near-miss.
 */
val DetectedSubscription.isCurrent: Boolean
    get() = status != SubscriptionStatus.DISMISSED && isActive && !isUnconfirmedPossible
