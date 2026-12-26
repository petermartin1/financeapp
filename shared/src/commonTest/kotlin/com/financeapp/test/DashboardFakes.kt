package com.financeapp.test

import com.financeapp.domain.model.DetectedSubscription
import com.financeapp.domain.model.GoalProgress
import com.financeapp.domain.model.GoalWithProgress
import com.financeapp.domain.model.SavingsGoal
import com.financeapp.domain.model.SubscriptionStatus
import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.repository.GoalRepository
import com.financeapp.domain.repository.SubscriptionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.LocalDate

/** A goal repository whose list the test sets directly; writes are not supported. */
class FakeGoalRepository : GoalRepository {
    val flow = MutableStateFlow<List<GoalWithProgress>>(emptyList())
    override fun getGoalsWithProgress(): Flow<List<GoalWithProgress>> = flow
    override suspend fun createGoal(name: String, targetAmountCents: Long, accountId: Long, deadlineMs: Long?): Long = error("unused")
    override suspend fun updateGoal(id: Long, name: String, targetAmountCents: Long, accountId: Long?, deadlineMs: Long?): Boolean = error("unused")
    override suspend fun setArchived(id: Long, archived: Boolean): Boolean = error("unused")
    override suspend fun deleteGoal(id: Long): Boolean = error("unused")
    override fun notifyGoalsChanged() = Unit
}

/** A subscription repository whose list the test sets directly; actions do nothing. */
class FakeSubscriptionRepository : SubscriptionRepository {
    val flow = MutableStateFlow<List<DetectedSubscription>>(emptyList())
    override fun getSubscriptions(): Flow<List<DetectedSubscription>> = flow
    override suspend fun rescan() = Unit
    override suspend fun confirm(id: Long) = Unit
    override suspend fun dismiss(id: Long) = Unit
    override suspend fun restore(id: Long) = Unit
    override suspend fun markPayeeAsSubscription(payeeId: Long) = Unit
    override suspend fun createScheduledFromSubscription(id: Long) = Unit
    override fun notifySubscriptionsChanged() = Unit
}

/** A $1,000 goal [percent] of the way there. */
fun testGoal(id: Long, percent: Int, archived: Boolean = false, complete: Boolean = percent >= 100) = GoalWithProgress(
    goal = SavingsGoal(id, "Goal $id", 1_000_00, 1, null, 0, archived),
    progress = GoalProgress(percent * 1_000L, percent, (100 - percent) * 1_000L, complete, null, null),
    accountName = "Savings"
)

fun testSubscription(
    name: String,
    cents: Long,
    cadence: TransactionFrequency = TransactionFrequency.MONTHLY,
    next: LocalDate = LocalDate(2026, 6, 20),
    status: SubscriptionStatus = SubscriptionStatus.CONFIRMED,
    active: Boolean = true
) = DetectedSubscription(
    payeeId = null, displayName = name, matchKey = name, cadence = cadence, status = status,
    medianAmountCents = cents, minAmountCents = cents, maxAmountCents = cents, isVariable = false,
    occurrenceCount = 3, firstSeen = LocalDate(2026, 1, 1), lastSeen = LocalDate(2026, 5, 20),
    nextExpectedDate = next, confidence = 90, isActive = active
)
