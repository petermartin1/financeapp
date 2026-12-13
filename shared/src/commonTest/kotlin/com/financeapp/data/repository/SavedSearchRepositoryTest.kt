package com.financeapp.data.repository

import com.financeapp.domain.model.SavedSearch
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Named register searches stored in the database (TODO 5.4). */
class SavedSearchRepositoryTest {
    private lateinit var database: Database
    private lateinit var repo: SavedSearchRepositoryImpl

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repo = SavedSearchRepositoryImpl(database)
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    @Test
    fun `starts empty`() = runTest {
        assertTrue(repo.observeSavedSearches().first().isEmpty())
    }

    @Test
    fun `every field round-trips`() = runTest {
        val search = SavedSearch(
            name = "Big rent", query = "rent", categoryId = 42, showCleared = false, showUncleared = true,
            minAmount = 100_000, maxAmount = 1_000_000_000_000,
            startDate = LocalDate(2024, 1, 1), endDate = LocalDate(2024, 12, 31)
        )
        val id = repo.saveSearch(search)

        assertEquals(listOf(search.copy(id = id)), repo.observeSavedSearches().first())
    }

    @Test
    fun `open-ended fields stay null`() = runTest {
        val id = repo.saveSearch(SavedSearch(name = "All"))

        assertEquals(listOf(SavedSearch(id = id, name = "All")), repo.observeSavedSearches().first())
    }

    @Test
    fun `saving under an existing name replaces it, ignoring case and spaces`() = runTest {
        val first = repo.saveSearch(SavedSearch(name = "Groceries", query = "safeway"))
        val second = repo.saveSearch(SavedSearch(name = "  groceries ", query = "kroger"))

        assertEquals(first, second)
        assertEquals(listOf(SavedSearch(id = first, name = "groceries", query = "kroger")), repo.observeSavedSearches().first())
    }

    @Test
    fun `searches are listed by name`() = runTest {
        repo.saveSearch(SavedSearch(name = "zoo"))
        repo.saveSearch(SavedSearch(name = "Alpha"))
        repo.saveSearch(SavedSearch(name = "beta"))

        assertEquals(listOf("Alpha", "beta", "zoo"), repo.observeSavedSearches().first().map { it.name })
    }

    @Test
    fun `delete removes only that search`() = runTest {
        val a = repo.saveSearch(SavedSearch(name = "A"))
        repo.saveSearch(SavedSearch(name = "B"))
        repo.deleteSearch(a)

        assertEquals(listOf("B"), repo.observeSavedSearches().first().map { it.name })
    }

    @Test
    fun `a blank or overlong name is refused`() = runTest {
        assertFailsWith<IllegalArgumentException> { repo.saveSearch(SavedSearch(name = "   ")) }
        assertFailsWith<IllegalArgumentException> { repo.saveSearch(SavedSearch(name = "x".repeat(101))) }
        repo.saveSearch(SavedSearch(name = "x".repeat(100)))
    }
}
