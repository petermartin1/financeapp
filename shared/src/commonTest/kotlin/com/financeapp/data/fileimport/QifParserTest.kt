package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class QifParserTest {

    private val parser = QifParser()

    @Test
    fun `parses transactions with payee, amount and date`() {
        val content = "!Type:Bank\n" +
            "D01/15/2024\nT-50.00\nPCoffee\n^\n" +
            "D01/16/2024\nT100.00\nPPaycheck\n^\n"

        val txns = parser.parse(content).getOrThrow()

        assertEquals(2, txns.size)
        assertEquals("Coffee", txns[0].name)
        assertEquals(-5000L, txns[0].amount)
    }

    @Test
    fun `the same transaction gets a stable fitId regardless of its position`() {
        val fileA = "!Type:Bank\n" +
            "D01/15/2024\nT-50.00\nPCoffee\n^\n"
        val fileB = "!Type:Bank\n" +
            "D01/10/2024\nT100.00\nPPaycheck\n^\n" +
            "D01/15/2024\nT-50.00\nPCoffee\n^\n"

        val coffeeA = parser.parse(fileA).getOrThrow().single { it.name == "Coffee" }
        val coffeeB = parser.parse(fileB).getOrThrow().single { it.name == "Coffee" }

        assertEquals(coffeeA.fitId, coffeeB.fitId)
    }

    @Test
    fun `two identical transactions in one file get distinct fitIds`() {
        val content = "!Type:Bank\n" +
            "D01/15/2024\nT-5.00\nPCoffee\n^\n" +
            "D01/15/2024\nT-5.00\nPCoffee\n^\n"

        val txns = parser.parse(content).getOrThrow()

        assertEquals(2, txns.size)
        assertNotEquals(txns[0].fitId, txns[1].fitId)
    }

    @Test
    fun `parses Quicken space-padded dates with an apostrophe year`() {
        // Quicken pads single-digit months/days with a space: "D1/ 5'24", "D 3/15'24".
        val content = "!Type:Bank\n" +
            "D1/ 5'24\nT-10.00\nPCoffee\n^\n" +
            "D 3/15'24\nT-20.00\nPGas\n^\n"

        val txns = parser.parse(content).getOrThrow()

        assertEquals(
            listOf(LocalDate(2024, 1, 5), LocalDate(2024, 3, 15)),
            txns.map { it.date }
        )
    }

    @Test
    fun `parseDetailed counts transaction records it could not read`() {
        val content = "!Type:Bank\n" +
            "D01/15/2024\nT-5.00\nPCoffee\n^\n" +
            "D13/45/2024\nT-6.00\nPBad date\n^\n" +
            "D01/16/2024\nPNo amount\n^\n"

        val parsed = parser.parseDetailed(content).getOrThrow()

        assertEquals(listOf("Coffee"), parsed.transactions.map { it.name })
        assertEquals(2, parsed.skippedRows)
    }

    @Test
    fun `parseDetailed does not count category-list records as skipped`() {
        val content = "!Type:Cat\nNGroceries\nDFood shopping\nE\n^\n" +
            "!Type:Bank\nD01/15/2024\nT-5.00\nPCoffee\n^\n"

        val parsed = parser.parseDetailed(content).getOrThrow()

        assertEquals(1, parsed.transactions.size)
        assertEquals(0, parsed.skippedRows)
    }

    @Test
    fun `an apostrophe year is always in the 2000s`() {
        // Quicken writes 20xx years as MM/DD'YY.
        val txns = parser.parse("!Type:Bank\nD1/5'55\nT-1.00\nPA\n^\n").getOrThrow()
        assertEquals(2055, txns.single().date.year)
    }

    @Test
    fun `two-digit slash years use the same cutoff as CSV import`() {
        val qif = parser.parse("!Type:Bank\nD1/5/60\nT-1.00\nPA\n^\nD1/5/70\nT-1.00\nPB\n^\n").getOrThrow()
        val csv = CsvParser().parse("Date,Amount,Description\n01/05/60,-1.00,A\n01/05/70,-1.00,B\n", TestCsvConfigs.GENERIC).getOrThrow()

        assertEquals(csv.map { it.date.year }, qif.map { it.date.year })
    }

    @Test
    fun `split lines are read as splits with category, memo and amount`() {
        val content = "!Type:Bank\n" +
            "D03/01/2024\nT-100.00\nPCostco\nLGroceries\n" +
            "SGroceries\nEfood\n$-60.00\n" +
            "SHousehold:Cleaning\n$-40.00\n^\n"

        val txn = parser.parse(content).getOrThrow().single()

        assertEquals(-10000L, txn.amount)
        assertEquals(
            listOf(
                ImportedSplit(categoryPath = "Groceries", memo = "food", amount = -6000),
                ImportedSplit(categoryPath = "Household:Cleaning", memo = null, amount = -4000)
            ),
            txn.splits
        )
    }

    @Test
    fun `the L line is kept as the transaction's category`() {
        val txns = parser.parse("!Type:Bank\nD03/01/2024\nT-5.00\nPA\nLFood:Dining\n^\nD03/02/2024\nT-6.00\nPB\n^\n").getOrThrow()

        assertEquals(listOf("Food:Dining", null), txns.map { it.category })
    }

    @Test
    fun `a split with no category line keeps its amount`() {
        val content = "!Type:Bank\n" +
            "D03/01/2024\nT-10.00\nPStore\n" +
            "SGroceries\n$-7.00\n" +
            "EMisc\n$-3.00\n^\n"

        val splits = parser.parse(content).getOrThrow().single().splits

        assertEquals(listOf(-700L, -300L), splits.map { it.amount })
        assertEquals(listOf("Groceries", null), splits.map { it.categoryPath })
        assertEquals("Misc", splits[1].memo)
    }

    @Test
    fun `transactions without split lines have no splits`() {
        val content = "!Type:Bank\nD01/15/2024\nT-50.00\nPCoffee\n^\n"
        assertEquals(emptyList(), parser.parse(content).getOrThrow().single().splits)
    }
}
