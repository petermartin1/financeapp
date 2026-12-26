package com.financeapp.data.fileimport

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import kotlin.test.Test
import kotlin.test.assertEquals

class ImportSplitsTest {
    private val categories = listOf(
        Category(id = 1, name = "Groceries", type = CategoryType.EXPENSE),
        Category(id = 2, name = "Household", type = CategoryType.EXPENSE),
        Category(id = 3, name = "Cleaning", parentId = 2, type = CategoryType.EXPENSE),
        Category(id = 4, name = "Auto", type = CategoryType.EXPENSE),
        Category(id = 5, name = "Fuel", parentId = 4, type = CategoryType.EXPENSE),
        Category(id = 6, name = "Home", type = CategoryType.EXPENSE),
        Category(id = 7, name = "Fuel", parentId = 6, type = CategoryType.EXPENSE)
    )

    @Test
    fun `matches full paths and unique leaf names, case-insensitively, ignoring a class suffix`() {
        val resolved = resolveImportedSplits(
            parentAmount = -10000,
            splits = listOf(
                ImportedSplit("household:cleaning/Business", "soap", -3000),
                ImportedSplit("Cleaning", null, -2000),
                ImportedSplit("GROCERIES", null, -5000)
            ),
            categories = categories
        )
        assertEquals(
            listOf(ResolvedSplit(3, "soap", -3000), ResolvedSplit(3, null, -2000), ResolvedSplit(1, null, -5000)),
            resolved
        )
    }

    @Test
    fun `unknown, ambiguous and transfer categories import as uncategorized`() {
        val resolved = resolveImportedSplits(
            parentAmount = -900,
            splits = listOf(
                ImportedSplit("Nope", null, -100),
                ImportedSplit("Fuel", null, -200),
                ImportedSplit("[Savings]", null, -300),
                ImportedSplit("Auto:Fuel", null, -300)
            ),
            categories = categories
        )
        assertEquals(listOf(null, null, null, 5L), resolved.map { it.categoryId })
    }

    @Test
    fun `splits that don't cover the whole amount get an uncategorized remainder line`() {
        val resolved = resolveImportedSplits(
            parentAmount = -10000,
            splits = listOf(ImportedSplit("Groceries", null, -6000), ImportedSplit("Cleaning", null, -3000)),
            categories = categories
        )
        assertEquals(-10000L, resolved.sumOf { it.amount })
        assertEquals(ResolvedSplit(null, "Unallocated split remainder", -1000), resolved.last())
    }

    @Test
    fun `a single split line is not a split`() {
        val resolved = resolveImportedSplits(
            parentAmount = -500,
            splits = listOf(ImportedSplit("Groceries", null, -500)),
            categories = categories
        )
        assertEquals(emptyList(), resolved)
    }

    @Test
    fun `a category whose own name has a slash is found by its full name before the class is cut off`() {
        val withSlash = categories + listOf(
            Category(id = 20, name = "Housing", type = CategoryType.EXPENSE),
            Category(id = 21, name = "Mortgage/Rent", parentId = 20, type = CategoryType.EXPENSE)
        )
        val resolver = ImportCategoryResolver(withSlash)
        assertEquals(21L, resolver.resolve("Housing:Mortgage/Rent"))
        assertEquals(21L, resolver.resolve("mortgage/rent"))
        assertEquals(21L, resolver.resolve("Housing:Mortgage/Rent/Business"))
        assertEquals(3L, resolver.resolve("Household:Cleaning/Home"))
    }
}
