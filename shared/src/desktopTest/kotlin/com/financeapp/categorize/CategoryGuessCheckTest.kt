package com.financeapp.categorize

import com.financeapp.data.categorize.ColdStartKnowledge
import com.financeapp.data.fileimport.CsvParser
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.categorize.PredictionInput
import com.financeapp.domain.categorize.PredictionSource
import com.financeapp.domain.categorize.TrainingSample
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TODO 5.7: checks the category guesses for new payees against your own transactions. Export
 * Transactions as CSV from the app, then:
 *   ./gradlew :shared:desktopTest --rerun -PguessCsv=/path/to/transactions.csv --tests '*CategoryGuessCheckTest'
 * Each payee is hidden in turn, guessed from all the others, and compared with the category you gave
 * it most often. The result goes to shared/build/reports/category-guesses.txt: totals on the first
 * line, then the payees guessed wrong or not at all. Delete it, and the export, afterwards.
 *
 * The export has payee names, not the bank's own text or merchant codes, so this checks the
 * name-based guesses only.
 */
class CategoryGuessCheckTest {

    private class Row(val payee: String, val categoryId: Long, val cents: Long)

    class Report(val right: Int, val wrong: List<String>, val noGuess: List<String>, val wrongAutoApplied: Int) {
        val totals: String get() {
            val guessed = right + wrong.size
            val share = if (guessed == 0) "no guesses" else "${right * 100 / guessed}% of guesses right"
            return "${guessed + noGuess.size} payees: $right right, ${wrong.size} wrong, ${noGuess.size} no guess ($share); $wrongAutoApplied wrong ones would be applied without asking"
        }
    }

    private fun check(csv: String): Report {
        val lines = CsvParser().readRows(csv)
        val header = lines.first().map { name -> name.filter { it.isLetter() } }
        fun column(name: String) = header.indexOf(name).also { require(it >= 0) { "No $name column: export Transactions as CSV from the app" } }
        val payeeAt = column("Payee"); val categoryAt = column("Category"); val amountAt = column("Amount"); val transferAt = column("Transfer")

        // Category paths ("Food > Groceries") back into a tree. The type isn't in the file and isn't used by the guesses.
        val categories = LinkedHashMap<String, Category>()
        fun categoryId(path: String): Long = categories[path]?.id ?: run {
            val parent = path.substringBeforeLast(" > ", "").takeIf { it.isNotEmpty() }?.let(::categoryId)
            Category(id = categories.size + 1L, name = path.substringAfterLast(" > "), parentId = parent, type = CategoryType.EXPENSE)
                .also { categories[path] = it }.id
        }
        val rows = lines.drop(1).filter { it.size == header.size && it[transferAt].isBlank() && it[payeeAt].isNotBlank() && it[categoryAt].isNotBlank() }
            .map { Row(it[payeeAt].trim(), categoryId(it[categoryAt].trim()), it[amountAt].trim().toBigDecimal().movePointRight(2).toLong()) }

        val byId = categories.values.associateBy { it.id }
        val coldStart = ColdStartKnowledge.bundled()
        val wrong = mutableListOf<String>(); val noGuess = mutableListOf<String>()
        var right = 0; var wrongAuto = 0
        for ((payee, own) in rows.groupBy { it.payee.lowercase() }) {
            val expected = byId.getValue(own.groupingBy { it.categoryId }.eachCount().maxBy { it.value }.key)
            val history = rows.filter { it.payee.lowercase() != payee }.map { TrainingSample(it.payee, null, it.cents, it.categoryId) }
            val predictor = runBlocking { CategoryPredictionService(CategoryModelStore({ history }), coldStart).newBatch(categories.values.toList()) }
            val name = own.first().payee
            val guess = predictor.predict(PredictionInput(name, null, own.first().cents))
            when {
                guess == null || guess.source == PredictionSource.AMOUNT_SIGN -> noGuess += "$name (${expected.name})"
                guess.categoryId == expected.id || guess.categoryId == expected.parentId -> right++
                else -> {
                    if (guess.autoApply) wrongAuto++
                    wrong += "$name: you chose ${expected.name}, guessed ${byId.getValue(guess.categoryId).name} (${guess.source}${if (guess.autoApply) ", applied without asking" else ""})"
                }
            }
        }
        return Report(right, wrong, noGuess, wrongAuto)
    }

    @Test
    fun `check the guesses against an exported file`() {
        val path = System.getProperty("financeapp.guessCsv")
        Assume.assumeTrue("needs -PguessCsv=<file>", path != null)
        val report = check(File(path!!).readText())
        File("build/reports").mkdirs()
        File("build/reports/category-guesses.txt").writeText(
            "${report.totals}\n\nWRONG\n${report.wrong.joinToString("\n")}\n\nNO GUESS\n${report.noGuess.joinToString("\n")}\n"
        )
    }

    @Test
    fun `the check counts right, wrong and missing guesses`() {
        val report = check(
            """
            Date,Account,Payee,Category,Amount,Memo,Cleared,Reconciled,Transfer
            2026-03-01,Checking,Joes Pizza,Food & Dining > Restaurants,-25.00,,Y,N,
            2026-03-02,Checking,"Corner Pharmacy, Inc",Food & Dining > Restaurants,-9.50,,Y,N,
            2026-03-03,Checking,Main Street Pharmacy,Health > Pharmacy/Prescriptions,-9.50,,Y,N,
            2026-03-04,Checking,Uwajimaya,Food & Dining > Groceries,-60.00,,Y,N,
            2026-03-05,Checking,Move,,-60.00,,Y,N,Savings
            """.trimIndent()
        )
        assertEquals(listOf("Uwajimaya (Groceries)"), report.noGuess)
        assertEquals(2, report.right, report.totals)
        assertEquals(1, report.wrong.size, report.wrong.toString())
        assertTrue(report.wrong.single().startsWith("Corner Pharmacy, Inc: you chose Restaurants, guessed Pharmacy"), report.wrong.toString())
        assertEquals(0, report.wrongAutoApplied)
    }
}
