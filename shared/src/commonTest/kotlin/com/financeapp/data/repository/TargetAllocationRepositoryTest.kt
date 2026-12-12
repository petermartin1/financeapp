package com.financeapp.data.repository

import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Stored target allocation per symbol (TODO 3.4). */
class TargetAllocationRepositoryTest {
    private lateinit var database: Database
    private lateinit var repo: TargetAllocationRepositoryImpl

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repo = TargetAllocationRepositoryImpl(database)
    }

    @AfterTest
    fun tearDown() = database.clearAllTables()

    @Test
    fun `starts with no targets`() = runTest {
        assertTrue(repo.observeTargets().first().isEmpty())
    }

    @Test
    fun `a target is stored per upper-cased symbol and can be replaced`() = runTest {
        repo.setTarget(" vti ", 6_000)
        repo.setTarget("BND", 4_000)
        repo.setTarget("VTI", 5_500)

        assertEquals(mapOf("VTI" to 5_500, "BND" to 4_000), repo.observeTargets().first())
    }

    @Test
    fun `a null target clears it and zero is kept as a target`() = runTest {
        repo.setTarget("VTI", 6_000)
        repo.setTarget("CASHCO", 0)
        repo.setTarget("VTI", null)

        assertEquals(mapOf("CASHCO" to 0), repo.observeTargets().first())
    }

    @Test
    fun `the flow re-emits after a change`() = runTest {
        val flow = repo.observeTargets()
        assertTrue(flow.first().isEmpty())

        repo.setTarget("VTI", 10_000)

        assertEquals(mapOf("VTI" to 10_000), flow.first { it.isNotEmpty() })
    }

    @Test
    fun `targets outside 0 to 100 percent are rejected`() = runTest {
        assertFailsWith<IllegalArgumentException> { repo.setTarget("VTI", 10_001) }
        assertFailsWith<IllegalArgumentException> { repo.setTarget("VTI", -1) }
        assertFailsWith<IllegalArgumentException> { repo.setTarget("  ", 100) }
    }
}
