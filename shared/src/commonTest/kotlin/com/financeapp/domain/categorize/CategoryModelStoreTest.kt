package com.financeapp.domain.categorize

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CategoryModelStoreTest {

    private fun samples() = listOf(
        TrainingSample("Starbucks", null, -600, 10L),
        TrainingSample("Shell", null, -5000, 20L)
    )

    @Test
    fun `trains lazily and caches the result across calls`() = runTest {
        var calls = 0
        val store = CategoryModelStore(trainingData = { calls++; samples() })

        val first = store.model()
        val second = store.model()

        assertEquals(1, calls, "training data should be fetched only once while the cache is warm")
        assertSame(first, second, "the same model instance should be returned from cache")
        assertTrue(!first.isEmpty)
    }

    @Test
    fun `invalidation forces a retrain on the next access`() = runTest {
        var calls = 0
        val store = CategoryModelStore(trainingData = { calls++; samples() })

        store.model()
        store.invalidate()
        store.model()

        assertEquals(2, calls, "after invalidation the next access should retrain")
    }

    @Test
    fun `abstains gracefully when there is no training data`() = runTest {
        val store = CategoryModelStore(trainingData = { emptyList() })
        assertTrue(store.model().isEmpty)
    }

    @Test
    fun `invalidating during a training run isn't undone when that run finishes`() = runTest {
        var calls = 0
        lateinit var store: CategoryModelStore
        store = CategoryModelStore(trainingData = {
            if (++calls == 1) store.invalidate() // a correction lands after the data was read
            samples()
        })

        store.model()
        store.model()

        assertEquals(2, calls)
    }

    @Test
    fun `a change to the transactions forces a retrain`() = runTest {
        var calls = 0
        var version = 1L
        val store = CategoryModelStore(trainingData = { calls++; samples() }, dataVersion = { version })

        store.model()
        store.model()
        assertEquals(1, calls)

        version++
        store.model()
        assertEquals(2, calls)
    }
}
