package com.financeapp.data.fileimport

import com.financeapp.data.repository.clipPayeeName
import com.financeapp.data.repository.payeeNameKey
import com.financeapp.domain.time.toCalendarDate
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.PayeeAliases
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.TransactionTags
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.categorize.PredictionInput
import com.financeapp.domain.matching.PayeeMatcher
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.MatchType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeAlias
import com.financeapp.domain.model.PayeeMapping
import com.financeapp.domain.model.PayeeResolutionResult
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.PayeeMatchingRepository
import com.financeapp.domain.repository.PayeeRepository
import com.financeapp.domain.repository.TagRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.domain.service.SubscriptionScanService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import com.financeapp.ui.scheduled.MATCH_AMOUNT_TOLERANCE
import com.financeapp.ui.scheduled.MATCH_WINDOW_DAYS
import com.financeapp.ui.scheduled.SCHEDULED_IMPORT_ID_PREFIX
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.time.Instant

class ImportRepository(
    private val transactionRepository: TransactionRepository,
    private val payeeRepository: PayeeRepository,
    private val accountRepository: AccountRepository,
    private val payeeMatchingRepository: PayeeMatchingRepository,
    private val tagRepository: TagRepository,
    private val database: Database,
    private val subscriptionScanService: SubscriptionScanService,
    private val payeeMatcher: PayeeMatcher = PayeeMatcher(),
    private val ofxParser: OfxParser = OfxParser(),
    private val csvParser: CsvParser = CsvParser(),
    private val qifParser: QifParser = QifParser(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val categoryPredictionService: CategoryPredictionService? = null,
    private val investmentRepository: InvestmentRepository? = null
) {

    // Preview functions - parse without importing
    // Preview results carry the count of records that couldn't be read, so the user is told
    // before importing instead of rows vanishing silently.
    suspend fun previewOfxFile(content: String): Result<ParsedImport> = withContext(ioDispatcher) {
        val investment = ofxParser.parseInvestmentStatements(content).getOrElse { return@withContext Result.failure(it) }
        // A brokerage-only file has no bank statement; don't read its cash rows as one.
        val bank = if (investment.isEmpty() || ofxParser.hasBankStatements(content)) {
            ofxParser.parseStatements(content).getOrElse { return@withContext Result.failure(it) }
        } else emptyList()
        val sections = bank.map { s ->
            ImportSection(ofxSectionLabel(s.account), s.account.accountId, s.transactions, s.skippedTransactions, currency = s.account.currency)
        } + investment.map { s ->
            ImportSection(ofxSectionLabel(s.account), s.account.accountId, emptyList(), s.skippedTransactions, s.transactions, s.account.currency)
        }
        Result.success(sections.singleOrNull()?.toParsedImport() ?: ParsedImport(emptyList(), 0, sections = sections))
    }

    /**
     * Applies previewed brokerage rows to [accountId] (TODO 3.3): trades, income and cash rows, in
     * one DB transaction, skipping rows already imported. Rows that can't be applied (a sale of
     * shares not held) are listed in [ImportSummary.notApplied] and counted as errors.
     */
    suspend fun importInvestmentTransactions(
        rows: List<ImportedInvestmentTransaction>,
        accountId: Long
    ): Result<ImportSummary> = withContext(ioDispatcher) {
        val investments = investmentRepository
            ?: return@withContext Result.failure(IllegalStateException("Investment import is not available."))
        runCatching {
            investments.importInvestmentTransactions(accountId, transaction(database) { reuseStoredTradeIds(accountId, rows) })
        }.map { result ->
            afterCommit { accountRepository.notifyBalancesChanged() }
            afterCommit { transactionRepository.notifyTransactionsChanged() }
            ImportSummary(
                totalInFile = rows.size,
                imported = result.imported,
                duplicates = result.duplicates,
                errors = result.notApplied.size,
                notApplied = result.notApplied
            )
        }
    }

    private fun ofxSectionLabel(account: ImportedAccount): String {
        val type = when (account.accountType) {
            ImportedAccountType.CHECKING -> "Checking"
            ImportedAccountType.SAVINGS -> "Savings"
            ImportedAccountType.CREDIT_CARD -> "Credit card"
            ImportedAccountType.INVESTMENT -> "Investment"
            ImportedAccountType.OTHER -> "Account"
        }
        return "$type ending ${account.accountId.takeLast(4)}"
    }

    suspend fun previewCsvFile(content: String, config: CsvImportConfig): Result<ParsedImport> = withContext(ioDispatcher) {
        csvParser.parseDetailed(content, config)
    }

    suspend fun previewQifFile(content: String): Result<ParsedImport> = withContext(ioDispatcher) {
        qifParser.parseSections(content).map { qifSections ->
            val sections = qifSections.mapIndexed { i, s ->
                ImportSection(s.accountName ?: "Account ${i + 1}", null, s.transactions, s.skippedRows, s.investmentTransactions)
            }
            when (sections.size) {
                0 -> ParsedImport(emptyList(), 0)
                1 -> sections.single().toParsedImport()
                else -> ParsedImport(emptyList(), 0, sections = sections)
            }
        }
    }

    // Import with preview data
    suspend fun importPreviewedTransactions(
        transactions: List<ImportedTransaction>,
        accountId: Long
    ): Result<ImportSummary> = withContext(ioDispatcher) {
        importTransactions(transactions, accountId)
    }

    // QIF import
    suspend fun importQifFile(
        content: String,
        accountId: Long
    ): Result<ImportSummary> = withContext(ioDispatcher) {
        val parsed = qifParser.parseDetailed(content).getOrElse { return@withContext Result.failure(it) }
        // A brokerage account's export (!Type:Invst) is applied as trades (TODO 3.7).
        if (parsed.transactions.isEmpty() && parsed.investmentTransactions.isNotEmpty()) {
            return@withContext importInvestmentTransactions(parsed.investmentTransactions, accountId).map {
                it.copy(totalInFile = it.totalInFile + parsed.skippedRows, errors = it.errors + parsed.skippedRows)
            }
        }
        val bank = importTransactions(parsed.transactions, accountId, skippedRows = parsed.skippedRows)
            .getOrElse { return@withContext Result.failure(it) }
        if (parsed.investmentTransactions.isEmpty()) return@withContext Result.success(bank)
        importInvestmentTransactions(parsed.investmentTransactions, accountId).map { bank + it }
    }

    suspend fun importOfxFile(
        content: String,
        accountId: Long
    ): Result<ImportSummary> = withContext(ioDispatcher) {
        val parseResult = ofxParser.parse(content)

        if (parseResult.isFailure) {
            return@withContext Result.failure(parseResult.exceptionOrNull()!!)
        }

        val importResult = parseResult.getOrThrow()
        currencyMismatch(importResult.account.currency, accountId)?.let { return@withContext Result.failure(it) }
        importTransactions(importResult.transactions, accountId, skippedRows = importResult.skippedTransactions)
    }

    /**
     * Imports a statement with no user in the loop (bank sync). Payees resolve the way a reviewed
     * file import does: a remembered alias picks its payee and preferred category, then the payee's
     * default category, then a confident prediction; unknown names become new payees. All writes
     * happen in one DB transaction via [importWithMappings]. (TODO 0.17) A brokerage-only statement
     * (INVSTMTRS) goes through [importInvestmentTransactions] instead (TODO 3.7). A brokerage
     * statement next to the bank one is another account, so its rows are reported, not imported.
     */
    suspend fun importOfxFileUnattended(
        content: String,
        accountId: Long
    ): Result<ImportSummary> = withContext(ioDispatcher) {
        // A brokerage connection's statement is applied as trades, income and cash rows, the same
        // way a reviewed brokerage file is, not just its cash rows (TODO 3.7).
        val investment = ofxParser.parseInvestmentStatements(content).getOrElse { return@withContext Result.failure(it) }
        if (investment.isNotEmpty() && !ofxParser.hasBankStatements(content)) {
            val statement = investment.singleOrNull() ?: return@withContext Result.failure(
                ImportError.ParseError("This statement has ${investment.size} brokerage accounts. Import one account at a time.")
            )
            currencyMismatch(statement.account.currency, accountId)?.let { return@withContext Result.failure(it) }
            val skipped = statement.skippedTransactions
            return@withContext importInvestmentTransactions(statement.transactions, accountId).map {
                it.copy(totalInFile = it.totalInFile + skipped, errors = it.errors + skipped)
            }
        }
        val parsed = ofxParser.parse(content).getOrElse { return@withContext Result.failure(it) }
        currencyMismatch(parsed.account.currency, accountId)?.let { return@withContext Result.failure(it) }
        val mappings = unattendedMappings(parsed.transactions).getOrElse { return@withContext Result.failure(it) }
        val leftOut = investment.filter { it.transactions.isNotEmpty() }
        importWithMappings(parsed.transactions, accountId, mappings, skippedRows = parsed.skippedTransactions).map { summary ->
            val rows = leftOut.sumOf { it.transactions.size }
            summary.copy(
                totalInFile = summary.totalInFile + rows,
                errors = summary.errors + rows,
                notApplied = summary.notApplied + leftOut.map {
                    "${it.transactions.size} rows of the brokerage account ending ${it.account.accountId.takeLast(4)} weren't imported. " +
                        "Import them into that account."
                }
            )
        }
    }

    /** Refuses a statement whose currency differs from the target account's (TODO 5.2). */
    private suspend fun currencyMismatch(fileCurrency: String, accountId: Long): ImportError.CurrencyMismatch? {
        val account = accountRepository.getAccountById(accountId) ?: return null
        return currencyMismatchMessage(fileCurrency, account.name, account.currency)?.let { ImportError.CurrencyMismatch(it) }
    }

    private suspend fun unattendedMappings(
        transactions: List<ImportedTransaction>
    ): Result<Map<String, PayeeMapping>> = runCatching {
        if (transactions.none { !it.isCheck }) return@runCatching emptyMap()
        val resolution = analyzeImportPayees(transactions).getOrThrow()
        val payeesById = payeeRepository.getAllPayees().first().associateBy { it.id }
        // The predictor must never break a sync, so any failure just means no predicted category.
        val predictor = categoryPredictionService?.let { service ->
            runCatching {
                val categories = transaction(database) { loadCategoriesForSplits() }
                service.newBatch(categories)
            }.getOrNull()
        }
        val repByName = transactions.filterNot { it.isCheck }.associateBy { it.name }
        fun confidentPrediction(name: String): Long? {
            val rep = repByName[name] ?: return null
            val prediction = runCatching {
                predictor?.predict(PredictionInput(rep.name, rep.sic, rep.amount))
            }.getOrNull()
            val fill = categoryPredictionService?.fillFor(prediction, allowSuggestions = false) ?: return null
            return fill.categoryId.takeIf { fill.applyCategory }
        }

        val resolved = resolution.autoResolved.mapValues { (name, alias) ->
            val categoryId = alias.preferredCategoryId
                ?: payeesById[alias.payeeId]?.defaultCategoryId
                ?: confidentPrediction(name)
            PayeeMapping(
                importedName = name,
                resolvedPayeeId = alias.payeeId,
                createNew = false,
                categoryId = categoryId,
                applyCategory = categoryId != null,
                rememberMapping = false
            )
        }
        // Names with no alias: no one is here to confirm a fuzzy match, so they keep the bank's
        // name (reusing a payee of that exact name), as before.
        val existingByName = payeesById.values.associateBy { it.name.lowercase() }
        val unresolved = resolution.needsReview.associate { unresolvedPayee ->
            val name = unresolvedPayee.importedName
            val categoryId = existingByName[name.lowercase()]?.defaultCategoryId ?: confidentPrediction(name)
            name to PayeeMapping(
                importedName = name,
                resolvedPayeeId = null,
                createNew = true,
                newPayeeName = name,
                categoryId = categoryId,
                applyCategory = categoryId != null,
                rememberMapping = false
            )
        }
        resolved + unresolved
    }

    suspend fun importCsvFile(
        content: String,
        accountId: Long,
        config: CsvImportConfig
    ): Result<ImportSummary> = withContext(ioDispatcher) {
        val parsed = csvParser.parseDetailed(content, config).getOrElse { return@withContext Result.failure(it) }
        importTransactions(parsed.transactions, accountId, skippedRows = parsed.skippedRows)
    }

    /**
     * Analyze imported payee names to find matches with existing payees
     * Returns auto-resolved mappings and payees that need user review
     */
    suspend fun analyzeImportPayees(
        transactions: List<ImportedTransaction>
    ): Result<PayeeResolutionResult> = withContext(ioDispatcher) {
        try {

            // Extract unique payee names, skipping checks (their name is not a payee).
            val payeeTransactions = transactions.filterNot { it.isCheck }
            val rowsPerName = payeeTransactions.groupingBy { it.name }.eachCount()
            val payeeNames = rowsPerName.keys.toList()

            // Representative SIC (merchant-type code) per payee name: the most common non-blank
            // code across that name's transactions, so the review screen can show the payee's type.
            val payeeSics = payeeTransactions
                .groupBy { it.name }
                .mapValues { (_, txns) ->
                    txns.mapNotNull { it.sic?.takeIf { s -> s.isNotBlank() } }
                        .groupingBy { it }.eachCount()
                        .maxByOrNull { it.value }?.key
                }

            // Get all existing payees
            val payeeList = payeeRepository.getAllPayees().first()

            // Resolve payee names using matching repository
            val result = payeeMatchingRepository.resolvePayeeNames(
                importedNames = payeeNames,
                existingPayees = payeeList,
                threshold = 0.75,
                payeeSics = payeeSics
            )

            Result.success(
                result.copy(needsReview = result.needsReview.map { it.copy(transactionCount = rowsPerName[it.importedName] ?: it.transactionCount) })
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Import transactions with user-defined payee mappings
     * Applies categories and tags based on mappings
     */
    suspend fun importWithMappings(
        transactions: List<ImportedTransaction>,
        accountId: Long,
        payeeMappings: Map<String, PayeeMapping>,
        skippedRows: Int = 0
    ): Result<ImportSummary> {
        // A name longer than its column would make the database refuse the whole import. The id was
        // already derived from the full text, which is kept in the memo when that is free.
        if (transactions.any { it.name.length > MAX_IMPORTED_NAME_LENGTH }) {
            return importWithMappings(
                transactions.map {
                    if (it.name.length <= MAX_IMPORTED_NAME_LENGTH) it
                    else it.copy(name = it.name.take(MAX_IMPORTED_NAME_LENGTH), memo = it.memo ?: it.name)
                },
                accountId,
                payeeMappings.mapKeys { it.key.take(MAX_IMPORTED_NAME_LENGTH) },
                skippedRows
            )
        }
        val first = importWithMappingsOnce(transactions, accountId, payeeMappings, skippedRows)
        // Another import committed the same rows between our duplicate check and our insert, and
        // the unique (account, import id) index refused them (TODO 0.18). Nothing of ours was
        // written (one DB transaction), so running again simply finds them as duplicates.
        if (first.exceptionOrNull()?.isUniqueViolation() == true) {
            return importWithMappingsOnce(transactions, accountId, payeeMappings, skippedRows)
        }
        return first
    }

    /** Runs a post-commit step, keeping its failure from failing an import that already committed. */
    private suspend inline fun afterCommit(step: () -> Unit) {
        try {
            step()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            println("Import committed, but a follow-up step failed: ${e.message}")
        }
    }

    private suspend fun importWithMappingsOnce(
        fileRows: List<ImportedTransaction>,
        accountId: Long,
        payeeMappings: Map<String, PayeeMapping>,
        skippedRows: Int
    ): Result<ImportSummary> = withContext(ioDispatcher) {
        if (fileRows.isEmpty()) {
            return@withContext Result.success(ImportSummary(skippedRows, 0, 0, skippedRows))
        }

        try {
            val transactions = transaction(database) { reuseStoredImportIds(accountId, fileRows) }
                .map { it.copy(checkNumber = it.checkNumber?.take(MAX_CODE_LENGTH), sic = it.sic?.take(MAX_CODE_LENGTH)) }
            val nowMillis = Clock.System.now().toEpochMilliseconds()

            // --- Reads / dedup precomputation (no writes) ---
            // A first pass, to skip the work when everything is already here; the authoritative
            // check is repeated inside the write transaction below (TODO 0.18).
            val importIds = transactions.map { it.fitId }
            val existingIds = transactionRepository.getExistingImportIds(accountId, importIds)
            val prefiltered = transactions.newRows(existingIds)

            if (prefiltered.isEmpty()) {
                return@withContext Result.success(ImportSummary(
                    totalInFile = transactions.size + skippedRows,
                    imported = 0,
                    duplicates = transactions.size,
                    errors = skippedRows
                ))
            }

            val existingPayeesByName = payeeRepository.getAllPayees().first()
                .associateBy { payeeNameKey(it.name) }

            // New payees to create (deduplicated by name, skipping ones that already exist)
            val newPayeesToCreate = payeeMappings.values
                .filter { it.createNew && it.newPayeeName != null }
                .map { it.copy(newPayeeName = clipPayeeName(it.newPayeeName!!)) }
                .groupBy { payeeNameKey(it.newPayeeName!!) }
                .mapNotNull { (normalizedName, mappings) ->
                    if (normalizedName in existingPayeesByName) null
                    else Payee(name = mappings.first().newPayeeName!!, defaultCategoryId = mappings.first().categoryId)
                }

            var merges = emptyList<ScheduledMerge>()
            var newTransactions = prefiltered
            var unlinkedTransfers = emptyList<UnlinkedTransfers>()
            var transfersMatched = 0
            var transfersCreated = 0
            var importedRecords = 0
            // --- All writes in ONE transaction so a mid-way failure leaves nothing behind (N9) ---
            transaction(database) {
                // Re-check for rows already stored, now inside the transaction that writes, so an
                // import that committed since the first pass isn't inserted again (TODO 0.18).
                newTransactions = transactions.newRows(existingImportIdsIn(accountId, importIds))
                if (newTransactions.isEmpty()) return@transaction

                // Payees
                val newPayeeIds = newPayeesToCreate.associate { payee ->
                    val id = Payees.insert {
                        it[Payees.name] = payee.name.trim()
                        it[Payees.defaultCategoryId] = payee.defaultCategoryId?.toInt()
                    }[Payees.id].value.toLong()
                    payeeNameKey(payee.name) to id
                }

                // Resolve payee ids per imported name, collecting alias candidates to remember
                val payeeMap = mutableMapOf<String, Long>()
                // normalized alias name -> (canonical payee id, preferred category id)
                val aliasByNormalizedName = LinkedHashMap<String, Pair<Long, Long?>>()
                for ((importedName, mapping) in payeeMappings) {
                    val payeeId = when {
                        mapping.createNew && mapping.newPayeeName != null ->
                            payeeNameKey(clipPayeeName(mapping.newPayeeName)).let { newPayeeIds[it] ?: existingPayeesByName[it]?.id }
                        mapping.resolvedPayeeId != null -> mapping.resolvedPayeeId
                        else -> null
                    }
                    if (payeeId != null) {
                        payeeMap[importedName.lowercase()] = payeeId
                        if (mapping.rememberMapping) {
                            val normalized = payeeMatcher.normalize(importedName)
                            if (normalized.isNotBlank()) {
                                aliasByNormalizedName[normalized] =
                                    payeeId to (if (mapping.applyCategory) mapping.categoryId else null)
                            }
                        }
                    }
                }

                // Aliases — skip any whose normalized name is already stored (mirrors batchInsertAliases)
                if (aliasByNormalizedName.isNotEmpty()) {
                    val existingAliasNames = PayeeAliases
                        .select(PayeeAliases.aliasName)
                        .where { PayeeAliases.aliasName inList aliasByNormalizedName.keys.toList() }
                        .map { it[PayeeAliases.aliasName] }
                        .toSet()
                    for ((normalized, info) in aliasByNormalizedName) {
                        if (normalized in existingAliasNames) continue
                        val (canonicalPayeeId, preferredCategoryId) = info
                        PayeeAliases.insert {
                            it[PayeeAliases.aliasName] = normalized
                            it[PayeeAliases.canonicalPayeeId] = canonicalPayeeId.toInt()
                            it[PayeeAliases.matchType] = MatchType.MANUAL.name
                            it[PayeeAliases.confidence] = null
                            it[PayeeAliases.preferredCategoryId] = preferredCategoryId?.toInt()
                            it[PayeeAliases.createdAt] = nowMillis
                        }
                    }
                }

                // QIF transfers ("[Account]") become linked transfers (TODO 0.13): plan the rows to
                // write, splitting out split lines that name another account.
                val transferPlan = if (newTransactions.any { it.mayBeTransfer }) {
                    planTransferRows(newTransactions, TransferAccountDirectory(loadTransferAccounts(), accountId))
                } else TransferPlan(newTransactions.mapIndexed { i, row -> PlannedRow(i, row, null) }, emptyList())
                unlinkedTransfers = transferPlan.unlinked
                val planned = transferPlan.rows
                val rowsToWrite = planned.map { it.row }

                // Transactions, their split lines and tags together, so a tagged or split import
                // never leaves a transaction inserted but its tags/splits missing.
                val categoriesForSplits = if (rowsToWrite.any { it.needsCategories }) loadCategoriesForSplits() else emptyList()
                val scheduleMatches = matchSchedulePostedEntries(accountId, rowsToWrite) { index, importedTxn ->
                    if (importedTxn.isCheck || planned[index].transferTo != null) null
                    else payeeMap[importedTxn.name.lowercase()]
                }
                merges = mergeIntoSchedulePosted(scheduleMatches, rowsToWrite, nowMillis)
                for ((index, entry) in scheduleMatches) {
                    val row = rowsToWrite[index]
                    if (!row.isCleared) continue
                    Transactions.update({ Transactions.id eq entry.id.toInt() }) {
                        it[Transactions.isCleared] = true
                        if (row.isReconciled) it[Transactions.isReconciled] = true
                    }
                }
                // A transfer side already recorded here (created by the other account's import, or
                // entered by hand) is this row: it takes the row's import id instead of a second copy.
                val claims = claimRecordedTransferSides(accountId, planned, nowMillis)
                val insertedTransfers = mutableListOf<InsertedTransfer>()
                val insertedOrigins = mutableSetOf<Int>()
                for ((index, importedTxn) in rowsToWrite.withIndex()) {
                    if (index in scheduleMatches || index in claims) continue
                    val transferTo = planned[index].transferTo
                    val mapping = payeeMappings[importedTxn.name]
                    val dateMillis = importedTxn.date.toStoredMillis()
                    val txnId = Transactions.insert {
                        it[Transactions.accountId] = accountId.toInt()
                        it[Transactions.date] = dateMillis
                        it[Transactions.amount] = importedTxn.amount
                        // A check the file gives no payee for is left for the user to fill in.
                        it[Transactions.payeeId] = if (importedTxn.isCheck) null
                            else payeeMap[importedTxn.name.lowercase()]?.toInt()
                        // The file's own category (QIF L) is per-transaction, so it wins over the payee
                        // default. A transfer is uncategorized, like every transfer.
                        it[Transactions.categoryId] = if (transferTo != null) null
                            else (resolveImportedCategory(importedTxn, categoriesForSplits)
                                ?: if (mapping?.applyCategory == true) mapping.categoryId else null)?.toInt()
                        it[Transactions.memo] = importedTxn.memo
                        it[Transactions.checkNumber] = importedTxn.effectiveCheckNumber
                        it[Transactions.importedName] = importedTxn.name
                        it[Transactions.isCleared] = importedTxn.isCleared
                        it[Transactions.isReconciled] = importedTxn.isReconciled
                        it[Transactions.importId] = importedTxn.fitId
                        it[Transactions.transactionType] = importedTxn.type.name
                        it[Transactions.sic] = importedTxn.sic
                        it[Transactions.createdAt] = nowMillis
                        it[Transactions.updatedAt] = nowMillis
                    }[Transactions.id].value.toLong()

                    insertImportedSplits(txnId, importedTxn, categoriesForSplits)
                    insertedOrigins += planned[index].origin
                    if (transferTo != null) {
                        insertedTransfers += InsertedTransfer(txnId, importedTxn, transferTo,
                            if (importedTxn.isCheck) null else payeeMap[importedTxn.name.lowercase()])
                    }

                    for (tagId in mapping?.tagIds?.distinct().orEmpty()) {
                        TransactionTags.insert {
                            it[TransactionTags.transactionId] = txnId.toInt()
                            it[TransactionTags.tagId] = tagId.toInt()
                        }
                    }
                }
                val linked = linkTransfersToExistingEntries(insertedTransfers, nowMillis)
                createTransferSides(insertedTransfers.filterNot { it.txnId in linked }, nowMillis)
                transfersMatched = claims.size + linked.size
                transfersCreated = insertedTransfers.size - linked.size
                importedRecords = insertedOrigins.size
            }

            // The rows are committed: a failure in these follow-up refreshes must not make the
            // import look failed (a retry would then report everything as duplicates).
            afterCommit { accountRepository.notifyBalancesChanged() }
            afterCommit { payeeRepository.notifyPayeesChanged() }
            afterCommit { transactionRepository.notifyTransactionsChanged() }
            afterCommit { subscriptionScanService.scanAfterImport() }

            return@withContext Result.success(ImportSummary(
                totalInFile = transactions.size + skippedRows,
                // Records with a row added; a row merged into a scheduled entry or a recorded
                // transfer side adds none.
                imported = importedRecords,
                duplicates = transactions.size - newTransactions.size,
                errors = skippedRows,
                merges = merges,
                transfersMatched = transfersMatched,
                transfersCreated = transfersCreated,
                unlinkedTransfers = unlinkedTransfers
            ))
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
    }

    /**
     * Imports rows with no review: each payee name is reused if a payee of that name exists, else
     * created. Goes through [importWithMappings] so the duplicate check and every write happen in
     * one DB transaction (TODO 0.18). [skippedRows] = records in the file that couldn't be read;
     * reported as [ImportSummary.errors].
     */
    private suspend fun importTransactions(
        transactions: List<ImportedTransaction>,
        accountId: Long,
        skippedRows: Int = 0
    ): Result<ImportSummary> {
        val mappings = transactions.filterNot { it.isCheck }.map { it.name }.distinct().associateWith { name ->
            PayeeMapping(
                importedName = name,
                resolvedPayeeId = null,
                createNew = true,
                newPayeeName = name,
                categoryId = null,
                applyCategory = false,
                rememberMapping = false
            )
        }
        return importWithMappings(transactions, accountId, mappings, skippedRows)
    }
}

/**
 * The rows to insert: those whose fitId is not in [existingIds], and only the first of any fitId
 * the batch repeats (a file can list the same FITID twice; the rest count as duplicates).
 */
private fun List<ImportedTransaction>.newRows(existingIds: Set<String>): List<ImportedTransaction> {
    val taken = existingIds.toMutableSet()
    return filter { taken.add(it.fitId) }
}

/**
 * [rows], each with the import id it is already stored under in [accountId] when an older version,
 * misreading the file, gave it another one ([ImportedTransaction.legacyFitIds]). An empty id says
 * nothing about which row it was, so it must also match on date, amount and name. Call inside a DB
 * transaction.
 */
private fun reuseStoredImportIds(accountId: Long, rows: List<ImportedTransaction>): List<ImportedTransaction> {
    if (rows.all { it.legacyFitIds.isEmpty() }) return rows
    val stored = existingImportIdsIn(accountId, rows.flatMap { it.legacyFitIds + it.fitId })
    val blankIdRow = if ("" !in stored) null else Transactions.selectAll()
        .where { (Transactions.accountId eq accountId.toInt()) and (Transactions.importId eq "") }.singleOrNull()
    fun isBlankIdRow(row: ImportedTransaction) = blankIdRow != null && blankIdRow[Transactions.amount] == row.amount &&
        blankIdRow[Transactions.date].toCalendarDate() == row.date &&
        blankIdRow[Transactions.importedName].let { it.isNullOrBlank() || it == row.name }

    val claimed = rows.map { it.fitId }.filter { it in stored }.toMutableSet()
    return rows.map { row ->
        if (row.fitId in stored) return@map row
        val old = row.legacyFitIds.firstOrNull { it in stored && it !in claimed && (it.isNotEmpty() || isBlankIdRow(row)) }
        if (old == null) row else row.copy(fitId = old).also { claimed += old }
    }
}

/** [reuseStoredImportIds] for brokerage rows. Call inside a DB transaction. */
private fun reuseStoredTradeIds(accountId: Long, rows: List<ImportedInvestmentTransaction>): List<ImportedInvestmentTransaction> {
    if (rows.all { it.legacyFitId == null }) return rows
    val stored = existingImportIdsIn(accountId, rows.flatMap { listOfNotNull(it.fitId, it.legacyFitId) })
    val claimed = rows.map { it.fitId }.filter { it in stored }.toMutableSet()
    return rows.map { row ->
        val old = row.legacyFitId?.takeIf { row.fitId !in stored && it in stored }
        if (old != null && claimed.add(old)) row.copy(fitId = old) else row
    }
}

/** [importIds] already stored in [accountId]. Call inside a DB transaction. */
private fun existingImportIdsIn(accountId: Long, importIds: List<String>): Set<String> =
    importIds.distinct().chunked(1000).flatMap { chunk ->
        Transactions.select(Transactions.importId).where {
            (Transactions.accountId eq accountId.toInt()) and (Transactions.importId inList chunk)
        }.mapNotNull { it[Transactions.importId] }
    }.toSet()

/** True if this failure (or a cause) is a unique-constraint violation (SQLSTATE 23505). */
private fun Throwable.isUniqueViolation(): Boolean =
    generateSequence(this) { it.cause }.any { (it as? java.sql.SQLException)?.sqlState == "23505" }

/** The most characters of a bank's description kept as a row's imported name (its column's size). */
private const val MAX_IMPORTED_NAME_LENGTH = 1024

/** The most characters of a check number or SIC code (their columns' size). */
private const val MAX_CODE_LENGTH = 50

data class ImportSummary(
    val totalInFile: Int,
    val imported: Int,
    val duplicates: Int,
    val errors: Int,
    /**
     * Rows merged into an entry a schedule had already posted (TODO 0.3), each listed so the user
     * can see exactly what was combined.
     */
    val merges: List<ScheduledMerge> = emptyList(),
    /** Brokerage rows that couldn't be applied, each with the reason (TODO 3.3). */
    val notApplied: List<String> = emptyList(),
    /**
     * QIF transfers (TODO 0.13) linked to an entry already in the register: the other account's
     * unlinked opposite entry, or a transfer side already recorded here (then not imported again).
     */
    val transfersMatched: Int = 0,
    /** QIF transfers whose other side was created in the account they name (TODO 0.13). */
    val transfersCreated: Int = 0,
    /** QIF transfers left uncategorized because the account they name couldn't be linked (TODO 0.13). */
    val unlinkedTransfers: List<UnlinkedTransfers> = emptyList()
) {
    val matchedScheduled: Int get() = merges.size

    /** This and [other] together, for a file whose bank and brokerage rows are imported separately. */
    operator fun plus(other: ImportSummary) = ImportSummary(
        totalInFile = totalInFile + other.totalInFile,
        imported = imported + other.imported,
        duplicates = duplicates + other.duplicates,
        errors = errors + other.errors,
        merges = merges + other.merges,
        notApplied = notApplied + other.notApplied,
        transfersMatched = transfersMatched + other.transfersMatched,
        transfersCreated = transfersCreated + other.transfersCreated,
        unlinkedTransfers = unlinkedTransfers + other.unlinkedTransfers
    )

    /** Summary lines about transfers: how many were matched or created, then any left unlinked. */
    fun transferNotes(): List<String> {
        val counts = if (transfersMatched + transfersCreated == 0) emptyList() else listOf(
            "Transfers: ${transfersMatched} matched to an existing entry, ${transfersCreated} created in the other account"
        )
        return counts + unlinkedTransferNotes(unlinkedTransfers)
    }
}

/**
 * A bank row merged into the entry "Enter due" had posted for it: [transactionId] now carries the
 * bank's [bankDate] and [bankAmount]; [scheduledDate] and [scheduledAmount] are what it said before.
 */
data class ScheduledMerge(
    val transactionId: Long,
    val payeeName: String?,
    val scheduledDate: LocalDate,
    val scheduledAmount: Long,
    val bankDate: LocalDate,
    val bankAmount: Long
)

/** True when resolving [this] needs the user's categories (it has split lines or its own category). */
private val ImportedTransaction.needsCategories: Boolean
    get() = splits.isNotEmpty() || !category.isNullOrBlank()

/** The user's categories, for resolving imported split categories. Call inside a DB transaction. */
internal fun loadCategoriesForSplits(): List<Category> =
    Categories.selectAll().map { row ->
        Category(
            id = row[Categories.id].value.toLong(),
            name = row[Categories.name],
            parentId = row[Categories.parentId]?.value?.toLong(),
            type = CategoryType.entries.firstOrNull { it.name == row[Categories.type] } ?: CategoryType.EXPENSE
        )
    }

/** Stores [importedTxn]'s split lines (if any) against [txnId]. Call inside a DB transaction. */
private fun insertImportedSplits(txnId: Long, importedTxn: ImportedTransaction, categories: List<Category>) {
    for (split in resolveImportedSplits(importedTxn.amount, importedTxn.splits, categories)) {
        SplitItems.insert {
            it[SplitItems.transactionId] = txnId.toInt()
            it[SplitItems.categoryId] = split.categoryId?.toInt()
            it[SplitItems.amount] = split.amount
            it[SplitItems.memo] = split.memo
        }
    }
}

/**
 * Pairs incoming bank rows with entries already posted by "Enter due" (import id SCHEDULED_…) in
 * [accountId] that no bank row has claimed yet: same payee, same direction, amount within
 * [MATCH_AMOUNT_TOLERANCE] and date within [MATCH_WINDOW_DAYS] days, the same rule the schedule
 * catch-up uses in the other direction. A reconciled entry or one side of a transfer can't take a
 * new amount, so it needs the exact one. A posted loan payment has no payee, so the exact amount is
 * enough. Closest dates pair first, entries matched by payee before loan payments; each entry and
 * each row pairs at most once. Otherwise rows with no payee (checks) never match, nor do rows with
 * split lines. Returns row index -> matched entry. Call inside a DB transaction. (TODO 0.3)
 */
private fun matchSchedulePostedEntries(
    accountId: Long,
    rows: List<ImportedTransaction>,
    payeeOf: (Int, ImportedTransaction) -> Long?
): Map<Int, SchedulePosted> {
    val postedRows = Transactions.selectAll().where {
        (Transactions.accountId eq accountId.toInt()) and (Transactions.importId like "$SCHEDULED_IMPORT_ID_PREFIX%")
    }.toList()
    if (postedRows.isEmpty()) return emptyMap()
    val loanNames = Accounts.selectAll().where { Accounts.type eq AccountType.LOAN.name }
        .associate { it[Accounts.id].value to it[Accounts.name] }
    val posted = postedRows.map {
        val transferId = it[Transactions.transferId]?.value
        val otherAccount = transferId?.let { other ->
            Transactions.select(Transactions.accountId).where { Transactions.id eq other }.singleOrNull()?.get(Transactions.accountId)?.value
        }
        SchedulePosted(
            id = it[Transactions.id].value.toLong(),
            payeeId = it[Transactions.payeeId]?.value?.toLong(),
            amount = it[Transactions.amount],
            date = it[Transactions.date].toCalendarDate(),
            isReconciled = it[Transactions.isReconciled],
            transferId = transferId,
            loanName = otherAccount?.let(loanNames::get)
        )
    }

    val pairs = rows.withIndex().flatMap { (index, row) ->
        if (row.splits.isNotEmpty()) return@flatMap emptyList()
        val payeeId = payeeOf(index, row)
        // A row that names an account is a transfer to it, so only that loan's payment can be this row.
        val namedAccount = transferAccountName(row.category)
        val rowDay = row.date.toEpochDays().toLong()
        posted.filter { entry ->
            val difference = abs(abs(row.amount) - abs(entry.amount))
            val samePayee = payeeId != null && entry.payeeId == payeeId
            val sameLoan = entry.loanName != null && (namedAccount == null || namedAccount.equals(entry.loanName, ignoreCase = true))
            (samePayee || sameLoan) &&
                (entry.amount < 0) == (row.amount < 0) &&
                (if (entry.hasFixedAmount) difference == 0L else difference <= abs(entry.amount) * MATCH_AMOUNT_TOLERANCE) &&
                abs(rowDay - entry.epochDay) <= MATCH_WINDOW_DAYS
        }.map { entry -> Triple(index, entry, abs(rowDay - entry.epochDay)) }
    }.sortedWith(compareBy({ it.second.loanName != null }, { it.third }))

    val matches = LinkedHashMap<Int, SchedulePosted>()
    val claimed = mutableSetOf<Long>()
    for ((index, entry, _) in pairs) {
        if (index in matches || entry.id in claimed) continue
        matches[index] = entry
        claimed += entry.id
    }
    return matches
}

/**
 * Turns each matched schedule-posted entry into the bank's record of the payment: the bank's date,
 * amount and fitId (so a re-import is a duplicate), keeping the user's payee, category and memo.
 * Split lines are adjusted to a new amount, and a transfer's other side (with a loan payment's
 * interest and escrow) moves to the new date. A reconciled entry only takes the fitId and bank name.
 * Call inside a DB transaction.
 */
private fun mergeIntoSchedulePosted(
    matches: Map<Int, SchedulePosted>,
    rows: List<ImportedTransaction>,
    nowMillis: Long
): List<ScheduledMerge> {
    if (matches.isEmpty()) return emptyList()
    val payeeIds = matches.values.mapNotNull { it.payeeId?.toInt() }.distinct()
    val payeeNames = Payees.selectAll().where { Payees.id inList payeeIds }
        .associate { it[Payees.id].value.toLong() to it[Payees.name] }
    return matches.map { (index, entry) ->
        val row = rows[index]
        val newDate = if (entry.isReconciled) entry.date else row.date
        Transactions.update({ Transactions.id eq entry.id.toInt() }) {
            it[Transactions.date] = newDate.toStoredMillis()
            it[Transactions.amount] = row.amount // unchanged when reconciled or a transfer
            it[Transactions.importId] = row.fitId
            it[Transactions.importedName] = row.name
            it[Transactions.transactionType] = row.type.name
            it[Transactions.sic] = row.sic
            row.effectiveCheckNumber?.let { number -> it[Transactions.checkNumber] = number }
            it[Transactions.updatedAt] = nowMillis
        }
        if (row.amount != entry.amount) rescaleSplits(entry.id.toInt(), entry.amount, row.amount)
        if (entry.transferId != null && newDate != entry.date) {
            Transactions.update({ (Transactions.id eq entry.transferId) or (Transactions.loanPaymentId eq entry.transferId) }) {
                it[Transactions.date] = newDate.toStoredMillis()
                it[Transactions.updatedAt] = nowMillis
            }
        }
        ScheduledMerge(entry.id, entry.payeeId?.let(payeeNames::get) ?: entry.loanName, entry.date, entry.amount, newDate, row.amount)
    }
}

/**
 * Adjusts a transaction's split lines, if any, from a total of [oldTotal] to [newTotal]: each keeps
 * its share, and leftover cents go to the largest line. Call inside a DB transaction.
 */
private fun rescaleSplits(transactionId: Int, oldTotal: Long, newTotal: Long) {
    val lines = SplitItems.selectAll().where { SplitItems.transactionId eq transactionId }
        .map { it[SplitItems.id] to it[SplitItems.amount] }
    if (lines.isEmpty() || oldTotal == 0L) return
    val scaled = lines.map { (_, amount) -> amount * newTotal / oldTotal }.toMutableList()
    val largest = lines.indices.maxBy { abs(lines[it].second) }
    scaled[largest] += newTotal - scaled.sum()
    lines.forEachIndexed { i, (id, _) ->
        SplitItems.update({ SplitItems.id eq id }) { it[SplitItems.amount] = scaled[i] }
    }
}

/** An entry "Enter due" posted, as the import matcher sees it. [loanName] is set when it pays a loan. */
private data class SchedulePosted(
    val id: Long,
    val payeeId: Long?,
    val amount: Long,
    val date: LocalDate,
    val isReconciled: Boolean,
    val transferId: Int?,
    val loanName: String?
) {
    val epochDay: Long get() = date.toEpochDays().toLong()
    val hasFixedAmount: Boolean get() = isReconciled || transferId != null
}
