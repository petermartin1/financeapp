package com.financeapp.data.backup

import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.db.schema.SplitItems
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Budget
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.ExportFormat
import com.financeapp.domain.model.ExportOptions
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the CSV and OFX exports actually write, row by row, from a real in-memory database. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportRepositoryFormatTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val database = createTestDatabase()
    private val accounts = AccountRepositoryImpl(database, dispatcher)
    private val transactions = TransactionRepositoryImpl(database, dispatcher)
    private val categories = CategoryRepositoryImpl(database, dispatcher)
    private val payees = PayeeRepositoryImpl(database, dispatcher)
    private val export = ExportRepository(database)
    private val march15 = LocalDate(2026, 3, 15)

    private fun account(name: String = "Checking", type: AccountType = AccountType.CHECKING, institution: String? = "Test Bank", active: Boolean = true) =
        runBlocking { accounts.insertAccount(TestDataFactory.createTestAccount(name = name, type = type, institution = institution, isActive = active)) }

    private fun txn(
        accountId: Long, amount: Long, memo: String? = null, payeeId: Long? = null, categoryId: Long? = null,
        cleared: Boolean = false, reconciled: Boolean = false, importId: String? = null, date: LocalDate = march15
    ) = runBlocking {
        transactions.insertTransaction(
            TestDataFactory.createTestTransaction(
                accountId = accountId, date = date, amount = amount, memo = memo, payeeId = payeeId,
                categoryId = categoryId, isCleared = cleared, isReconciled = reconciled, importId = importId
            )
        )
    }

    private fun category(name: String, type: CategoryType = CategoryType.EXPENSE) =
        runBlocking { categories.insertCategory(TestDataFactory.createTestCategory(name = name, type = type)) }

    private fun payee(name: String) = runBlocking { payees.insertPayee(TestDataFactory.createTestPayee(name = name)) }

    private fun csv(options: ExportOptions = ExportOptions()) = export.exportTransactions(options)
    private fun csvRows(options: ExportOptions = ExportOptions()) = csv(options).first.trimEnd('\n').lines().drop(1)
    private fun ofx(options: ExportOptions = ExportOptions(format = ExportFormat.OFX)) = export.exportTransactions(options)

    // --- CSV ---

    @Test
    fun `a CSV row carries the date, names, signed amount and flags`() {
        val checking = account("Checking")
        txn(checking, -123_456_789, memo = "weekly", payeeId = payee("Acme Market"), categoryId = category("Groceries"), cleared = true)

        val (content, count) = csv()

        assertEquals(1, count)
        assertEquals(
            "Date,Account,Payee,Category,Amount,Memo,Cleared,Reconciled,Transfer\n" +
                "2026-03-15,Checking,Acme Market,Groceries,-1234567.89,weekly,Y,N,\n",
            content
        )
    }

    @Test
    fun `cents are always written with two decimals and the right sign`() {
        val checking = account()
        txn(checking, 5, memo = "a")
        txn(checking, -5, memo = "b")
        txn(checking, 0, memo = "c")
        txn(checking, 100, memo = "d")
        txn(checking, -1_000_000_000_01, memo = "e")

        val amounts = csvRows().associate { row -> row.split(",").let { it[5] to it[4] } }
        assertEquals(mapOf("a" to "0.05", "b" to "-0.05", "c" to "0.00", "d" to "1.00", "e" to "-1000000000.01"), amounts)
    }

    @Test
    fun `a transaction without payee, category or memo leaves those fields empty`() {
        txn(account("Wallet"), -5_000, memo = null)
        assertEquals(listOf("2026-03-15,Wallet,,,-50.00,,N,N,"), csvRows())
    }

    @Test
    fun `commas, quotes and line breaks are quoted the CSV way`() {
        val checking = account("Joint, Main")
        txn(checking, -100, memo = "say \"hi\"", payeeId = payee("Smith, \"Jr\""))
        txn(checking, -200, memo = "line1\nline2")

        val content = csv().first
        assertTrue(content.contains("2026-03-15,\"Joint, Main\",\"Smith, \"\"Jr\"\"\",,-1.00,\"say \"\"hi\"\"\",N,N,\n"), content)
        assertTrue(content.contains(",-2.00,\"line1\nline2\",N,N,\n"), content)
    }

    @Test
    fun `excluding cleared transactions drops them from the file and the count`() {
        val checking = account()
        txn(checking, -100, memo = "cleared", cleared = true)
        txn(checking, -200, memo = "open")

        val (content, count) = csv(ExportOptions(includeCleared = false))
        assertEquals(1, count)
        assertFalse(content.contains("cleared"))
        assertTrue(content.contains("open"))
    }

    @Test
    fun `excluding reconciled transactions drops them but keeps merely cleared ones`() {
        val checking = account()
        txn(checking, -100, memo = "reconciled", cleared = true, reconciled = true)
        txn(checking, -200, memo = "cleared only", cleared = true)

        val (content, count) = csv(ExportOptions(includeReconciled = false))
        assertEquals(1, count)
        assertFalse(content.contains(",reconciled,"))
        assertTrue(content.contains("cleared only,Y,N"))
    }

    @Test
    fun `exporting one account leaves the others out`() {
        val checking = account("Checking")
        val savings = account("Savings", AccountType.SAVINGS)
        txn(checking, -100, memo = "from checking")
        txn(savings, 900, memo = "from savings")

        val (content, count) = csv(ExportOptions(accountId = savings))
        assertEquals(1, count)
        assertTrue(content.contains("Savings,,,9.00,from savings"))
        assertFalse(content.contains("from checking"))
    }

    @Test
    fun `an empty database exports just the header`() {
        val (content, count) = csv()
        assertEquals(0, count)
        assertEquals("Date,Account,Payee,Category,Amount,Memo,Cleared,Reconciled,Transfer\n", content)
    }

    @Test
    fun `text that a spreadsheet would run as a formula is neutralised`() {
        txn(account(), -100, memo = "=HYPERLINK(\"http://evil\",\"x\")", payeeId = payee("@SUM(A1)"))
        val row = csvRows().single()
        assertTrue(row.contains("'@SUM(A1)"), row)
        assertTrue(row.contains("'=HYPERLINK"), row)
    }

    @Test
    fun `text starting with plus, minus, tab or carriage return is neutralised too, in every CSV export`() {
        val checking = account("+Main")
        txn(checking, -100, memo = "-2+3")
        txn(checking, -200, memo = "\tcmd")
        txn(checking, -300, memo = "\rcmd")
        category("=Evil")
        val content = csv().first
        val rows = content.trimEnd('\n').split('\n').drop(1)   // split on \n only: one field holds a \r
        assertEquals(3, rows.size, content)
        assertTrue(rows.all { it.startsWith("2026-03-15,'+Main,") }, content)
        assertTrue(rows.any { it.contains(",-1.00,'-2+3,") }, rows.joinToString("\n"))
        assertTrue(rows.any { it.contains(",-2.00,\"'\tcmd\",") }, rows.joinToString("\n"))
        assertTrue(rows.any { it.contains(",-3.00,\"'\rcmd\",") }, rows.joinToString("\n"))
        assertTrue(export.exportAccounts().first.contains("\n'+Main,CHECKING"))
        assertTrue(export.exportCategories().first.contains("\n'=Evil,EXPENSE"))
    }

    @Test
    fun `a formula hidden behind leading whitespace is neutralised too`() {
        val checking = account()
        txn(checking, -100, memo = " =1+1")
        txn(checking, -200, memo = "\t=cmd")
        txn(checking, -300, memo = "  @SUM(A1)")
        txn(checking, -400, memo = "  plain")
        val rows = csvRows()
        assertTrue(rows.any { it.contains(",-1.00,' =1+1,") }, rows.joinToString("\n"))
        assertTrue(rows.any { it.contains(",-2.00,\"'\t=cmd\",") }, rows.joinToString("\n"))
        assertTrue(rows.any { it.contains(",-3.00,'  @SUM(A1),") }, rows.joinToString("\n"))
        assertTrue(rows.any { it.contains(",-4.00,  plain,") }, rows.joinToString("\n"))
    }

    @Test
    fun `semicolons and tabs are quoted, since some locales use them as the separator`() {
        val checking = account()
        txn(checking, -100, memo = "a;b")
        txn(checking, -200, memo = "a\tb")
        val rows = csvRows()
        assertTrue(rows.any { it.contains(",-1.00,\"a;b\",") }, rows.joinToString("\n"))
        assertTrue(rows.any { it.contains(",-2.00,\"a\tb\",") }, rows.joinToString("\n"))
    }

    @Test
    fun `a carriage return inside a field is quoted`() {
        txn(account(), -100, memo = "a\rb")
        assertTrue(csv().first.contains(",\"a\rb\","), csv().first)
    }

    @Test
    fun `a split transaction exports each split line with its category`() {
        val checking = account()
        val groceries = category("Groceries")
        val household = category("Household")
        val id = txn(checking, -10_000, memo = "Costco")
        transaction(database) {
            SplitItems.insert { it[transactionId] = id.toInt(); it[categoryId] = groceries.toInt(); it[amount] = -6_000 }
            SplitItems.insert { it[transactionId] = id.toInt(); it[categoryId] = household.toInt(); it[amount] = -4_000 }
        }
        val rows = csvRows()
        assertEquals(2, rows.size, rows.joinToString("\n"))
        assertTrue(rows.any { it.contains("Groceries") && it.contains("-60.00") })
        assertTrue(rows.any { it.contains("Household") && it.contains("-40.00") })
        assertEquals(1, csv().second, "the count is of transactions, not split lines")
    }

    @Test
    fun `a split line keeps its own memo and falls back to the transaction memo`() {
        val id = txn(account(), -10_000, memo = "Costco")
        val groceries = category("Groceries")
        transaction(database) {
            SplitItems.insert { it[transactionId] = id.toInt(); it[categoryId] = groceries.toInt(); it[amount] = -6_000; it[memo] = "food" }
            SplitItems.insert { it[transactionId] = id.toInt(); it[categoryId] = null; it[amount] = -4_000 }
        }
        assertEquals(
            listOf("2026-03-15,Checking,,Groceries,-60.00,food,N,N,", "2026-03-15,Checking,,,-40.00,Costco,N,N,"),
            csvRows()
        )
    }

    @Test
    fun `a transfer names the other account in the Transfer column`() {
        val checking = account("Checking")
        val savings = account("Savings", AccountType.SAVINGS)
        runBlocking { transactions.createTransfer(checking, savings, 2_500, march15, null, "Checking", "Savings") }

        val rows = csvRows()
        assertEquals(2, rows.size, rows.joinToString("\n"))
        assertTrue(rows.any { it.startsWith("2026-03-15,Checking,") && it.contains(",-25.00,") && it.endsWith(",Savings") }, rows.joinToString("\n"))
        assertTrue(rows.any { it.startsWith("2026-03-15,Savings,") && it.contains(",25.00,") && it.endsWith(",Checking") }, rows.joinToString("\n"))
    }

    @Test
    fun `an OFX transfer is typed XFER`() {
        val checking = account("Checking")
        val savings = account("Savings", AccountType.SAVINGS)
        runBlocking { transactions.createTransfer(checking, savings, 2_500, march15, null, "Checking", "Savings") }
        txn(checking, -100)
        val content = ofx().first
        assertEquals(2, Regex("<TRNTYPE>XFER</TRNTYPE>").findAll(content).count(), content)
        assertEquals(1, Regex("<TRNTYPE>DEBIT</TRNTYPE>").findAll(content).count(), content)
    }

    // --- accounts, categories, budgets ---

    @Test
    fun `the accounts export lists type, institution, currency and whether each is open`() {
        account("Checking", AccountType.CHECKING, institution = "First, National")
        account("Old Card", AccountType.CREDIT_CARD, institution = null, active = false)

        val (content, count) = export.exportAccounts()
        assertEquals(2, count)
        assertEquals(
            "Name,Type,Institution,Currency,Active\n" +
                "Checking,CHECKING,\"First, National\",USD,Y\n" +
                "Old Card,CREDIT_CARD,,USD,N\n",
            content
        )
    }

    @Test
    fun `the categories export lists each category with its type`() {
        runBlocking {
            categories.insertCategory(TestDataFactory.createTestCategory(name = "Salary", type = CategoryType.INCOME, icon = "work", color = "#00FF00"))
        }
        category("Dining, Out")
        val (content, count) = export.exportCategories()
        assertEquals(2, count)
        assertEquals("Name,Type,Icon,Color\nSalary,INCOME,work,#00FF00\n\"Dining, Out\",EXPENSE,,\n", content)
    }

    @Test
    fun `budgets export in calendar order with amounts in dollars`() {
        val groceries = category("Groceries")
        val rent = category("Rent")
        val budgets = BudgetRepositoryImpl(database, dispatcher)
        runBlocking {
            budgets.insertOrUpdateBudget(Budget(categoryId = rent, amount = 250_000, year = 2026, month = 2))
            budgets.insertOrUpdateBudget(Budget(categoryId = groceries, amount = 60_050, year = 2026, month = 1))
            budgets.insertOrUpdateBudget(Budget(categoryId = groceries, amount = 5, year = 2025, month = 12))
        }
        val (content, count) = export.exportBudgets()
        assertEquals(3, count)
        assertEquals(
            "Category,Amount,Year,Month,Period\n" +
                "Groceries,0.05,2025,12,Monthly\n" +
                "Groceries,600.50,2026,1,Monthly\n" +
                "Rent,2500.00,2026,2,Monthly\n",
            content
        )
    }

    // TODO 4.6
    @Test
    fun `annual budgets export after the monthly ones with a blank month`() {
        val groceries = category("Groceries")
        val gifts = category("Gifts, Cards")
        val budgets = BudgetRepositoryImpl(database, dispatcher)
        runBlocking {
            budgets.insertOrUpdateBudget(Budget(categoryId = groceries, amount = 60_050, year = 2026, month = 1))
            budgets.insertOrUpdateAnnualBudget(com.financeapp.domain.model.AnnualBudget(categoryId = gifts, year = 2026, amount = 1_200_01))
            budgets.insertOrUpdateAnnualBudget(com.financeapp.domain.model.AnnualBudget(categoryId = gifts, year = 2025, amount = 5))
        }
        val (content, count) = export.exportBudgets()
        assertEquals(3, count)
        assertEquals(
            "Category,Amount,Year,Month,Period\n" +
                "Groceries,600.50,2026,1,Monthly\n" +
                "\"Gifts, Cards\",0.05,2025,,Annual\n" +
                "\"Gifts, Cards\",1200.01,2026,,Annual\n",
            content
        )
    }

    // --- OFX ---

    @Test
    fun `an OFX statement line has the type, date, amount, id, name and memo`() {
        val checking = account()
        val id = txn(checking, -123_456_789, memo = "Tom & Jerry's", payeeId = payee("A&B <Shop>"))

        val (content, count) = ofx()
        assertEquals(1, count)
        assertTrue(content.contains(
            "<STMTTRN>\n<TRNTYPE>DEBIT</TRNTYPE>\n<DTPOSTED>20260315</DTPOSTED>\n<TRNAMT>-1234567.89</TRNAMT>\n" +
                "<FITID>LOCAL-$id</FITID>\n<NAME>A&amp;B &lt;Shop&gt;</NAME>\n<MEMO>Tom &amp; Jerry&apos;s</MEMO>\n</STMTTRN>"
        ), content)
    }

    @Test
    fun `deposits and zero amounts are credits, and a missing payee is Unknown`() {
        val checking = account()
        txn(checking, 0)
        txn(checking, 1)
        val content = ofx().first
        assertEquals(2, Regex("<TRNTYPE>CREDIT</TRNTYPE>").findAll(content).count())
        assertTrue(content.contains("<TRNAMT>0.01</TRNAMT>"))
        assertTrue(content.contains("<NAME>Unknown</NAME>"))
        assertFalse(content.contains("<MEMO>"), "no MEMO element when there is no memo")
    }

    @Test
    fun `savings and investment cash map to their OFX account types`() {
        val savings = account("Savings", AccountType.SAVINGS)
        val brokerage = account("Brokerage", AccountType.INVESTMENT)
        txn(savings, 100)
        txn(brokerage, 200)
        val content = ofx().first
        assertTrue(content.contains("<ACCTID>$savings</ACCTID>\n<ACCTTYPE>SAVINGS</ACCTTYPE>"), content)
        assertTrue(content.contains("<ACCTID>$brokerage</ACCTID>\n<ACCTTYPE>MONEYMRKT</ACCTTYPE>"), content)
    }

    @Test
    fun `a loan exports as a credit line, the OFX 1-02 bank type for money owed`() {
        // OFX 1.02 has no loan statement (LOANMSGSRSV1 arrived in OFX 2.1), so a loan goes in a bank
        // statement as CREDITLINE, never CHECKING (TODO 2.9).
        val loan = account("Mortgage", AccountType.LOAN)
        txn(loan, 19_910)
        val content = ofx().first
        assertTrue(content.contains("<ACCTID>$loan</ACCTID>\n<ACCTTYPE>CREDITLINE</ACCTTYPE>"), content)
        assertFalse(content.contains("<ACCTTYPE>CHECKING</ACCTTYPE>"), content)
        assertFalse(content.contains("LOANMSGSRSV1"), "no OFX 2.x loan message set in a 1.02 file")
    }

    @Test
    fun `bank and card accounts go in separate message sets and empty accounts are skipped`() {
        val checking = account("Checking")
        val card = account("Visa", AccountType.CREDIT_CARD)
        account("Unused")
        txn(checking, -100)
        txn(card, -200)

        val content = ofx().first
        assertEquals(1, Regex("<STMTTRNRS>").findAll(content).count(), "only accounts with transactions get a statement")
        assertEquals(1, Regex("<CCSTMTTRNRS>").findAll(content).count())
        assertTrue(content.indexOf("<BANKMSGSRSV1>") < content.indexOf("<CREDITCARDMSGSRSV1>"))
        assertTrue(content.trimEnd().endsWith("</OFX>"))
    }

    @Test
    fun `the OFX export honours the cleared and reconciled filters`() {
        val checking = account()
        txn(checking, -100, cleared = true, reconciled = true)
        txn(checking, -200, cleared = true)
        txn(checking, -300)

        assertEquals(2, ofx(ExportOptions(format = ExportFormat.OFX, includeReconciled = false)).second)
        assertEquals(1, ofx(ExportOptions(format = ExportFormat.OFX, includeCleared = false)).second)
    }

    @Test
    fun `an OFX export with no transactions has no statements`() {
        account()
        val (content, count) = ofx()
        assertEquals(0, count)
        assertFalse(content.contains("<BANKMSGSRSV1>"))
        assertFalse(content.contains("<CREDITCARDMSGSRSV1>"))
    }

    @Test
    fun `the OFX export includes the sign-on response that OFX 1-02 requires`() {
        txn(account(), -100)
        assertTrue(ofx().first.contains("<SIGNONMSGSRSV1>"))
    }

    @Test
    fun `the OFX header declares the UTF-8 the file is written in`() {
        txn(account(), -100)
        val content = ofx().first
        assertTrue(content.contains("ENCODING:UTF-8"), content.take(200))
        assertFalse(content.contains("CHARSET:1252"))
    }

    @Test
    fun `each OFX statement response carries the transaction id and status OFX 1-02 requires`() {
        txn(account(), -100)
        val content = ofx().first
        val stmt = content.substringAfter("<STMTTRNRS>")
        assertTrue(stmt.trimStart().startsWith("<TRNUID>"), stmt.take(120))
        assertTrue(stmt.substringBefore("<STMTRS>").contains("<CODE>0</CODE>"))
    }

    @Test
    fun `each OFX statement has its date range and ledger balance`() {
        val checking = account()
        val card = account("Visa", AccountType.CREDIT_CARD)
        txn(checking, 1_000_00, date = LocalDate(2026, 1, 5), cleared = true)
        txn(checking, -250_50, date = LocalDate(2026, 2, 7))
        txn(card, -20_00)

        val content = ofx(ExportOptions(format = ExportFormat.OFX, includeCleared = false)).first
        val today = kotlin.time.Clock.System.now().toString().take(10).replace("-", "")

        // The balance is the account's, even when some rows are left out of the file.
        assertTrue(content.contains("<BANKTRANLIST>\n<DTSTART>20260207</DTSTART>\n<DTEND>20260207</DTEND>\n<STMTTRN>"), content)
        assertTrue(content.contains("</BANKTRANLIST>\n<LEDGERBAL>\n<BALAMT>749.50</BALAMT>\n<DTASOF>$today</DTASOF>\n</LEDGERBAL>\n</STMTRS>"), content)
        assertTrue(content.contains("</BANKTRANLIST>\n<LEDGERBAL>\n<BALAMT>-20.00</BALAMT>\n<DTASOF>$today</DTASOF>\n</LEDGERBAL>\n</CCSTMTRS>"), content)
    }

    @Test
    fun `subcategories are exported with their parents`() {
        val auto = category("Auto")
        val insurance = runBlocking {
            categories.insertCategory(TestDataFactory.createTestCategory(name = "Insurance", type = CategoryType.EXPENSE, parentId = auto))
        }
        txn(account("Checking"), -100, categoryId = insurance)
        runBlocking {
            BudgetRepositoryImpl(database, dispatcher).insertOrUpdateBudget(Budget(categoryId = insurance, amount = 5, year = 2026, month = 1))
        }

        assertEquals(listOf("2026-03-15,Checking,,Auto > Insurance,-1.00,,N,N,"), csvRows())
        assertTrue(export.exportCategories().first.contains("\nAuto > Insurance,EXPENSE,"))
        assertTrue(export.exportBudgets().first.contains("\nAuto > Insurance,0.05,2026,1,Monthly"))
    }

    @Test
    fun `a row without a payee is named by the bank's text, else its memo`() {
        val checking = account()
        runBlocking {
            transactions.insertTransaction(
                TestDataFactory.createTestTransaction(accountId = checking, amount = -1, importedName = "CHECK 101", memo = "rent")
            )
        }
        txn(checking, -2, memo = "to the plumber")
        val content = ofx().first
        assertTrue(content.contains("<NAME>CHECK 101</NAME>"), content)
        assertTrue(content.contains("<NAME>to the plumber</NAME>"), content)
    }

    @Test
    fun `an OFX name is cut to the 32 characters the format allows, keeping the full name in an empty memo`() {
        val long = "R&D Consulting Partners of Greater Springfield"
        val checking = account()
        runBlocking {
            for ((amount, memo) in listOf(-1L to null, -2L to "invoice 7")) transactions.insertTransaction(
                TestDataFactory.createTestTransaction(accountId = checking, amount = amount, importedName = long, memo = memo)
            )
        }
        val content = ofx().first
        assertEquals(2, Regex("<NAME>R&amp;D Consulting Partners of Great</NAME>").findAll(content).count(), content)
        assertTrue(content.contains("<MEMO>R&amp;D Consulting Partners of Greater Springfield</MEMO>"), content)
        assertTrue(content.contains("<MEMO>invoice 7</MEMO>"), content)
    }
}
