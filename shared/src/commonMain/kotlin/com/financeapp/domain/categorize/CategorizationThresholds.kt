package com.financeapp.domain.categorize

/**
 * Centralized, tunable confidence constants for the category predictor. Kept in one place so the
 * cascade's behaviour can be adjusted without hunting through the signals.
 */
object CategorizationThresholds {
    /** A leaf (or parent-aggregate) score must clear this for the learned model to commit to it. */
    const val LEAF_MIN = 0.60

    /** At or above this the import flow may apply a suggestion silently; below, it only suggests. */
    const val AUTO_APPLY = 0.85

    /** Fixed prior for a SIC-code lexicon hit — high enough to suggest, never to auto-apply. */
    const val SIC_PRIOR = 0.70

    /** Fixed prior for a merchant-keyword lexicon hit. */
    const val KEYWORD_PRIOR = 0.65

    /**
     * A word or SIC code counts as merchant evidence only when at least this share of the distinct
     * merchants that carried it in training are in one category.
     */
    const val EVIDENCE_CONCENTRATION = 0.80

    /** Confidence cap when every word of the merchant name was seen in training. */
    const val EXACT_MATCH_STRENGTH = 0.95

    /**
     * Confidence cap when only part of the name was recognised: BASE + PER_COVERAGE x the share of
     * the name's words that are evidence, at most MAX. MAX stays below [AUTO_APPLY], so a payee the
     * model has not fully seen is only ever suggested.
     */
    const val PARTIAL_MATCH_BASE = 0.55
    const val PARTIAL_MATCH_PER_COVERAGE = 0.35
    const val PARTIAL_MATCH_MAX = 0.80

    /** Confidence for the last-resort income/expense default. */
    const val AMOUNT_SIGN = 0.30

    /**
     * (The learned model's softmax now only ranks categories; a prediction's confidence comes from
     * [TransactionCategoryModel.evidence]. This temperature still shapes those ranking scores.)
     *
     * Softmax temperature applied to the model's *standardized* WCNB logits (see
     * `TransactionCategoryModel.softmax`). Because the logits are z-scored per prediction, a clean
     * learned match consistently puts the top class ~3.3 standard deviations above the field
     * regardless of merchant-name length, so the temperature can be a stable constant: at this value
     * such a match lands above the 0.85 auto-apply floor, while a split/ambiguous match (top class
     * only ~1 sd out) stays near or below the 0.60 leaf floor and defers. Lower = more decisive.
     * Tuned empirically; revisit if feature extraction changes.
     */
    const val CONFIDENCE_TEMPERATURE = 0.8
}
