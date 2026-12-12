package com.financeapp.domain.subscriptions

import com.financeapp.domain.model.TransactionFrequency
import com.financeapp.domain.recurrence.nextRecurrenceDate
import kotlinx.datetime.LocalDate
import kotlin.math.abs

/** Minimal per-transaction shape the detector needs. Amount is in cents, negative for outflows. */
interface SubscriptionSource {
    val payeeId: Long?
    val importedName: String?
    val amountCents: Long
    val date: LocalDate
    val transferId: Long?
    /** OFX `<SIC>` merchant-category code (card issuers send the 4-digit MCC), when known. */
    val sic: String? get() = null
}

data class SubscriptionCandidate(
    val matchKey: String,
    val payeeId: Long?,
    val displayName: String,
    val cadence: TransactionFrequency,
    val medianAmountCents: Long,
    val minAmountCents: Long,
    val maxAmountCents: Long,
    val isVariable: Boolean,
    val occurrenceCount: Int,
    val firstSeen: LocalDate,
    val lastSeen: LocalDate,
    val nextExpectedDate: LocalDate,
    val confidence: Int,
    /** False once the charges have stopped; see the today parameter of [SubscriptionDetector.detect]. */
    val isActive: Boolean = true,
    /**
     * A near-miss (TODO 4.4): only two charges so far, or a cadence just outside the normal
     * tolerance. Shown separately for the user to confirm; not counted until confirmed.
     */
    val isPossible: Boolean = false
)

/**
 * Detects subscription-like recurring charges by clustering each payee's outflow dates into a
 * regular cadence. Pure and total: never throws; non-qualifying groups are simply omitted.
 */
class SubscriptionDetector {

    private companion object {
        const val MIN_OCCURRENCES = 3
        const val CADENCE_TOLERANCE = 0.25          // ±25% of a cadence's nominal day count
        const val MIN_GAP_FIT_FRACTION = 0.6        // majority of gaps must fit the cadence
        const val VARIABLE_THRESHOLD = 0.15         // (max-min)/median above this => variable
        // "Possible" tier (TODO 4.4): two charges, or every gap within ±35% of the cadence, with
        // a steady amount. Its confidence is capped so it always ranks below real detections.
        const val POSSIBLE_MIN_OCCURRENCES = 2
        const val POSSIBLE_TOLERANCE = 0.35
        const val POSSIBLE_MAX_CONFIDENCE = 40
        // TODO 4.5: merchant codes (MCC, sent in OFX <SIC>) typical of recurring billing raise
        // confidence: cable/streaming, telecom, online services, digital goods, subscription
        // merchants, membership clubs/gyms.
        const val MERCHANT_CODE_BOOST = 15
        val SUBSCRIPTION_MERCHANT_CODES = setOf(
            "4814", "4816", "4899", "5815", "5816", "5817", "5818", "5968", "7997"
        )
        val CANDIDATE_CADENCES = listOf(
            TransactionFrequency.WEEKLY,
            TransactionFrequency.BIWEEKLY,
            TransactionFrequency.MONTHLY,
            TransactionFrequency.YEARLY
        )
    }

    /**
     * Days past [SubscriptionCandidate.nextExpectedDate] a charge may still turn up before the
     * subscription counts as cancelled: one more full cadence plus the cadence tolerance, so a
     * single late or skipped charge doesn't flip it.
     */
    fun graceDays(cadence: TransactionFrequency): Int =
        cadence.days + (cadence.days * CADENCE_TOLERANCE).toInt()

    /**
     * @param today when given, a candidate whose next expected charge is more than [graceDays]
     *   in the past is returned with isActive = false (e.g. a gym cancelled two years ago). A
     *   possible (near-miss) candidate that has stopped is dropped instead: it was never a
     *   subscription, so listing it as cancelled would only be noise.
     */
    fun detect(sources: List<SubscriptionSource>, today: LocalDate? = null): List<SubscriptionCandidate> {
        return sources
            .asSequence()
            .filter { it.amountCents < 0 && it.transferId == null }
            .mapNotNull { src -> matchKeyFor(src)?.let { key -> key to src } }
            .groupBy({ it.first }, { it.second })
            .mapNotNull { (key, group) -> candidateFor(key, group) }
            .map { c ->
                if (today == null) c
                else c.copy(isActive = today.toEpochDays() - c.nextExpectedDate.toEpochDays() <= graceDays(c.cadence))
            }
            .filterNot { it.isPossible && !it.isActive }
            .sortedByDescending { it.confidence }
    }

    private fun matchKeyFor(src: SubscriptionSource): String? {
        if (src.payeeId != null) return "payee:${src.payeeId}"
        val normalized = src.importedName?.trim()?.lowercase()?.replace(Regex("\\s+"), " ")
        return if (normalized.isNullOrBlank()) null else "name:$normalized"
    }

    private fun candidateFor(matchKey: String, group: List<SubscriptionSource>): SubscriptionCandidate? {
        // Collapse duplicate same-day charges: one entry per date, amount summed for that day.
        val byDate = group.groupBy { it.date }
            .map { (date, sameDay) -> date to sameDay.sumOf { abs(it.amountCents) } }
            .sortedBy { it.first.toEpochDays() }
        if (byDate.size < POSSIBLE_MIN_OCCURRENCES) return null

        val dates = byDate.map { it.first }
        val amounts = byDate.map { it.second }

        val median = amounts.sorted()[amounts.size / 2]
        val min = amounts.min()
        val max = amounts.max()
        val isVariable = median > 0 && (max - min).toDouble() / median > VARIABLE_THRESHOLD

        val gaps = dates.zipWithNext { a, b -> (b.toEpochDays() - a.toEpochDays()).toInt() }
        val regular = if (byDate.size >= MIN_OCCURRENCES) classifyCadence(gaps) else null
        val cadence = regular
            ?: (if (isVariable) null else classifyPossibleCadence(gaps))
            ?: return null
        val isPossible = regular == null

        val firstSeen = dates.first()
        val lastSeen = dates.last()
        val nextExpected = nextRecurrenceDate(lastSeen, cadence, anchorDay = lastSeen.dayOfMonth)
        val boost = if (dominantMerchantCode(group) in SUBSCRIPTION_MERCHANT_CODES) MERCHANT_CODE_BOOST else 0
        val confidence = if (isPossible) {
            minOf(POSSIBLE_MAX_CONFIDENCE, confidenceScore(gaps, cadence, byDate.size, POSSIBLE_TOLERANCE) + boost)
        } else {
            minOf(100, confidenceScore(gaps, cadence, byDate.size) + boost)
        }
        val display = group.firstOrNull { it.payeeId != null }?.importedName
            ?: matchKey.removePrefix("name:")

        return SubscriptionCandidate(
            matchKey = matchKey,
            payeeId = group.firstNotNullOfOrNull { it.payeeId },
            displayName = display.ifBlank { matchKey },
            cadence = cadence,
            medianAmountCents = median,
            minAmountCents = min,
            maxAmountCents = max,
            isVariable = isVariable,
            occurrenceCount = byDate.size,
            firstSeen = firstSeen,
            lastSeen = lastSeen,
            nextExpectedDate = nextExpected,
            confidence = confidence,
            isPossible = isPossible
        )
    }

    private fun classifyCadence(gaps: List<Int>): TransactionFrequency? {
        if (gaps.isEmpty()) return null
        val median = gaps.sorted()[gaps.size / 2]
        val best = CANDIDATE_CADENCES.minByOrNull { abs(it.days - median) } ?: return null
        val medianWithin = abs(median - best.days).toDouble() / best.days <= CADENCE_TOLERANCE
        if (!medianWithin) return null
        val fitFraction = gaps.count {
            abs(it - best.days).toDouble() / best.days <= CADENCE_TOLERANCE
        }.toDouble() / gaps.size
        return if (fitFraction >= MIN_GAP_FIT_FRACTION) best else null
    }

    /** The group's most common non-blank merchant code, or null when none was supplied. */
    private fun dominantMerchantCode(group: List<SubscriptionSource>): String? =
        group.mapNotNull { it.sic?.trim()?.takeIf(String::isNotEmpty) }
            .groupingBy { it }.eachCount()
            .maxByOrNull { it.value }?.key

    /** Near-miss cadence: the nearest cadence that every gap fits within [POSSIBLE_TOLERANCE]. */
    private fun classifyPossibleCadence(gaps: List<Int>): TransactionFrequency? {
        if (gaps.isEmpty()) return null
        val median = gaps.sorted()[gaps.size / 2]
        val best = CANDIDATE_CADENCES.minByOrNull { abs(it.days - median) } ?: return null
        return if (gaps.all { abs(it - best.days).toDouble() / best.days <= POSSIBLE_TOLERANCE }) best else null
    }

    private fun confidenceScore(
        gaps: List<Int>,
        cadence: TransactionFrequency,
        occurrences: Int,
        tolerance: Double = CADENCE_TOLERANCE
    ): Int {
        val occurrenceScore = minOf(1.0, occurrences / 6.0)
        val meanRelDeviation = gaps.map { abs(it - cadence.days).toDouble() / cadence.days }.average()
        val tightnessScore = (1.0 - minOf(1.0, meanRelDeviation / tolerance)).coerceAtLeast(0.0)
        return ((0.5 * occurrenceScore + 0.5 * tightnessScore) * 100).toInt()
    }
}
