package com.financeapp.domain.categorize

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * A trained Complement Naive Bayes classifier over a fixed feature vocabulary. Holds, per leaf
 * category id, the weight-normalized complement log-weights (WCNB; Rennie et al. 2003) for each
 * feature. [scores] returns softmax pseudo-probabilities over the categories.
 *
 * The model [abstains][isEmpty] when there is nothing to discriminate (fewer than two categories),
 * so the cascade falls through to the bundled cold-start signals.
 */
class TransactionCategoryModel internal constructor(
    private val weights: Map<Long, Map<String, Double>>,
    /**
     * For each word and SIC token, how many distinct merchants in each category carried it (each
     * merchant counted once, however many transactions it has). Used to tell a word that identifies
     * a merchant ("starbucks") from one that is everywhere ("seattle").
     */
    private val tokenCategories: Map<String, Map<Long, Int>> = emptyMap(),
    private val temperature: Double = CategorizationThresholds.CONFIDENCE_TEMPERATURE
) {
    val isEmpty: Boolean get() = weights.size < 2

    /**
     * The merchant-identifying part of the vocabulary: every known feature except the amount-sign and
     * the "had a digit" placeholder, which are present in almost every transaction and so carry no
     * merchant signal. A prediction is only trustworthy if the input overlaps this set — otherwise the
     * model has genuinely never seen anything like the merchant and must defer (see [scores]).
     */
    private val discriminativeVocab: Set<String> =
        weights.values.firstOrNull()
            ?.keys
            ?.filterTo(HashSet()) { it != FeatureExtractor.NUMBER_TOKEN && !it.startsWith(FeatureExtractor.SIGN_PREFIX) }
            ?: emptySet()

    /**
     * Pseudo-probabilities per category for the given feature tokens, used to rank categories. Empty
     * when the model abstains: either it has nothing to discriminate ([isEmpty]) or the input has too
     * little merchant evidence (see [evidence]).
     */
    fun scores(features: List<String>, groupOf: (Long) -> Long = { it }): Map<Long, Double> {
        if (evidence(features, groupOf) == null) return emptyMap()
        return softmax(logits(features))
    }

    /**
     * How much of the input the model actually recognises, and which categories those parts point
     * to; null when that is too little to predict from.
     *
     * A word (or the SIC code) is *evidence* only when the distinct merchants that carried it in
     * training mostly share one category, or one group of categories under [groupOf] (a parent)
     * ([CategorizationThresholds.EVIDENCE_CONCENTRATION]): "starbucks" is evidence, "seattle" spread
     * over coffee, groceries, gas and electric is not. The model only predicts when evidence words
     * make up at least half of the input's merchant words (and, unless every word is known, include
     * the first one), or the SIC code is evidence. Character
     * trigrams never open the gate on their own: two unrelated words routinely share a fragment
     * ("QUEST" and "QUESADILLA").
     *
     * [MatchEvidence.strength] caps the confidence. Only an input whose every word was seen in
     * training (an exact known merchant, store numbers aside) can reach the auto-apply level; a
     * partly unseen name is at most a suggestion. [MatchEvidence.votes] is, per category, the average
     * share of the evidence tokens' merchants that were in it.
     */
    fun evidence(features: List<String>, groupOf: (Long) -> Long = { it }): MatchEvidence? {
        if (isEmpty) return null
        val words = features.filter { it.startsWith(FeatureExtractor.WORD_PREFIX) && it != FeatureExtractor.NUMBER_TOKEN }.distinct()
        val sicTokens = features.filter { it.startsWith(FeatureExtractor.SIC_PREFIX) && isEvidence(it, groupOf) }
        val evidenceWords = words.filter { isEvidence(it, groupOf) }
        val enoughWords = evidenceWords.isNotEmpty() && evidenceWords.size * 2 >= words.size
        val exact = enoughWords && words.all { it in discriminativeVocab }
        // A partly unseen name must at least start with a recognised word: bank text leads with the
        // merchant and trails with the place, so a match on a trailing word is usually the town.
        val wordGate = exact || (enoughWords && words.first() in evidenceWords)
        if (!wordGate && sicTokens.isEmpty()) return null

        val voters = (if (wordGate) evidenceWords else emptyList()) + sicTokens
        val votes = HashMap<Long, Double>()
        for (token in voters) {
            val counts = tokenCategories.getValue(token)
            val total = counts.values.sum().toDouble()
            for ((category, n) in counts) votes[category] = (votes[category] ?: 0.0) + n / total / voters.size
        }

        val strength = when {
            exact -> CategorizationThresholds.EXACT_MATCH_STRENGTH
            wordGate -> minOf(
                CategorizationThresholds.PARTIAL_MATCH_MAX,
                CategorizationThresholds.PARTIAL_MATCH_BASE +
                    CategorizationThresholds.PARTIAL_MATCH_PER_COVERAGE * evidenceWords.size / words.size
            )
            else -> CategorizationThresholds.SIC_PRIOR
        }
        return MatchEvidence(strength, exactMatch = exact, votes = votes)
    }

    private fun isEvidence(token: String, groupOf: (Long) -> Long): Boolean {
        val counts = tokenCategories[token] ?: return false
        val total = counts.values.sum().toDouble()
        if (total == 0.0) return false
        val floor = CategorizationThresholds.EVIDENCE_CONCENTRATION
        if (counts.values.max() / total >= floor) return true
        val grouped = HashMap<Long, Int>()
        for ((category, n) in counts) grouped[groupOf(category)] = (grouped[groupOf(category)] ?: 0) + n
        return grouped.values.max() / total >= floor
    }

    /**
     * Pre-softmax class scores: the negated WCNB weighted sums (larger = better fit). Exposed
     * internally so confidence calibration (the softmax temperature) can be reasoned about and
     * tested directly.
     */
    internal fun logits(features: List<String>): Map<Long, Double> {
        // Term frequency of each feature in this document.
        val tf = HashMap<String, Int>()
        for (f in features) tf[f] = (tf[f] ?: 0) + 1

        val out = HashMap<Long, Double>(weights.size)
        for ((category, w) in weights) {
            var sum = 0.0
            for ((feature, count) in tf) {
                val weight = w[feature] ?: continue
                sum += count * weight
            }
            // Complement NB: smaller weighted sum = better fit, so negate.
            out[category] = -sum
        }
        return out
    }

    /**
     * Softmax over *standardized* logits. The raw WCNB logits are L1-normalized per class, so their
     * absolute magnitude (and the gap between classes) shrinks with the vocabulary and grows with the
     * input's feature count — a short merchant name and a long one produce wildly different scales for
     * an equally-clean match. Dividing by the per-prediction standard deviation removes that scale, so
     * confidence reflects how many standard deviations the top class sits above the field, stable
     * across name lengths and category counts. When every class scores identically (std == 0, e.g. an
     * input with no known features) we fall back to a uniform distribution.
     */
    private fun softmax(values: Map<Long, Double>): Map<Long, Double> {
        val mean = values.values.average()
        val variance = values.values.sumOf { (it - mean) * (it - mean) } / values.size
        val std = kotlin.math.sqrt(variance)
        if (std == 0.0) return values.mapValues { 1.0 / values.size }

        val scaled = values.mapValues { (it.value - mean) / std / temperature }
        val max = scaled.values.max()
        val exps = scaled.mapValues { exp(it.value - max) }
        val total = exps.values.sum()
        return exps.mapValues { it.value / total }
    }

    companion object {
        val EMPTY = TransactionCategoryModel(emptyMap())
    }
}

/**
 * What [TransactionCategoryModel.evidence] found: the confidence cap, whether every word was known,
 * and how the evidence splits across categories (shares summing to 1).
 */
data class MatchEvidence(val strength: Double, val exactMatch: Boolean, val votes: Map<Long, Double>)

/**
 * Builds a [TransactionCategoryModel] from the user's categorized transactions using
 * weight-normalized Complement Naive Bayes, which is robust to the heavy class imbalance typical of
 * personal spending (lots of groceries/coffee, few of everything else). Training is in-memory and
 * runs in milliseconds over a few thousand rows.
 */
class CategoryModelTrainer(
    private val featureExtractor: FeatureExtractor = FeatureExtractor(),
    private val alpha: Double = 1.0 // Laplace smoothing
) {
    fun train(samples: List<TrainingSample>): TransactionCategoryModel {
        val classes = samples.map { it.categoryId }.distinct()
        if (classes.size < 2) return TransactionCategoryModel.EMPTY

        // Per-class and global feature counts (term frequencies summed over documents).
        val classCounts = HashMap<Long, HashMap<String, Long>>()
        val globalCounts = HashMap<String, Long>()
        // Distinct (merchant tokens, category) pairs, so a payee with 120 transactions counts once
        // when judging whether a word identifies a merchant.
        val merchants = HashSet<Pair<Set<String>, Long>>()
        // Each distinct payee (its features) and category is learned once, however many
        // transactions it has, so a payee seen 120 times can't make its incidental words
        // ("seattle") look like evidence for its category.
        val distinct = samples
            .map { featureExtractor.extract(it.merchantName, it.sic, it.amountCents) to it.categoryId }
            .distinctBy { (features, category) -> features.toSet() to category }
        for ((features, categoryId) in distinct) {
            val perClass = classCounts.getOrPut(categoryId) { HashMap() }
            val tokens = features.filterTo(HashSet()) {
                (it.startsWith(FeatureExtractor.WORD_PREFIX) && it != FeatureExtractor.NUMBER_TOKEN) ||
                    it.startsWith(FeatureExtractor.SIC_PREFIX)
            }
            if (tokens.isNotEmpty()) merchants.add(tokens to categoryId)
            for (f in features) {
                perClass[f] = (perClass[f] ?: 0L) + 1L
                globalCounts[f] = (globalCounts[f] ?: 0L) + 1L
            }
        }

        val vocab = globalCounts.keys
        val vocabSize = vocab.size
        val totalAll = globalCounts.values.sum()

        val weights = HashMap<Long, Map<String, Double>>(classes.size)
        for (category in classes) {
            val perClass = classCounts[category] ?: emptyMap()
            val classTotal = perClass.values.sum()
            val complementTotal = totalAll - classTotal

            // Unnormalized complement log-weights for every feature in the vocabulary.
            val rawWeights = HashMap<String, Double>(vocabSize)
            for (f in vocab) {
                val complementCount = (globalCounts[f] ?: 0L) - (perClass[f] ?: 0L)
                rawWeights[f] = ln((complementCount + alpha) / (complementTotal + alpha * vocabSize))
            }

            // Weight normalization (the "W" in WCNB): divide by L1 norm so long, common classes
            // don't dominate purely by accumulating more (negative) weight.
            val l1 = rawWeights.values.sumOf { abs(it) }
            val normalized = if (l1 == 0.0) rawWeights else rawWeights.mapValues { it.value / l1 }
            weights[category] = normalized
        }

        val tokenCategories = HashMap<String, HashMap<Long, Int>>()
        for ((tokens, category) in merchants) {
            for (t in tokens) {
                val perCategory = tokenCategories.getOrPut(t) { HashMap() }
                perCategory[category] = (perCategory[category] ?: 0) + 1
            }
        }

        return TransactionCategoryModel(weights, tokenCategories)
    }
}
