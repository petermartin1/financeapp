package com.financeapp.data.repository

import com.financeapp.domain.matching.PayeeMatcher
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.MatchType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeAlias
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class PayeeMatchingRepositoryImplTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var repo: PayeeMatchingRepositoryImpl
    private lateinit var payees: PayeeRepositoryImpl
    private lateinit var categories: CategoryRepositoryImpl

    private val created = Instant.fromEpochMilliseconds(1_700_000_000_000)

    @BeforeTest
    fun setup() {
        database = createTestDatabase()
        repo = PayeeMatchingRepositoryImpl(database, PayeeMatcher(), dispatcher)
        payees = PayeeRepositoryImpl(database, dispatcher)
        categories = CategoryRepositoryImpl(database, dispatcher)
    }

    private fun alias(name: String, payeeId: Long, categoryId: Long? = null) = PayeeAlias(
        aliasName = name,
        canonicalPayeeId = payeeId,
        matchType = MatchType.MANUAL,
        confidence = 0.9,
        preferredCategoryId = categoryId,
        createdAt = created
    )

    // --- alias storage ---

    @Test
    fun `an alias is stored normalized and found again from the raw bank spelling`() = runTest {
        val starbucks = payees.insertPayee(Payee(name = "Starbucks"))
        repo.batchInsertAliases(listOf(alias("STARBUCKS #1234", starbucks)))

        val found = repo.getAliasByName("  Starbucks   #1234 ")

        assertEquals("starbucks 1234", found?.aliasName)
        assertEquals(starbucks, found?.canonicalPayeeId)
        assertEquals(MatchType.MANUAL, found?.matchType)
        assertEquals(0.9, found?.confidence)
        assertEquals(created, found?.createdAt)
    }

    @Test
    fun `looking up an unknown alias returns null`() = runTest {
        assertNull(repo.getAliasByName("NOBODY"))
    }

    @Test
    fun `batch insert skips aliases whose normalized name is already stored`() = runTest {
        val a = payees.insertPayee(Payee(name = "Amazon"))
        val b = payees.insertPayee(Payee(name = "Other"))
        repo.batchInsertAliases(listOf(alias("AMZN MKTP", a)))

        // Same normalized name ("amzn mktp") for a different payee must not overwrite or duplicate.
        val ids = repo.batchInsertAliases(listOf(alias("  Amzn   Mktp ", b), alias("NETFLIX.COM", b)))

        assertEquals(1, ids.size)
        assertEquals(a, repo.getAliasByName("AMZN MKTP")?.canonicalPayeeId)
        assertEquals(b, repo.getAliasByName("netflixcom")?.canonicalPayeeId)
    }

    @Test
    fun `batch insert of an empty list inserts nothing`() = runTest {
        assertEquals(emptyList(), repo.batchInsertAliases(emptyList()))
    }

    @Test
    fun `aliases are listed per canonical payee only`() = runTest {
        val a = payees.insertPayee(Payee(name = "A"))
        val b = payees.insertPayee(Payee(name = "B"))
        repo.batchInsertAliases(listOf(alias("A ONE", a), alias("A TWO", a), alias("B ONE", b)))

        assertEquals(listOf("a one", "a two"), repo.getAliasesByPayeeId(a).map { it.aliasName }.sorted())
        assertEquals(listOf("b one"), repo.getAliasesByPayeeId(b).map { it.aliasName })
    }

    @Test
    fun `deleting an alias removes only that alias`() = runTest {
        val a = payees.insertPayee(Payee(name = "A"))
        val (first, _) = repo.batchInsertAliases(listOf(alias("KEEP ME", a), alias("DROP ME", a))).let {
            // ids come back in input order of the new aliases
            it[1] to it[0]
        }
        repo.deleteAlias(first)

        assertNull(repo.getAliasByName("DROP ME"))
        assertEquals(a, repo.getAliasByName("KEEP ME")?.canonicalPayeeId)
    }

    @Test
    fun `batch lookup returns aliases keyed by normalized name and ignores unknown names`() = runTest {
        val a = payees.insertPayee(Payee(name = "A"))
        repo.batchInsertAliases(listOf(alias("SHELL OIL 123", a)))

        val map = repo.getAliasesByNames(listOf("Shell Oil #123", "UNKNOWN"))

        assertEquals(setOf("shell oil 123"), map.keys)
        assertEquals(emptyMap(), repo.getAliasesByNames(emptyList()))
    }

    @Test
    fun `an alias keeps its preferred category`() = runTest {
        val groceries = categories.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))
        val a = payees.insertPayee(Payee(name = "Kroger"))
        repo.batchInsertAliases(listOf(alias("KROGER 555", a, groceries)))

        assertEquals(groceries, repo.getAliasByName("KROGER 555")?.preferredCategoryId)
    }

    // --- resolvePayeeNames ---

    @Test
    fun `a remembered alias auto-resolves the name with its preferred category`() = runTest {
        val groceries = categories.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))
        val kroger = payees.insertPayee(Payee(name = "Kroger"))
        repo.batchInsertAliases(listOf(alias("KROGER #555", kroger, groceries)))

        val result = repo.resolvePayeeNames(listOf("KROGER #555"), listOf(Payee(id = kroger, name = "Kroger")))

        assertEquals(kroger, result.autoResolved["KROGER #555"]?.payeeId)
        assertEquals(groceries, result.autoResolved["KROGER #555"]?.preferredCategoryId)
        assertTrue(result.needsReview.isEmpty())
    }

    @Test
    fun `unknown names need review, counted per transaction and sorted case-insensitively`() = runTest {
        val result = repo.resolvePayeeNames(
            importedNames = listOf("zeta corp", "Alpha Inc", "zeta corp", "beta llc", "zeta corp"),
            existingPayees = emptyList()
        )

        assertEquals(listOf("Alpha Inc", "beta llc", "zeta corp"), result.needsReview.map { it.importedName })
        assertEquals(listOf(1, 1, 3), result.needsReview.map { it.transactionCount })
        assertTrue(result.autoResolved.isEmpty())
    }

    @Test
    fun `blank imported names are neither resolved nor reviewed`() = runTest {
        val result = repo.resolvePayeeNames(listOf("", "   ", "REAL NAME"), emptyList())

        assertEquals(listOf("REAL NAME"), result.needsReview.map { it.importedName })
        assertTrue(result.autoResolved.isEmpty())
    }

    @Test
    fun `an existing payee with the same name is suggested for review, not auto-applied`() = runTest {
        val existing = Payee(id = 7, name = "Home Depot")
        val result = repo.resolvePayeeNames(listOf("HOME DEPOT"), listOf(existing))

        val entry = result.needsReview.single()
        assertEquals(listOf(7L), entry.suggestedMatches.map { it.payee.id })
        assertTrue(result.autoResolved.isEmpty())
    }

    @Test
    fun `similar names earlier in the same file are surfaced, later ones are not`() = runTest {
        val result = repo.resolvePayeeNames(listOf("WALMART STORE 1", "WALMART STORE 2"), emptyList())

        val (first, second) = result.needsReview
        assertEquals(emptyList(), first.similarInImport)
        assertEquals(listOf("WALMART STORE 1"), second.similarInImport)
    }

    @Test
    fun `an alias-resolved name is not offered as a similar in-file name`() = runTest {
        val walmart = payees.insertPayee(Payee(name = "Walmart"))
        repo.batchInsertAliases(listOf(alias("WALMART STORE 1", walmart)))

        val result = repo.resolvePayeeNames(listOf("WALMART STORE 1", "WALMART STORE 2"), emptyList())

        assertEquals(listOf("WALMART STORE 2"), result.needsReview.map { it.importedName })
        assertEquals(emptyList(), result.needsReview.single().similarInImport)
    }

    @Test
    fun `the SIC code supplied for a name is carried to its review entry`() = runTest {
        val result = repo.resolvePayeeNames(
            listOf("CHIPOTLE 0042", "UNKNOWN SHOP"),
            emptyList(),
            payeeSics = mapOf("CHIPOTLE 0042" to "5812")
        )

        assertEquals(mapOf("CHIPOTLE 0042" to "5812", "UNKNOWN SHOP" to null),
            result.needsReview.associate { it.importedName to it.sic })
    }
}
