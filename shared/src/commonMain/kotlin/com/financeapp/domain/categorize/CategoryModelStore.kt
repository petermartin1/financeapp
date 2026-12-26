package com.financeapp.domain.categorize

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * In-memory cache of the trained per-user [TransactionCategoryModel]. There is **no table and no
 * migration**: the model is derived from the user's own transactions and retrained lazily.
 *
 * The model is retrained when [dataVersion] has changed since it was trained (any transaction edit)
 * or after [invalidate], so the next prediction picks up the latest data. A [Mutex] serializes concurrent access so a
 * burst of predictions during an import triggers at most one training pass.
 */
class CategoryModelStore(
    private val trainingData: suspend () -> List<TrainingSample>,
    private val trainer: CategoryModelTrainer = CategoryModelTrainer(),
    private val dataVersion: suspend () -> Long = { 0L }
) {
    private val mutex = Mutex()
    private val invalidations = AtomicLong()

    /** A trained model and the state of the data it was trained from, read before training began. */
    private data class Cached(val invalidations: Long, val dataVersion: Long, val model: TransactionCategoryModel)
    private var cached: Cached? = null

    /** The current model, training it (once) if the cache is cold or out of date. */
    suspend fun model(): TransactionCategoryModel = mutex.withLock {
        val invalidation = invalidations.get()
        val version = dataVersion()
        cached?.takeIf { it.invalidations == invalidation && it.dataVersion == version }?.model
            ?: trainer.train(trainingData()).also { cached = Cached(invalidation, version, it) }
    }

    /** Makes the next [model] call retrain from fresh data, even if a training run is under way. */
    fun invalidate() {
        invalidations.incrementAndGet()
    }
}
