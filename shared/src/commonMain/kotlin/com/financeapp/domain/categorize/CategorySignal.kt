package com.financeapp.domain.categorize

import com.financeapp.data.categorize.ColdStartKnowledge

/**
 * One layer of the prediction cascade. Returns a [SignalResult] (a canonical category name plus a
 * confidence and reason) or null to defer to the next layer. Implementations must be pure and
 * side-effect free; the [CategoryPredictor] guards against exceptions.
 */
interface CategorySignal {
    val source: PredictionSource
    fun predict(input: PredictionInput): SignalResult?
}

/**
 * Wraps the trained per-user [TransactionCategoryModel]. Commits to the top leaf when it clears
 * [CategorizationThresholds.LEAF_MIN]; otherwise rolls sibling-leaf scores up to their parent and
 * commits there if the aggregate clears the floor; otherwise abstains. Scores are capped by how much
 * of the name the model recognised ([TransactionCategoryModel.evidence]).
 *
 * With [exactMatchOnly] it answers only for a merchant whose every word it has seen, so the cascade
 * can put the user's own exact history ahead of the bundled SIC table and partial guesses after it.
 */
class UserModelSignal(
    private val model: TransactionCategoryModel,
    private val resolver: CategoryNameResolver,
    private val featureExtractor: FeatureExtractor = FeatureExtractor(),
    private val exactMatchOnly: Boolean = false
) : CategorySignal {

    override val source = PredictionSource.LEARNED_MODEL

    override fun predict(input: PredictionInput): SignalResult? {
        if (model.isEmpty) return null

        val features = featureExtractor.extract(input.merchantName, input.sic, input.amountCents)
        val groupOf: (Long) -> Long = { resolver.parentIdOf(it) ?: it }
        val evidence = model.evidence(features, groupOf) ?: return null
        if (exactMatchOnly && !evidence.exactMatch) return null
        val scores = model.scores(features, groupOf)
        if (scores.isEmpty()) return null

        // The classifier picks the category; the confidence is how much of the name was recognised
        // (strength) times how consistently the recognised parts point to that category (votes).
        val top = scores.maxByOrNull { it.value } ?: return null
        val leafConfidence = evidence.strength * (evidence.votes[top.key] ?: 0.0)
        if (leafConfidence >= CategorizationThresholds.LEAF_MIN) {
            val name = resolver.nameOf(top.key) ?: return null
            return SignalResult(
                categoryName = name,
                confidence = leafConfidence,
                reason = "Similar to transactions you categorized as $name",
                categoryId = top.key
            )
        }

        // Leaf isn't confident on its own — aggregate scores under each leaf's parent.
        val byParent = HashMap<Long, Double>()
        for ((categoryId, share) in evidence.votes) {
            val parentId = resolver.parentIdOf(categoryId) ?: continue
            byParent[parentId] = (byParent[parentId] ?: 0.0) + share
        }
        val topParent = byParent.maxByOrNull { it.value } ?: return null
        val parentConfidence = evidence.strength * topParent.value
        if (parentConfidence >= CategorizationThresholds.LEAF_MIN) {
            val name = resolver.nameOf(topParent.key) ?: return null
            return SignalResult(
                categoryName = name,
                confidence = parentConfidence,
                reason = "Looks like $name based on your history",
                categoryId = topParent.key
            )
        }
        return null
    }
}

/**
 * Categories a merchant's name may pick over its MCC's category though they are under another parent:
 * insurers all share one MCC, and tax software is sold as software (TODO 5.7).
 */
private val RELATED_ELSEWHERE = mapOf(
    "Insurance" to setOf("Auto Insurance", "Home Insurance", "Health Insurance"),
    "Electronics" to setOf("Tax Preparation")
)

/** Bundled OFX SIC-code → category. Suggests (never auto-applies) via a fixed prior. */
class SicLexiconSignal(
    private val coldStart: ColdStartKnowledge,
    private val resolver: CategoryNameResolver? = null
) : CategorySignal {
    override val source = PredictionSource.SIC

    override fun predict(input: PredictionInput): SignalResult? {
        val category = coldStart.categoryForSic(input.sic) ?: return null
        refinedByKeyword(category, input.merchantName)?.let { keyword ->
            return SignalResult(
                categoryName = keyword,
                confidence = CategorizationThresholds.SIC_PRIOR,
                reason = "Merchant category code ${input.sic?.trim()} is $category or similar; the name says $keyword"
            )
        }
        return SignalResult(
            categoryName = category,
            confidence = CategorizationThresholds.SIC_PRIOR,
            reason = "Merchant category code ${input.sic?.trim()} is usually $category"
        )
    }

    /**
     * An MCC is coarse (5814 is coffee shops and fast food alike), so a keyword in the name may pick
     * a sibling: it is used only when both land under the same parent category in the user's tree,
     * or for the few MCCs whose more exact category is kept elsewhere ([RELATED_ELSEWHERE]).
     */
    private fun refinedByKeyword(sicCategory: String, merchantName: String): String? {
        val resolver = resolver ?: return null
        val keyword = coldStart.categoryForName(merchantName) ?: return null
        val sicId = resolver.resolve(sicCategory) ?: return null
        val keywordId = resolver.resolve(keyword) ?: return null
        if (keywordId == sicId) return null
        val family = { id: Long -> resolver.parentIdOf(id) ?: id }
        return keyword.takeIf { family(keywordId) == family(sicId) || keyword in RELATED_ELSEWHERE[sicCategory].orEmpty() }
    }
}

/** Bundled merchant-keyword → category, matched on the merchant name. */
class KeywordLexiconSignal(private val coldStart: ColdStartKnowledge) : CategorySignal {
    override val source = PredictionSource.KEYWORD

    override fun predict(input: PredictionInput): SignalResult? {
        val category = coldStart.categoryForName(input.merchantName) ?: return null
        return SignalResult(
            categoryName = category,
            confidence = CategorizationThresholds.KEYWORD_PRIOR,
            reason = "“${input.merchantName.trim()}” looks like $category"
        )
    }
}

/**
 * Last-resort default purely from the amount sign: credits → income, debits → a miscellaneous
 * expense. Always fires, at a deliberately low confidence, so the cascade can offer *something*.
 */
class AmountSignDefaultSignal(
    private val incomeCategoryName: String = "Other Income",
    private val expenseCategoryName: String = "Miscellaneous"
) : CategorySignal {
    override val source = PredictionSource.AMOUNT_SIGN

    override fun predict(input: PredictionInput): SignalResult {
        return if (input.amountCents >= 0) {
            SignalResult(incomeCategoryName, CategorizationThresholds.AMOUNT_SIGN, "Defaulted from a deposit")
        } else {
            SignalResult(expenseCategoryName, CategorizationThresholds.AMOUNT_SIGN, "Defaulted from a withdrawal")
        }
    }
}
