package com.financeapp.data.fileimport

import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeMapping
import com.financeapp.domain.model.Tag
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.repository.SubscriptionRepository
import com.financeapp.domain.service.SubscriptionScanService
import com.financeapp.data.repository.PreferencesRepositoryImpl
import com.financeapp.test.ImportTestStack
import com.financeapp.test.InMemoryPreferencesStore
import com.financeapp.test.TestDataFactory
import com.financeapp.test.aliasNames
import com.financeapp.test.createTestDatabase
import com.financeapp.test.payeeNames
import com.financeapp.test.storedTransactions
import com.financeapp.test.tagIdsOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.BeforeTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** ImportRepository against a real in-memory H2 database: every import path and its DB effects. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportRepositoryIntegrationTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var stack: ImportTestStack
    private val repo get() = stack.importRepository

    @BeforeTest
    fun setup() {
        stack = ImportTestStack(createTestDatabase(), dispatcher)
    }

    private suspend fun account(name: String = "Checking") =
        stack.accountRepository.insertAccount(TestDataFactory.createTestAccount(name = name))

    private fun txn(fitId: String, name: String, amount: Long, date: LocalDate = LocalDate(2024, 1, 15)) =
        ImportedTransaction(fitId, date, amount, name, memo = null, checkNumber = null, type = TransactionType.DEBIT)

    private fun ofx(vararg trns: String) = ofxIn("USD", *trns)

    private fun ofxIn(currency: String, vararg trns: String) = """
        <OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>$currency
        <BANKACCTFROM><BANKID>1<ACCTID>999<ACCTTYPE>CHECKING</BANKACCTFROM>
        <BANKTRANLIST>${trns.joinToString("")}</BANKTRANLIST></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>
    """.trimIndent()

    private fun trn(fitId: String, amount: String, name: String, date: String = "20240115") =
        "<STMTTRN><TRNTYPE>DEBIT<DTPOSTED>$date<TRNAMT>$amount<FITID>$fitId<NAME>$name</STMTTRN>"

    // --- direct (legacy / bank-sync) OFX path ---

    @Test
    fun `a QIF brokerage export imported directly is applied as trades, and again as duplicates`() = runTest {
        val acct = account("Brokerage")
        val qif = "!Type:Invst\nD01/05'24\nNBuy\nYAAPL\nQ10\nT1,501.00\n^\nD01/06'24\nNGrant\nYAAPL\nQ5\n^\n"

        val first = repo.importQifFile(qif, acct).getOrThrow()
        val second = repo.importQifFile(qif, acct).getOrThrow()

        assertEquals(1, first.imported)
        assertEquals(1, first.errors) // the unsupported Grant
        assertEquals(2, first.totalInFile)
        assertEquals(0, second.imported)
        assertEquals(1, second.duplicates)
        val holding = stack.investmentRepository.getHoldingsByAccount(acct).first().single()
        assertEquals(10.0, holding.shares)
        assertEquals(1501_00L, holding.costBasis)
    }

    @Test
    fun `a brokerage statement fetched by bank sync in another currency is refused`() = runTest {
        val acct = account("Brokerage") // USD
        val file = com.financeapp.test.InvestmentOfxSamples.statement(
            com.financeapp.test.InvestmentOfxSamples.buy("B1", "20240105", com.financeapp.test.InvestmentOfxSamples.AAPL, "1", "1.00", "-1.00")
        ).replace("<CURDEF>USD", "<CURDEF>EUR")

        assertIs<ImportError.CurrencyMismatch>(repo.importOfxFileUnattended(file, acct).exceptionOrNull())
        assertEquals(emptyList(), stack.investmentRepository.getHoldingsByAccount(acct).first())
    }

    @Test
    fun `an OFX statement in another currency than the account is refused and stores nothing`() = runTest {
        val acct = account() // USD
        val file = ofxIn("EUR", trn("F1", "-10.00", "CAFE"))

        val direct = repo.importOfxFile(file, acct).exceptionOrNull()
        val unattended = repo.importOfxFileUnattended(file, acct).exceptionOrNull()

        assertIs<ImportError.CurrencyMismatch>(direct)
        assertIs<ImportError.CurrencyMismatch>(unattended)
        assertTrue(direct.message.contains("EUR") && direct.message.contains("USD"), direct.message)
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    @Test
    fun `the OFX preview carries the statement currency`() = runTest {
        assertEquals("EUR", repo.previewOfxFile(ofxIn("EUR", trn("F1", "-10.00", "CAFE"))).getOrThrow().currency)
    }

    @Test
    fun `importing an OFX file stores each row with exact cents and its bank fitId`() = runTest {
        val acct = account()
        val summary = repo.importOfxFile(ofx(trn("F1", "-1234567.89", "BIG PURCHASE"), trn("F2", "0.01", "INTEREST")), acct).getOrThrow()

        assertEquals(ImportSummary(totalInFile = 2, imported = 2, duplicates = 0, errors = 0), summary)
        val rows = stack.database.storedTransactions()
        assertEquals(listOf(-123_456_789L, 1L), rows.map { it.amount })
        assertEquals(listOf("F1", "F2"), rows.map { it.importId })
        assertEquals(listOf("BIG PURCHASE", "INTEREST"), rows.map { it.payeeName })
        assertTrue(rows.all { it.accountId == acct })
    }

    @Test
    fun `re-importing the same OFX file only reports duplicates`() = runTest {
        val acct = account()
        val file = ofx(trn("F1", "-10.00", "A"), trn("F2", "-20.00", "B"))
        repo.importOfxFile(file, acct).getOrThrow()

        val second = repo.importOfxFile(file, acct).getOrThrow()

        assertEquals(ImportSummary(totalInFile = 2, imported = 0, duplicates = 2, errors = 0), second)
        assertEquals(2, stack.database.storedTransactions().size)
    }

    @Test
    fun `the same fitId in a different account is not a duplicate`() = runTest {
        val checking = account("Checking")
        val savings = account("Savings")
        repo.importOfxFile(ofx(trn("F1", "-10.00", "A")), checking).getOrThrow()

        val summary = repo.importOfxFile(ofx(trn("F1", "-10.00", "A")), savings).getOrThrow()

        assertEquals(1, summary.imported)
        assertEquals(listOf(checking, savings), stack.database.storedTransactions().map { it.accountId })
    }

    @Test
    fun `an overlapping OFX file imports only the new rows and counts unreadable ones as errors`() = runTest {
        val acct = account()
        repo.importOfxFile(ofx(trn("F1", "-10.00", "A")), acct).getOrThrow()

        val summary = repo.importOfxFile(
            ofx(trn("F1", "-10.00", "A"), trn("F2", "-20.00", "B"), trn("F3", "oops", "C")), acct
        ).getOrThrow()

        assertEquals(ImportSummary(totalInFile = 3, imported = 1, duplicates = 1, errors = 1), summary)
    }

    @Test
    fun `a malformed OFX file fails and writes nothing`() = runTest {
        val acct = account()
        val result = repo.importOfxFile("garbage", acct)

        assertIs<ImportError.ParseError>(result.exceptionOrNull())
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    @Test
    fun `direct import reuses an existing payee whatever its capitalisation`() = runTest {
        val acct = account()
        stack.payeeRepository.insertPayee(Payee(name = "Costco"))

        repo.importOfxFile(ofx(trn("F1", "-80.00", "COSTCO")), acct).getOrThrow()

        assertEquals(listOf("Costco"), stack.database.payeeNames())
        assertEquals("Costco", stack.database.storedTransactions().single().payeeName)
    }

    @Test
    fun `a direct import of a file with only unreadable rows reports them as errors`() = runTest {
        val acct = account()
        val summary = repo.importCsvFile("Date,Amount,Desc\nnot-a-date,1.00,A\n", acct, TestCsvConfigs.GENERIC).getOrThrow()
        assertEquals(ImportSummary(totalInFile = 1, imported = 0, duplicates = 0, errors = 1), summary)
    }

    @Test
    fun `previewing an OFX file reads it without writing anything`() = runTest {
        account()
        val preview = repo.previewOfxFile(ofx(trn("F1", "-5.00", "A"), trn("F2", "bad", "B"))).getOrThrow()

        assertEquals(listOf(-500L), preview.transactions.map { it.amount })
        assertEquals(1, preview.skippedRows)
        assertEquals(emptyList(), stack.database.storedTransactions())
    }

    @Test
    fun `previewing a CSV file applies the chosen column mapping`() = runTest {
        val cfg = CsvImportConfig(headerRows = 0, dateColumn = 2, amountColumn = 0, descriptionColumn = 1, dateFormat = DateFormat.YYYY_MM_DD)
        val preview = repo.previewCsvFile("-12.30,Lunch,2024-05-31\n", cfg).getOrThrow()

        val t = preview.transactions.single()
        assertEquals(LocalDate(2024, 5, 31), t.date)
        assertEquals(-1230L, t.amount)
        assertEquals("Lunch", t.name)
    }

    @Test
    fun `importPreviewedTransactions stores the previewed rows`() = runTest {
        val acct = account()
        val summary = repo.importPreviewedTransactions(listOf(txn("P1", "Shop", -999)), acct).getOrThrow()

        assertEquals(1, summary.imported)
        assertEquals(listOf(-999L), stack.database.storedTransactions().map { it.amount })
    }

    // --- importWithMappings ---

    @Test
    fun `an empty mapped import writes nothing and reports zeros`() = runTest {
        val acct = account()
        assertEquals(ImportSummary(0, 0, 0, 0), repo.importWithMappings(emptyList(), acct, emptyMap()).getOrThrow())
    }

    @Test
    fun `a mapped import of rows that all exist already only reports duplicates`() = runTest {
        val acct = account()
        val rows = listOf(txn("M1", "Shop", -100))
        repo.importWithMappings(rows, acct, emptyMap()).getOrThrow()

        val second = repo.importWithMappings(rows, acct, emptyMap()).getOrThrow()

        assertEquals(ImportSummary(totalInFile = 1, imported = 0, duplicates = 1, errors = 0), second)
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `a name mapped to an existing payee is stored against that payee with its category`() = runTest {
        val acct = account()
        val groceries = stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))
        val kroger = stack.payeeRepository.insertPayee(Payee(name = "Kroger"))

        repo.importWithMappings(
            listOf(txn("M1", "KROGER #555", -4_321)), acct,
            mapOf("KROGER #555" to PayeeMapping("KROGER #555", resolvedPayeeId = kroger, createNew = false,
                categoryId = groceries, applyCategory = true, rememberMapping = false))
        ).getOrThrow()

        val row = stack.database.storedTransactions().single()
        assertEquals("Kroger", row.payeeName)
        assertEquals(groceries, row.categoryId)
        assertEquals("KROGER #555", row.importedName)
        assertEquals(listOf("Kroger"), stack.database.payeeNames())
        assertEquals(emptyList(), stack.database.aliasNames())
    }

    @Test
    fun `a category the user chose not to apply is not stored`() = runTest {
        val acct = account()
        val dining = stack.categoryRepository.insertCategory(Category(name = "Dining", type = CategoryType.EXPENSE))

        repo.importWithMappings(
            listOf(txn("M1", "CAFE", -500)), acct,
            mapOf("CAFE" to PayeeMapping("CAFE", null, createNew = true, newPayeeName = "Cafe",
                categoryId = dining, applyCategory = false, rememberMapping = true))
        ).getOrThrow()

        assertNull(stack.database.storedTransactions().single().categoryId)
    }

    @Test
    fun `a remembered mapping is reused by the next import of the same name`() = runTest {
        val acct = account()
        repo.importWithMappings(
            listOf(txn("M1", "SQ *BLUE BOTTLE", -650)), acct,
            mapOf("SQ *BLUE BOTTLE" to PayeeMapping("SQ *BLUE BOTTLE", null, createNew = true, newPayeeName = "Blue Bottle",
                rememberMapping = true))
        ).getOrThrow()

        val analysis = repo.analyzeImportPayees(listOf(txn("M2", "SQ *BLUE BOTTLE", -700))).getOrThrow()

        val payeeId = analysis.autoResolved.getValue("SQ *BLUE BOTTLE").payeeId
        assertEquals("Blue Bottle", stack.payeeRepository.getPayeeById(payeeId)?.name)
        assertTrue(analysis.needsReview.isEmpty())
    }

    @Test
    fun `two imported names mapped to the same new payee create it once`() = runTest {
        val acct = account()
        repo.importWithMappings(
            listOf(txn("M1", "AMZN MKTP US", -100), txn("M2", "AMAZON.COM", -200)), acct,
            mapOf(
                "AMZN MKTP US" to PayeeMapping("AMZN MKTP US", null, createNew = true, newPayeeName = "Amazon", rememberMapping = false),
                "AMAZON.COM" to PayeeMapping("AMAZON.COM", null, createNew = true, newPayeeName = "amazon", rememberMapping = false)
            )
        ).getOrThrow()

        assertEquals(listOf("Amazon"), stack.database.payeeNames())
        assertEquals(listOf("Amazon", "Amazon"), stack.database.storedTransactions().map { it.payeeName })
    }

    @Test
    fun `creating a payee whose name already exists links to the existing payee`() = runTest {
        val acct = account()
        stack.payeeRepository.insertPayee(Payee(name = "Target"))

        repo.importWithMappings(
            listOf(txn("M1", "TARGET T-1234", -2500)), acct,
            mapOf("TARGET T-1234" to PayeeMapping("TARGET T-1234", null, createNew = true, newPayeeName = "TARGET", rememberMapping = false))
        ).getOrThrow()

        assertEquals(listOf("Target"), stack.database.payeeNames())
        assertEquals("Target", stack.database.storedTransactions().single().payeeName)
    }

    @Test
    fun `a name with no mapping is imported without a payee`() = runTest {
        val acct = account()
        repo.importWithMappings(listOf(txn("M1", "MYSTERY", -1)), acct, emptyMap()).getOrThrow()

        val row = stack.database.storedTransactions().single()
        assertNull(row.payeeName)
        assertEquals("MYSTERY", row.importedName)
        assertEquals(emptyList(), stack.database.payeeNames())
    }

    @Test
    fun `tags chosen for a payee are applied once to each of its transactions`() = runTest {
        val acct = account()
        val travel = stack.tagRepository.insertTag(Tag(name = "Travel", color = null))
        val work = stack.tagRepository.insertTag(Tag(name = "Work", color = null))

        repo.importWithMappings(
            listOf(txn("M1", "DELTA", -30_000), txn("M2", "DELTA", -45_000, LocalDate(2024, 1, 16))), acct,
            mapOf("DELTA" to PayeeMapping("DELTA", null, createNew = true, newPayeeName = "Delta",
                tagIds = listOf(travel, work, travel), rememberMapping = false))
        ).getOrThrow()

        val ids = stack.database.storedTransactions().map { it.id }
        assertEquals(listOf(travel, work).sorted(), stack.database.tagIdsOf(ids[0]))
        assertEquals(listOf(travel, work).sorted(), stack.database.tagIdsOf(ids[1]))
    }

    @Test
    fun `remembering a name that already has an alias keeps the original alias`() = runTest {
        val acct = account()
        val first = stack.payeeRepository.insertPayee(Payee(name = "First"))
        val second = stack.payeeRepository.insertPayee(Payee(name = "Second"))
        repo.importWithMappings(listOf(txn("M1", "SHOP", -1)), acct,
            mapOf("SHOP" to PayeeMapping("SHOP", first, createNew = false, rememberMapping = true))).getOrThrow()

        repo.importWithMappings(listOf(txn("M2", "SHOP", -2)), acct,
            mapOf("SHOP" to PayeeMapping("SHOP", second, createNew = false, rememberMapping = true))).getOrThrow()

        assertEquals(listOf("shop"), stack.database.aliasNames())
        assertEquals(first, stack.payeeMatchingRepository.getAliasByName("SHOP")?.canonicalPayeeId)
    }

    @Test
    fun `analysis gives each payee name the most common SIC across its rows`() = runTest {
        val rows = listOf(
            txn("A1", "DINER", -1).copy(sic = "5812"),
            txn("A2", "DINER", -2).copy(sic = "5814"),
            txn("A3", "DINER", -3).copy(sic = "5812"),
            txn("A4", "DINER", -4).copy(sic = " ")
        )
        val review = repo.analyzeImportPayees(rows).getOrThrow().needsReview.single()

        assertEquals("5812", review.sic)
    }

    @Ignore // BUG NEW: analyzeImportPayees passes distinct names, so the review always says "1 transaction"
    @Test
    fun `the review entry counts every row with that payee name`() = runTest {
        val rows = listOf(txn("A1", "NETFLIX", -1599), txn("A2", "NETFLIX", -1599, LocalDate(2024, 2, 15)),
            txn("A3", "NETFLIX", -1599, LocalDate(2024, 3, 15)))

        val review = repo.analyzeImportPayees(rows).getOrThrow().needsReview.single()

        assertEquals(3, review.transactionCount)
    }

    // --- known bugs ---

    @Ignore // BUG TODO 0.3: a bank row matching an already schedule-posted entry is imported again
    @Test
    fun `a bank row for a payment already posted from its schedule is not imported twice`() = runTest {
        val acct = account()
        val landlord = stack.payeeRepository.insertPayee(Payee(name = "Landlord"))
        val now = Instant.fromEpochMilliseconds(1_704_067_200_000)
        stack.transactionRepository.insertTransaction(Transaction(
            accountId = acct, date = LocalDate(2024, 1, 1), amount = -200_000, payeeId = landlord,
            importId = "SCHEDULED_1_1704067200000", createdAt = now, updatedAt = now
        ))

        repo.importWithMappings(
            listOf(txn("BANK-RENT", "LANDLORD", -200_000, LocalDate(2024, 1, 5))), acct,
            mapOf("LANDLORD" to PayeeMapping("LANDLORD", landlord, createNew = false, rememberMapping = false))
        ).getOrThrow()

        assertEquals(listOf(-200_000L), stack.database.storedTransactions().map { it.amount })
    }

    @Test
    fun `a QIF transaction's category is applied on import`() = runTest {
        val acct = account()
        val groceries = stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))

        repo.importQifFile("!Type:Bank\nD01/15/2024\nT-42.00\nPKroger\nLGroceries\n^\n", acct).getOrThrow()

        assertEquals(groceries, stack.database.storedTransactions().single().categoryId)
    }

    @Test
    fun `a QIF parent-child category is applied by its full path`() = runTest {
        val acct = account()
        val household = stack.categoryRepository.insertCategory(Category(name = "Household", type = CategoryType.EXPENSE))
        val cleaning = stack.categoryRepository.insertCategory(Category(name = "Cleaning", parentId = household, type = CategoryType.EXPENSE))
        stack.categoryRepository.insertCategory(Category(name = "Cleaning", type = CategoryType.EXPENSE)) // same leaf elsewhere

        repo.importQifFile("!Type:Bank\nD01/15/2024\nT-9.00\nPStore\nLHousehold:Cleaning/Home\n^\n", acct).getOrThrow()

        assertEquals(cleaning, stack.database.storedTransactions().single().categoryId)
    }

    @Test
    fun `a lone QIF split covering the whole amount categorizes the transaction`() = runTest {
        val acct = account()
        val groceries = stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))

        repo.importQifFile("!Type:Bank\nD01/15/2024\nT-42.00\nPKroger\nSGroceries\n$-42.00\n^\n", acct).getOrThrow()

        assertEquals(groceries, stack.database.storedTransactions().single().categoryId)
    }

    @Test
    fun `unknown and transfer QIF categories stay uncategorized`() = runTest {
        val acct = account()
        stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))

        repo.importQifFile(
            "!Type:Bank\nD01/15/2024\nT-1.00\nPA\nLNo Such Category\n^\nD01/16/2024\nT-2.00\nPB\nL[Savings]\n^\n", acct
        ).getOrThrow()

        assertEquals(listOf<Long?>(null, null), stack.database.storedTransactions().map { it.categoryId })
    }

    @Test
    fun `a QIF category is applied through payee review too, ahead of the payee's default`() = runTest {
        val acct = account()
        val groceries = stack.categoryRepository.insertCategory(Category(name = "Groceries", type = CategoryType.EXPENSE))
        val dining = stack.categoryRepository.insertCategory(Category(name = "Dining", type = CategoryType.EXPENSE))
        val rows = QifParser().parse(
            "!Type:Bank\nD01/15/2024\nT-42.00\nPKroger\nLGroceries\n^\nD01/16/2024\nT-8.00\nPKroger\n^\n"
        ).getOrThrow()

        repo.importWithMappings(rows, acct, mapOf("Kroger" to PayeeMapping("Kroger", null, createNew = true,
            newPayeeName = "Kroger", categoryId = dining, rememberMapping = false))).getOrThrow()

        assertEquals(listOf<Long?>(groceries, dining), stack.database.storedTransactions().map { it.categoryId })
    }

    @Test
    fun `the database refuses a second row with the same import id in the same account`() = runTest {
        val acct = account()
        repo.importOfxFile(ofx(trn("F1", "-10.00", "A")), acct).getOrThrow()
        val now = Instant.fromEpochMilliseconds(1_704_067_200_000)

        val second = runCatching {
            stack.transactionRepository.insertTransaction(Transaction(
                accountId = acct, date = LocalDate(2024, 1, 15), amount = -1000, importId = "F1",
                createdAt = now, updatedAt = now
            ))
        }

        assertTrue(second.isFailure, "duplicate import id was accepted")
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `a fitId repeated inside one file is imported once and counted as a duplicate`() = runTest {
        val acct = account()

        val summary = repo.importOfxFile(ofx(trn("F1", "-10.00", "A"), trn("F1", "-10.00", "A")), acct).getOrThrow()

        assertEquals(ImportSummary(totalInFile = 2, imported = 1, duplicates = 1, errors = 0), summary)
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `a fitId repeated inside a reviewed import is imported once`() = runTest {
        val acct = account()

        val summary = repo.importWithMappings(listOf(txn("M1", "SHOP", -100), txn("M1", "SHOP", -100)), acct, emptyMap()).getOrThrow()

        assertEquals(1, summary.imported)
        assertEquals(1, summary.duplicates)
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `an import that loses a race to an identical import reports duplicates instead of failing`() = runTest {
        val acct = account()
        // A competing import commits the same rows after this import's duplicate pre-check ran.
        val racing = object : com.financeapp.domain.repository.TransactionRepository by stack.transactionRepository {
            var raced = false
            override suspend fun getExistingImportIds(accountId: Long, importIds: List<String>): Set<String> {
                val seen = stack.transactionRepository.getExistingImportIds(accountId, importIds)
                if (!raced) {
                    raced = true
                    stack.importRepository.importOfxFile(ofx(trn("F1", "-10.00", "A")), acct).getOrThrow()
                }
                return seen
            }
        }
        val importRepo = ImportRepository(
            racing, stack.payeeRepository, stack.accountRepository,
            stack.payeeMatchingRepository, stack.tagRepository, stack.database,
            SubscriptionScanService(stack.subscriptionRepository, PreferencesRepositoryImpl(InMemoryPreferencesStore())),
            ioDispatcher = dispatcher
        )

        val summary = importRepo.importOfxFile(ofx(trn("F1", "-10.00", "A")), acct).getOrThrow()

        assertEquals(0, summary.imported)
        assertEquals(1, summary.duplicates)
        assertEquals(1, stack.database.storedTransactions().size)
    }

    @Test
    fun `a subscription rescan failure after commit still reports the import as successful`() = runTest {
        val acct = account()
        val failingSubs = object : SubscriptionRepository by stack.subscriptionRepository {
            override suspend fun rescan() = throw IllegalStateException("rescan blew up")
        }
        val importRepo = ImportRepository(
            stack.transactionRepository, stack.payeeRepository, stack.accountRepository,
            stack.payeeMatchingRepository, stack.tagRepository, stack.database,
            SubscriptionScanService(failingSubs, PreferencesRepositoryImpl(InMemoryPreferencesStore())),
            ioDispatcher = dispatcher
        )

        val result = importRepo.importWithMappings(listOf(txn("M1", "SHOP", -100)), acct, emptyMap())

        assertEquals(1, stack.database.storedTransactions().size) // the rows were committed
        assertEquals(1, result.getOrNull()?.imported, "import reported as failed: ${result.exceptionOrNull()}")
    }

    // --- nothing is lost to long text, mixed files, blank ids or old readings ---

    @Test
    fun `a QIF account with bank and brokerage rows imports both`() = runTest {
        val acct = account("Brokerage")
        val file = "!Account\nNBroker\nTInvst\n^\n!Type:Bank\nD01/02/2024\nT500.00\nPDeposit\n^\nD13/45/2024\nT1.00\nPBad\n^\n" +
            "!Type:Invst\nD01/05/2024\nNBuy\nYAAPL\nQ1\nT150.00\n^\n"

        val first = repo.importQifFile(file, acct).getOrThrow()
        val again = repo.importQifFile(file, acct).getOrThrow()

        assertEquals(listOf(50_000L, -15_000L), stack.database.storedTransactions().map { it.amount })
        assertEquals(ImportSummary(totalInFile = 3, imported = 2, duplicates = 0, errors = 1), first)
        assertEquals(ImportSummary(totalInFile = 3, imported = 0, duplicates = 2, errors = 1), again)
    }

    @Test
    fun `a synced statement that also has a brokerage account says its rows were left out`() = runTest {
        val acct = account()
        val brokerage = com.financeapp.test.InvestmentOfxSamples.statement(
            com.financeapp.test.InvestmentOfxSamples.cash("C1", "20240102", "5000.00", "Deposit")
        )
        val invBlock = brokerage.substring(brokerage.indexOf("<OFX>") + 5)
        val file = ofx(trn("F1", "-5.00", "SHOP")).replace("</OFX>", invBlock)

        val summary = repo.importOfxFileUnattended(file, acct).getOrThrow()

        assertEquals(listOf(-500L), stack.database.storedTransactions().map { it.amount })
        assertEquals(1, summary.errors)
        assertTrue(summary.notApplied.single().contains("brokerage"), summary.notApplied.toString())
    }

    @Test
    fun `a long security name doesn't stop the import`() = runTest {
        val acct = account("Brokerage")
        val name = "Vanguard Total Stock Market Index"
        val file = "!Type:Invst\nD01/05/2024\nNBuy\nY$name\nQ10\nT150.00\n^\nD01/06/2024\nNSell\nY$name\nQ4\nT80.00\n^\n"

        val summary = repo.importQifFile(file, acct).getOrThrow()

        assertEquals(2, summary.imported)
        val holding = stack.investmentRepository.getHoldingsByAccount(acct).first().single()
        assertEquals(6.0, holding.shares)
        assertEquals(name, holding.name)
    }

    @Test
    fun `a very long description is kept, with its payee name cut to what fits`() = runTest {
        val acct = account()
        val note = "Dinner " + "x".repeat(270)
        val huge = "Huge " + "y".repeat(1100)

        val summary = repo.importPreviewedTransactions(
            listOf(txn("F1", note, -100), txn("F2", note, -200), txn("F3", huge, -300)), acct
        ).getOrThrow()

        assertEquals(3, summary.imported)
        val rows = stack.database.storedTransactions()
        assertEquals(listOf(note.take(255), note.take(255), huge.take(255)), rows.map { it.payeeName })
        assertEquals(note, rows.first().importedName)
        assertEquals(huge, rows.last().memo, "text that doesn't fit the imported name is kept in the memo")
        assertEquals(3, repo.importPreviewedTransactions(listOf(txn("F1", note, -100), txn("F2", note, -200), txn("F3", huge, -300)), acct).getOrThrow().duplicates)
    }

    @Test
    fun `a remembered mapping for a very long description is saved and found again`() = runTest {
        val acct = account()
        val note = "Dinner " + "x".repeat(270)
        val mapping = PayeeMapping(importedName = note, resolvedPayeeId = null, createNew = true, newPayeeName = "Venmo", rememberMapping = true)

        repo.importWithMappings(listOf(txn("F1", note, -100)), acct, mapOf(note to mapping)).getOrThrow()

        assertEquals(setOf(note), repo.analyzeImportPayees(listOf(txn("F2", note, -200))).getOrThrow().autoResolved.keys)
    }

    @Test
    fun `every row with an empty FITID imports, once`() = runTest {
        val acct = account()
        val file = ofx(trn("", "-1.00", "A"), trn("", "-2.00", "B"), trn("", "-2.00", "B"))

        assertEquals(3, repo.importOfxFile(file, acct).getOrThrow().imported)
        assertEquals(3, repo.importOfxFile(file, acct).getOrThrow().duplicates)
        assertEquals(3, stack.database.storedTransactions().size)
    }

    @Test
    fun `the one empty-FITID row an older version stored is still found as a duplicate`() = runTest {
        val acct = account()
        repo.importPreviewedTransactions(listOf(txn("", "A", -100)), acct).getOrThrow()

        val summary = repo.importOfxFile(ofx(trn("", "-1.00", "A"), trn("", "-2.00", "B")), acct).getOrThrow()

        assertEquals(1, summary.imported)
        assertEquals(1, summary.duplicates)
        assertEquals(listOf(-100L, -200L), stack.database.storedTransactions().map { it.amount })
    }

    @Test
    fun `rows stored when quotes and accents were misread are still found as duplicates`() = runTest {
        val acct = account()
        val config = CsvImportConfig(dateColumn = 0, amountColumn = 1, descriptionColumn = 2)
        // What older versions read: stray quotes dropped, and Windows-1252 accents as replacement marks.
        repo.importCsvFile("h\n01/02/2024,-1.00,A 5 pipe 3 long\n01/02/2024,-2.00,CAF\uFFFD\n", acct, config).getOrThrow()

        val summary = repo.importCsvFile("h\n01/02/2024,-1.00,A 5\" pipe 3\" long\n01/02/2024,-2.00,CAF\u00C9\n", acct, config).getOrThrow()

        assertEquals(2, summary.duplicates)
        assertEquals(0, summary.imported)
    }

    @Test
    fun `brokerage rows stored with misread accents are still found as duplicates`() = runTest {
        val acct = account("Brokerage")
        fun file(name: String) = "!Type:Invst\nD01/05/2024\nNBuyX\nY$name\nQ1\nT150.00\n^\n"
        repo.importQifFile(file("Soci\uFFFDt\uFFFD"), acct).getOrThrow()

        val again = repo.importQifFile(file("Soci\u00E9t\u00E9"), acct).getOrThrow()

        assertEquals(0, again.imported)
        assertEquals(2, again.duplicates)
    }

    // --- QIF check numbers and cleared marks ---

    @Test
    fun `a QIF row with a code or a check number keeps its payee and category`() = runTest {
        val acct = account()
        val utilities = stack.categoryRepository.insertCategory(Category(name = "Utilities", type = CategoryType.EXPENSE))
        repo.importQifFile(
            "!Type:Bank\nD01/15/2024\nT-9.00\nNEFT\nPElectric Co\nLUtilities\n^\nD01/16/2024\nT-8.00\nN1001\nPLandlord\n^\n", acct
        ).getOrThrow()

        val rows = stack.database.storedTransactions()
        assertEquals(listOf("Electric Co", "Landlord"), rows.map { it.payeeName })
        assertEquals(utilities, rows.first().categoryId)
        assertEquals("1001", rows.last().checkNumber)
    }

    @Test
    fun `QIF cleared and reconciled marks are stored`() = runTest {
        val acct = account()
        val marks = listOf("", "C*\n", "Cc\n", "CX\n", "CR\n")
        repo.importQifFile(marks.withIndex().joinToString("", "!Type:Bank\n") { (i, mark) ->
            "D01/15/2024\nT-${i + 1}.00\n${mark}PShop\n^\n"
        }, acct).getOrThrow()

        assertEquals(-14_00L, stack.accountRepository.getClearedBalance(acct))
        assertEquals(-9_00L, stack.accountRepository.getReconciledBalance(acct))
    }

    @Test
    fun `a check number or SIC code too long for its column doesn't fail the import`() = runTest {
        val acct = account()
        val long = "9".repeat(60)

        repo.importPreviewedTransactions(listOf(txn("F1", "Shop", -100).copy(checkNumber = long, sic = long)), acct).getOrThrow()

        val row = stack.database.storedTransactions().single()
        assertEquals(long.take(50), row.checkNumber)
    }
}
