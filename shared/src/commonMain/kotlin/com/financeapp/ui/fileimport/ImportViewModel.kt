package com.financeapp.ui.fileimport

import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.data.fileimport.CsvField
import com.financeapp.data.fileimport.CsvDates
import com.financeapp.data.fileimport.CsvFileLayout
import com.financeapp.data.fileimport.CsvLayoutMatcher
import com.financeapp.data.fileimport.CsvMapping
import com.financeapp.data.fileimport.CsvMappingState
import com.financeapp.data.fileimport.DateFormat
import com.financeapp.data.fileimport.ImportError
import com.financeapp.domain.repository.CsvLayoutRepository
import com.financeapp.data.fileimport.ImportedTransaction
import com.financeapp.data.fileimport.ImportSection
import com.financeapp.data.fileimport.ImportRepository
import com.financeapp.data.fileimport.ImportSummary
import com.financeapp.data.fileimport.currencyMismatchMessage
import com.financeapp.data.fileimport.fileFingerprint
import com.financeapp.data.fileimport.sourceKeyForAccountNumber
import com.financeapp.data.fileimport.sourceKeyForFileName
import com.financeapp.data.repository.clipPayeeName
import com.financeapp.data.repository.payeeNameKey
import com.financeapp.domain.model.Account
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeMapping
import com.financeapp.domain.model.Tag
import com.financeapp.domain.model.UnresolvedPayee
import com.financeapp.domain.matching.PayeeMatcher
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.categorize.PredictionInput
import com.financeapp.domain.categorize.PredictionSource
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.ImportedFileRepository
import com.financeapp.domain.repository.PayeeRepository
import com.financeapp.domain.repository.TagRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ImportViewModel(
    private val importRepository: ImportRepository,
    private val accountRepository: AccountRepository,
    private val payeeRepository: PayeeRepository,
    private val categoryRepository: CategoryRepository,
    private val tagRepository: TagRepository,
    private val payeeMatcher: PayeeMatcher,
    private val categoryPredictionService: CategoryPredictionService,
    // Saved CSV column layouts per (account, header signature).
    private val csvLayoutRepository: CsvLayoutRepository,
    // Where dropped files are read; tests pass their own dispatcher.
    private val fileDispatcher: CoroutineDispatcher = Dispatchers.IO,
    // Remembers which files were imported and which account their source goes to (TODO 5.10).
    private val importedFiles: ImportedFileRepository? = null
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(ImportUiState())
    val uiState: StateFlow<ImportUiState> = _uiState.asStateFlow()

    // Counter for generating unique temporary payee IDs (negative to distinguish from real IDs)
    // Uses monotonically decreasing values to avoid collisions even if payees are removed
    private var nextTempPayeeId = -1L

    // The running payee analysis, kept so cancelMapping() can stop it before it goes on to import.
    private var analysisJob: Job? = null

    // The running CSV preview or layout lookup, replaced when the mapping or account changes.
    private var csvJob: Job? = null

    init {
        loadAccounts()
        loadPayees()
        loadCategories()
        loadTags()
    }

    private fun loadAccounts() {
        scope.launch {
            accountRepository.getAllAccounts().collect { accounts ->
                _uiState.value = _uiState.value.copy(accounts = accounts)
            }
        }
    }

    private fun loadPayees() {
        scope.launch {
            payeeRepository.getAllPayees().collect { payees ->
                _uiState.value = _uiState.value.copy(allPayees = payees)
            }
        }
    }

    private fun loadCategories() {
        scope.launch {
            categoryRepository.getAllCategories().collect { categories ->
                _uiState.value = _uiState.value.copy(allCategories = categories)
            }
        }
    }

    private fun loadTags() {
        scope.launch {
            tagRepository.getAllTags().collect { tags ->
                _uiState.value = _uiState.value.copy(allTags = tags)
            }
        }
    }

    fun selectAccount(accountId: Long) {
        val previous = _uiState.value.selectedAccountId
        _uiState.value = _uiState.value.copy(selectedAccountId = accountId)
        // A CSV's saved layout is looked up for the account it goes into: choosing another account
        // looks it up again.
        val csv = _uiState.value.csvMapping
        val content = _uiState.value.fileContent
        if (csv != null && content != null && previous != accountId) resolveCsvLayout(csv.file, content)
    }

    fun selectFormat(format: ImportFormat) {
        // Leaving CSV drops the column mapping of the file being previewed.
        if (format != ImportFormat.CSV && _uiState.value.csvMapping != null) cancelPreview()
        _uiState.value = _uiState.value.copy(selectedFormat = format)
    }

    // --- CSV column mapping (from the file's own header row) ---

    /** Maps [field] to the column at [index] (null: no column, for the optional memo). */
    fun setCsvColumn(field: CsvField, index: Int?) {
        val csv = _uiState.value.csvMapping ?: return
        var mapping = csv.mapping.withColumn(field, index)
        // A newly chosen date column: detect its format from its values (the user can still change it).
        if (field == CsvField.DATE && index != null) {
            CsvDates.detect(csv.file.samplesFor(index))?.let { mapping = mapping.copy(dateFormat = it) }
        }
        updateCsvMapping(mapping)
    }

    /** Switches between one amount column and separate debit and credit columns. */
    fun setCsvSplitDebitCredit(split: Boolean) {
        val csv = _uiState.value.csvMapping ?: return
        updateCsvMapping(csv.mapping.copy(splitDebitCredit = split))
    }

    fun setCsvDateFormat(format: DateFormat) {
        val csv = _uiState.value.csvMapping ?: return
        updateCsvMapping(csv.mapping.copy(dateFormat = format))
    }

    fun setCsvFlipSigns(flip: Boolean) {
        val csv = _uiState.value.csvMapping ?: return
        updateCsvMapping(csv.mapping.copy(flipSigns = flip))
    }

    /** Accepts a layout offered from another account, after the user has checked the preview. */
    fun confirmCsvLayout() {
        val csv = _uiState.value.csvMapping ?: return
        _uiState.value = _uiState.value.copy(csvMapping = csv.copy(confirmed = true), error = null)
    }

    // Any change by the user counts as reviewing the layout: they are looking at its preview.
    private fun updateCsvMapping(mapping: CsvMapping) {
        val csv = _uiState.value.csvMapping ?: return
        _uiState.value = _uiState.value.copy(csvMapping = csv.copy(mapping = mapping, confirmed = true), error = null)
        refreshCsvPreview()
    }

    /** Reads the CSV's header and first rows, then looks up the layout to use for the selected account. */
    private fun openCsv(content: String) {
        val file = CsvFileLayout.read(content)
        if (file == null) {
            _uiState.value = _uiState.value.copy(isImporting = false, error = "This CSV file is empty.", fileContent = null)
            return
        }
        resolveCsvLayout(file, content)
    }

    private fun resolveCsvLayout(file: CsvFileLayout, content: String) {
        csvJob?.cancel()
        _uiState.value = _uiState.value.copy(isImporting = true, error = null)
        csvJob = scope.launch {
            // A lookup that fails only costs the convenience: the user maps the columns by hand.
            val layouts = runCatching { csvLayoutRepository.getLayouts() }.getOrDefault(emptyList())
            ensureActive()
            val state = _uiState.value
            if (state.fileContent != content) return@launch
            val accounts = state.accounts.associateBy({ it.id }, { it.name })
            val resolved = CsvLayoutMatcher.resolve(file, state.selectedAccountId, layouts) { accounts[it] }
            _uiState.value = state.copy(csvMapping = resolved)
            refreshCsvPreview()
        }
    }

    /** Re-reads the whole file with the current mapping; with columns still unchosen there is nothing to show. */
    private fun refreshCsvPreview() {
        val state = _uiState.value
        val csv = state.csvMapping ?: return
        val content = state.fileContent ?: return
        csvJob?.cancel()
        val config = csv.mapping.toConfig(csv.file.hasHeader)
        if (config == null) {
            _uiState.value = state.copy(isImporting = false, previewTransactions = emptyList(), previewSkippedRows = 0)
            return
        }
        _uiState.value = state.copy(isImporting = true)
        csvJob = scope.launch {
            val result = importRepository.previewCsvFile(content, config)
            ensureActive()
            _uiState.value = result.fold(
                onSuccess = { parsed ->
                    _uiState.value.copy(
                        isImporting = false,
                        previewTransactions = parsed.transactions,
                        previewSkippedRows = parsed.skippedRows
                    )
                },
                onFailure = {
                    _uiState.value.copy(
                        isImporting = false,
                        previewTransactions = emptyList(),
                        error = com.financeapp.ui.error.ErrorMessages.describe(it, "Couldn't read this CSV file with these columns. Check the column choices.")
                    )
                }
            )
        }
    }

    /**
     * Previews the file named [fileName] (null when only its contents are known) before importing.
     * With [recognizeAccount], an OFX file's own account number then chooses the account.
     */
    fun previewFile(content: String, fileName: String? = null, recognizeAccount: Boolean = false) {
        val state = _uiState.value
        _uiState.value = state.copy(
            isImporting = true, error = null, fileContent = content, fileName = fileName, csvMapping = null,
            previewTransactions = emptyList(), previewInvestmentTransactions = emptyList(), previewSkippedRows = 0,
            previewAccountNumber = null, previewCurrency = null, previewSections = emptyList(), selectedSectionIndex = null
        )
        if (state.selectedFormat == ImportFormat.CSV) {
            openCsv(content)
            return
        }

        scope.launch {
            val result = when (state.selectedFormat) {
                ImportFormat.OFX_QFX -> importRepository.previewOfxFile(content)
                ImportFormat.QIF -> importRepository.previewQifFile(content)
                ImportFormat.CSV -> error("CSV is previewed through its column mapping")
            }

            if (result.isSuccess) {
                val parsed = result.getOrThrow()
                // A multi-account file previews nothing until the user picks one account's section.
                _uiState.value = _uiState.value.copy(
                    isImporting = false,
                    previewTransactions = parsed.transactions,
                    previewInvestmentTransactions = parsed.investmentTransactions,
                    previewSkippedRows = parsed.skippedRows,
                    previewAccountNumber = parsed.accountNumber,
                    previewCurrency = parsed.currency,
                    previewSections = parsed.sections,
                    selectedSectionIndex = null
                )
                val number = parsed.accountNumber
                if (recognizeAccount && number != null) accountForNumber(number)?.let { selectAccount(it) }
            } else {
                _uiState.value = _uiState.value.copy(
                    isImporting = false,
                    error = com.financeapp.ui.error.ErrorMessages.describe(result.exceptionOrNull(), "Couldn't preview this file. Check that it is a supported format (CSV, QIF or OFX) and try again.")
                )
            }
        }
    }

    /**
     * Previews a file dropped onto the window (TODO 5.3) in the format its extension names, like
     * choosing the format and then the file. One file at a time, into the account already selected,
     * and never while another import is under way.
     */
    fun previewDroppedFiles(files: List<File>) {
        val state = _uiState.value
        val file = files.singleOrNull()
        val format = file?.let { importFormatForFileName(it.name) }
        val rejection = when {
            state.isBusy -> "Finish the current import before dropping another file."
            file == null -> "Drop one file at a time."
            format == null -> "Can't import ${file.name}: drop an $IMPORT_FILE_TYPES file."
            state.selectedAccountId == null -> "Choose the account to import into, then drop the file again."
            else -> null
        }
        if (rejection != null || file == null || format == null) {
            _uiState.value = state.copy(error = rejection)
            return
        }

        openFile(file, format) { previewFile(it, file.name) }
    }

    /**
     * Previews a file from the watched folder (TODO 5.10). The account is the one its source goes to,
     * or none: never the one left selected by an earlier import, which may be another account's.
     */
    fun previewWatchedFile(file: File) {
        val state = _uiState.value
        val format = importFormatForFileName(file.name)
        if (state.isBusy || format == null) {
            val message = if (state.isBusy) "Finish the current import before opening another file."
                else "Can't import ${file.name}: it isn't an $IMPORT_FILE_TYPES file."
            _uiState.value = state.copy(error = message)
            return
        }
        if (state.fileContent != null) cancelPreview()
        _uiState.value = _uiState.value.copy(lastImportSummary = null)
        openFile(file, format) { content ->
            // An OFX file says which account it is for; for the others only the name can tell.
            val byName = if (format == ImportFormat.OFX_QFX) null else sourceKeyForFileName(file.name)?.let { knownAccountFor(it) }
            _uiState.value = _uiState.value.copy(selectedAccountId = byName)
            previewFile(content, file.name, recognizeAccount = true)
        }
    }

    // A lookup that fails only costs the convenience: the user picks the account.
    private suspend fun knownAccountFor(sourceKey: String): Long? =
        runCatching { importedFiles?.accountForSource(sourceKey) }.getOrNull()

    /** The account files with this account [number] were imported into, else the only one whose own number ends the same. */
    private suspend fun accountForNumber(number: String): Long? {
        sourceKeyForAccountNumber(number)?.let { knownAccountFor(it) }?.let { return it }
        val ending = number.filter { it.isLetterOrDigit() }.takeLast(4).takeIf { it.length == 4 } ?: return null
        return _uiState.value.accounts.filter { account ->
            account.isActive && account.accountNumber?.filter { it.isLetterOrDigit() }?.endsWith(ending, ignoreCase = true) == true
        }.singleOrNull()?.id
    }

    /** Remembers the file just imported from [state]. Failing to never fails the import, which is already stored. */
    private suspend fun rememberImportedFile(state: ImportUiState, accountId: Long, summary: ImportSummary) {
        val files = importedFiles ?: return
        val content = state.fileContent ?: return
        runCatching {
            files.recordImport(
                fingerprint = fileFingerprint(content),
                name = state.fileName,
                sourceKey = state.previewAccountNumber?.let(::sourceKeyForAccountNumber) ?: state.fileName?.let(::sourceKeyForFileName),
                accountId = accountId,
                section = state.selectedSectionIndex ?: 0,
                sections = state.previewSections.size.coerceAtLeast(1),
                refusedRows = summary.notApplied.size
            )
        }
    }

    /** Reads [file], then hands its text to [preview] with [format] selected. */
    private fun openFile(file: File, format: ImportFormat, preview: suspend (String) -> Unit) {
        _uiState.value = _uiState.value.copy(isImporting = true, error = null)
        scope.launch {
            val content = withContext(fileDispatcher) { runCatching { readImportFile(file) } }
            content.fold(
                onSuccess = {
                    selectFormat(format)
                    preview(it)
                },
                onFailure = {
                    _uiState.value = _uiState.value.copy(
                        isImporting = false,
                        error = "Couldn't read ${file.name}. ${com.financeapp.ui.error.ErrorMessages.describe(it, "Check that the file isn't open in another program and try again.")}"
                    )
                }
            )
        }
    }

    /** Picks which account's section of a multi-account file to preview and import. */
    fun selectSection(index: Int) {
        val state = _uiState.value
        val section = state.previewSections.getOrNull(index) ?: return
        _uiState.value = state.copy(
            selectedSectionIndex = index,
            previewTransactions = section.transactions,
            previewInvestmentTransactions = section.investmentTransactions,
            previewSkippedRows = section.skippedRows,
            previewAccountNumber = section.accountNumber,
            previewCurrency = section.currency
        )
    }

    // Re-preview the chosen file (a CSV keeps its column mapping)
    fun refreshPreview() {
        val content = _uiState.value.fileContent ?: return
        if (_uiState.value.csvMapping != null) refreshCsvPreview() else previewFile(content, _uiState.value.fileName)
    }

    // Import previewed transactions - initiates payee mapping flow (a brokerage statement has no payees)
    fun confirmImport() {
        if (_uiState.value.selectedAccountId == null) {
            _uiState.value = _uiState.value.copy(error = "Choose the account to import into.")
            return
        }
        // A statement in another currency is never imported: amounts would be counted as the account's (TODO 5.2).
        _uiState.value.currencyMismatchError?.let { message ->
            _uiState.value = _uiState.value.copy(error = message)
            return
        }
        // A CSV imports only with every required column chosen, and a layout borrowed from another
        // account only once the user has checked its preview and confirmed it.
        _uiState.value.csvMapping?.let { csv ->
            val missing = csv.mapping.missingFields
            val refusal = when {
                missing.isNotEmpty() -> "Choose the column for: ${missing.joinToString(", ") { it.label }}."
                !csv.confirmed -> "Check the preview, then confirm the column layout before importing."
                else -> null
            }
            if (refusal != null) {
                _uiState.value = _uiState.value.copy(error = refusal)
                return
            }
        }
        // An account's section can have both; the brokerage rows then follow the bank rows' payee review.
        if (_uiState.value.previewTransactions.isEmpty()) importInvestments() else startPayeeMapping()
    }

    /** Applies a previewed brokerage statement's trades, income and cash rows to the selected account (TODO 3.3). */
    private fun importInvestments() {
        val state = _uiState.value
        val accountId = state.selectedAccountId ?: return
        val rows = state.previewInvestmentTransactions
        if (rows.isEmpty()) return
        _uiState.value = state.copy(isImporting = true, error = null)

        scope.launch {
            val result = importRepository.importInvestmentTransactions(rows, accountId)
            result.onSuccess { rememberImportedFile(state, accountId, it) }
            _uiState.value = result.fold(
                onSuccess = { summary ->
                    _uiState.value.copy(
                        isImporting = false,
                        lastImportSummary = summary.copy(
                            totalInFile = summary.totalInFile + state.previewSkippedRows,
                            errors = summary.errors + state.previewSkippedRows
                        ),
                        previewTransactions = emptyList(),
                        previewInvestmentTransactions = emptyList(),
                        previewSkippedRows = 0,
                        previewAccountNumber = null,
                        previewSections = emptyList(),
                        selectedSectionIndex = null,
                        fileContent = null
                    )
                },
                onFailure = { _uiState.value.copy(isImporting = false, error = com.financeapp.ui.error.ErrorMessages.describe(it, "The import didn't finish. Nothing was lost; check the file and try again.")) }
            )
        }
    }

    // Start payee mapping flow
    fun startPayeeMapping() {
        val state = _uiState.value
        val transactions = state.previewTransactions

        if (transactions.isEmpty()) return

        _uiState.value = state.copy(
            payeeMappingStep = PayeeMappingStep.Analyzing,
            error = null
        )

        analysisJob?.cancel()
        analysisJob = scope.launch {
            val result = importRepository.analyzeImportPayees(transactions)
            // The user may have cancelled while the names were being analysed.
            ensureActive()
            if (_uiState.value.payeeMappingStep != PayeeMappingStep.Analyzing) return@launch

            if (result.isSuccess) {
                val resolutionResult = result.getOrThrow()

                // Build the prediction cascade for this batch (per-user model + cold start) and a
                // representative transaction per imported name to predict from. Any failure here
                // must never break the import, so the whole step is guarded.
                val predictor = runCatching {
                    categoryPredictionService.newBatch(_uiState.value.allCategories)
                }.getOrNull()
                val repByName = transactions
                    .filterNot { it.isCheck } // checks have no meaningful payee/category
                    .associateBy { it.name }

                // Layer 1 (alias/payee) category, falling back to the predictor only when null.
                val payeesById = _uiState.value.allPayees.associateBy { it.id }
                fun autoMappingFor(name: String, resolved: com.financeapp.domain.model.ResolvedAlias): PayeeMapping {
                    val payee = payeesById[resolved.payeeId]
                    var categoryId = resolved.preferredCategoryId ?: payee?.defaultCategoryId
                    var applyCategory = categoryId != null
                    if (categoryId == null && predictor != null) {
                        // Auto-resolved names never reach the review dialog, so only a confident
                        // (auto-apply) prediction may be applied; weaker guesses are dropped.
                        val rep = repByName[name]
                        if (rep != null) {
                            val prediction = runCatching {
                                predictor.predict(PredictionInput(rep.name, rep.sic, rep.amount))
                            }.getOrNull()
                            val fill = categoryPredictionService.fillFor(prediction, allowSuggestions = false)
                            categoryId = fill.categoryId
                            applyCategory = fill.applyCategory
                        }
                    }
                    return PayeeMapping(
                        importedName = name,
                        resolvedPayeeId = resolved.payeeId,
                        createNew = false,
                        categoryId = categoryId,
                        applyCategory = applyCategory,
                        rememberMapping = false
                    )
                }

                if (resolutionResult.needsReview.isEmpty()) {
                    // No payees need review - import directly with auto-resolved mappings
                    val autoMappings = resolutionResult.autoResolved
                        .mapValues { (name, resolved) -> autoMappingFor(name, resolved) }

                    importWithMappings(autoMappings)
                } else {
                    // Has payees needing review - show mapping dialog (sorted in repository).
                    // Surface a pre-fillable category suggestion per reviewed payee (excluding the
                    // weak amount-sign default, which should never become a sticky pre-selection).
                    val suggestions = if (predictor == null) emptyMap() else
                        resolutionResult.needsReview.mapNotNull { unresolved ->
                            val rep = repByName[unresolved.importedName] ?: return@mapNotNull null
                            val prediction = runCatching {
                                predictor.predict(PredictionInput(rep.name, rep.sic, rep.amount))
                            }.getOrNull() ?: return@mapNotNull null
                            if (prediction.source == PredictionSource.AMOUNT_SIGN) return@mapNotNull null
                            unresolved.importedName to CategorySuggestion(
                                categoryId = prediction.categoryId,
                                autoApply = prediction.autoApply,
                                reason = prediction.reason
                            )
                        }.toMap()

                    // Reset temp ID counter for new import session
                    nextTempPayeeId = -1L
                    _uiState.value = _uiState.value.copy(
                        payeeMappingStep = PayeeMappingStep.Reviewing,
                        unresolvedPayees = resolutionResult.needsReview,
                        currentPayeeIndex = 0,
                        payeeMappings = resolutionResult.autoResolved
                            .mapValues { (name, resolved) -> autoMappingFor(name, resolved) }
                            .toMutableMap(),
                        categorySuggestions = suggestions,
                        recentlyCreatedPayees = emptyList(), // Reset for new import session
                        similarRecentlyCreated = emptyList() // Will be empty for first payee
                    )
                }
            } else {
                _uiState.value = _uiState.value.copy(
                    payeeMappingStep = PayeeMappingStep.None,
                    error = com.financeapp.ui.error.ErrorMessages.describe(result.exceptionOrNull(), "Couldn't analyze the payees in this file. Go back and try the import again.")
                )
            }
        }
    }

    // Navigation methods
    fun nextPayee() {
        val state = _uiState.value
        if (state.currentPayeeIndex < state.unresolvedPayees.size - 1) {
            val newIndex = state.currentPayeeIndex + 1
            _uiState.value = state.copy(
                currentPayeeIndex = newIndex,
                similarRecentlyCreated = computeSimilarRecentlyCreated(newIndex)
            )
        } else {
            // Last payee - proceed to import
            confirmMappingsAndImport()
        }
    }

    fun previousPayee() {
        val state = _uiState.value
        if (state.currentPayeeIndex > 0) {
            val newIndex = state.currentPayeeIndex - 1
            _uiState.value = state.copy(
                currentPayeeIndex = newIndex,
                similarRecentlyCreated = computeSimilarRecentlyCreated(newIndex)
            )
        }
    }

    /**
     * Compute similar recently created payees for the payee at the given index
     * Uses the proper PayeeMatcher algorithm for consistent matching
     */
    private fun computeSimilarRecentlyCreated(payeeIndex: Int): List<Payee> {
        val state = _uiState.value
        val currentPayee = state.unresolvedPayees.getOrNull(payeeIndex) ?: return emptyList()

        if (state.recentlyCreatedPayees.isEmpty()) {
            return emptyList()
        }

        // Use PayeeMatcher to find similar recently created payees
        // This uses the same Jaro-Winkler + token matching logic as database matches
        val matches = payeeMatcher.findSimilarPayees(
            importedName = currentPayee.importedName,
            existingPayees = state.recentlyCreatedPayees,
            threshold = 0.75
        )

        return matches.map { it.payee }
    }

    /**
     * Keeps [importedName] as the payee's name, for a skipped name. When a payee of that name
     * exists its rows go to it, with its default category.
     */
    private fun ownNameMapping(importedName: String): PayeeMapping {
        val key = payeeNameKey(clipPayeeName(importedName))
        val categoryId = _uiState.value.allPayees.find { payeeNameKey(it.name) == key }?.defaultCategoryId
        return PayeeMapping(
            importedName = importedName,
            resolvedPayeeId = null,
            createNew = true,
            newPayeeName = importedName,
            categoryId = categoryId,
            applyCategory = categoryId != null,
            rememberMapping = false
        )
    }

    fun skipPayee() {
        // Skip current payee - use original name
        val state = _uiState.value
        val currentPayee = state.unresolvedPayees.getOrNull(state.currentPayeeIndex) ?: return

        val updatedMappings = state.payeeMappings.toMutableMap()

        updatedMappings[currentPayee.importedName] = ownNameMapping(currentPayee.importedName)

        _uiState.value = state.copy(payeeMappings = updatedMappings)
        nextPayee()
    }

    fun skipAllPayees() {
        // Skip all remaining unresolved payees - use original names
        val state = _uiState.value
        val updatedMappings = state.payeeMappings.toMutableMap()

        for (payee in state.unresolvedPayees) {
            if (payee.importedName !in updatedMappings) {
                updatedMappings[payee.importedName] = ownNameMapping(payee.importedName)
            }
        }

        _uiState.value = state.copy(payeeMappings = updatedMappings)
        confirmMappingsAndImport()
    }

    // Resolution methods
    fun mapToExistingPayee(payeeId: Long, categoryId: Long?, tagIds: List<Long>, remember: Boolean) {
        val state = _uiState.value
        val currentPayee = state.unresolvedPayees.getOrNull(state.currentPayeeIndex) ?: return

        val updatedMappings = state.payeeMappings.toMutableMap()

        // Check if this is a recently created payee (negative temp ID)
        if (payeeId < 0) {
            // This is a recently created payee - find its name and create a new mapping to that name
            val recentPayee = state.recentlyCreatedPayees.find { it.id == payeeId }
            if (recentPayee != null) {
                // Use provided category, or fall back to the recently created payee's default category
                val effectiveCategoryId = categoryId ?: recentPayee.defaultCategoryId
                // Map to the same name as the recently created payee
                updatedMappings[currentPayee.importedName] = PayeeMapping(
                    importedName = currentPayee.importedName,
                    resolvedPayeeId = null,
                    createNew = true,
                    newPayeeName = recentPayee.name,
                    categoryId = effectiveCategoryId,
                    tagIds = tagIds,
                    applyCategory = effectiveCategoryId != null,
                    rememberMapping = remember
                )
            }
        } else {
            // Regular existing payee from database
            // Use provided category, or fall back to the payee's default category
            val existingPayee = state.allPayees.find { it.id == payeeId }
            val effectiveCategoryId = categoryId ?: existingPayee?.defaultCategoryId
            updatedMappings[currentPayee.importedName] = PayeeMapping(
                importedName = currentPayee.importedName,
                resolvedPayeeId = payeeId,
                createNew = false,
                categoryId = effectiveCategoryId,
                tagIds = tagIds,
                applyCategory = effectiveCategoryId != null,
                rememberMapping = remember
            )
        }

        _uiState.value = state.copy(payeeMappings = updatedMappings)
    }

    fun createNewPayee(name: String, categoryId: Long?, tagIds: List<Long>, remember: Boolean) {
        val state = _uiState.value
        val currentPayee = state.unresolvedPayees.getOrNull(state.currentPayeeIndex) ?: return


        val updatedMappings = state.payeeMappings.toMutableMap()

        // Create mapping for this payee name
        updatedMappings[currentPayee.importedName] = PayeeMapping(
            importedName = currentPayee.importedName,
            resolvedPayeeId = null,
            createNew = true,
            newPayeeName = name,
            categoryId = categoryId,
            tagIds = tagIds,
            applyCategory = categoryId != null,
            rememberMapping = remember
        )

        // Track this as a "recently created" payee (for suggesting to future payees)
        // Use a temporary ID (negative to distinguish from real IDs)
        val tempId = nextTempPayeeId--
        val newPayee = Payee(
            id = tempId,
            name = name,
            defaultCategoryId = categoryId
        )


        _uiState.value = state.copy(
            payeeMappings = updatedMappings,
            recentlyCreatedPayees = state.recentlyCreatedPayees + newPayee
        )
    }

    // Final import with all mappings
    fun confirmMappingsAndImport() {
        val state = _uiState.value
        importWithMappings(state.payeeMappings)
    }

    private fun importWithMappings(mappings: Map<String, PayeeMapping>) {
        val state = _uiState.value
        val accountId = state.selectedAccountId ?: return
        val transactions = state.previewTransactions
        val investments = state.previewInvestmentTransactions
        val csv = state.csvMapping

        _uiState.value = state.copy(
            payeeMappingStep = PayeeMappingStep.Importing,
            error = null
        )

        scope.launch {
            // If the brokerage rows fail after the bank rows are stored, the preview stays open and
            // importing again finds the bank rows as duplicates.
            val result = importRepository.importWithMappings(transactions, accountId, mappings).mapCatching { bank ->
                if (investments.isEmpty()) bank
                else bank + importRepository.importInvestmentTransactions(investments, accountId).getOrThrow()
            }

            if (result.isSuccess) {
                rememberImportedFile(state, accountId, result.getOrThrow())
                // The CSV layout used is remembered for this account and these headers. Failing to save
                // it never fails the import, which is already stored.
                if (csv != null) {
                    CsvLayoutMatcher.toSaved(csv.mapping, csv.file, accountId, kotlin.time.Clock.System.now().toEpochMilliseconds())
                        ?.let { layout -> runCatching { csvLayoutRepository.saveLayout(layout) } }
                }
                nextTempPayeeId = -1L
                // Transactions (and their categories) just changed — drop the cached model so the
                // next import retrains and the learned model keeps improving.
                categoryPredictionService.invalidate()
                _uiState.value = _uiState.value.copy(
                    payeeMappingStep = PayeeMappingStep.None,
                    isImporting = false,
                    lastImportSummary = result.getOrNull()?.let {
                        it.copy(totalInFile = it.totalInFile + state.previewSkippedRows, errors = it.errors + state.previewSkippedRows)
                    },
                    previewTransactions = emptyList(),
                    previewInvestmentTransactions = emptyList(),
                    previewSkippedRows = 0,
                    previewAccountNumber = null,
                    previewSections = emptyList(),
                    selectedSectionIndex = null,
                    fileContent = null,
                    csvMapping = null,
                    unresolvedPayees = emptyList(),
                    currentPayeeIndex = 0,
                    payeeMappings = emptyMap(),
                    categorySuggestions = emptyMap(),
                    recentlyCreatedPayees = emptyList()
                )
            } else {
                nextTempPayeeId = -1L
                _uiState.value = _uiState.value.copy(
                    payeeMappingStep = PayeeMappingStep.None,
                    isImporting = false,
                    error = com.financeapp.ui.error.ErrorMessages.describe(result.exceptionOrNull(), "The import didn't finish. Nothing was lost; check the file and try again."),
                    recentlyCreatedPayees = emptyList()
                )
            }
        }
    }

    // Cancel mapping and return to preview
    fun cancelMapping() {
        analysisJob?.cancel()
        analysisJob = null
        nextTempPayeeId = -1L
        _uiState.value = _uiState.value.copy(
            payeeMappingStep = PayeeMappingStep.None,
            unresolvedPayees = emptyList(),
            currentPayeeIndex = 0,
            payeeMappings = emptyMap(),
            categorySuggestions = emptyMap(),
            recentlyCreatedPayees = emptyList()
        )
    }

    // Legacy direct import (skip preview)
    fun importFile(content: String) {
        val state = _uiState.value
        val accountId = state.selectedAccountId ?: return

        _uiState.value = state.copy(isImporting = true, error = null)

        scope.launch {
            val result = when (state.selectedFormat) {
                ImportFormat.OFX_QFX -> importRepository.importOfxFile(content, accountId)
                ImportFormat.QIF -> importRepository.importQifFile(content, accountId)
                ImportFormat.CSV -> {
                    // No preview: only columns recognised by their header names are used.
                    val file = CsvFileLayout.read(content)
                    val config = file?.let { CsvLayoutMatcher.suggest(it, recent = null).toConfig(it.hasHeader) }
                    when {
                        file == null -> Result.failure(ImportError.ParseError("Empty CSV file"))
                        config == null -> Result.failure(ImportError.InvalidData(
                            "Couldn't tell which columns hold the date, description and amount. Preview the file to choose them."
                        ))
                        else -> importRepository.importCsvFile(content, accountId, config)
                    }
                }
            }

            if (result.isSuccess) {
                _uiState.value = _uiState.value.copy(
                    isImporting = false,
                    lastImportSummary = result.getOrNull()
                )
            } else {
                _uiState.value = _uiState.value.copy(
                    isImporting = false,
                    error = com.financeapp.ui.error.ErrorMessages.describe(result.exceptionOrNull(), "The import didn't finish. Nothing was lost; check the file and try again.")
                )
            }
        }
    }

    fun cancelPreview() {
        csvJob?.cancel()
        csvJob = null
        _uiState.value = _uiState.value.copy(
            isImporting = if (_uiState.value.csvMapping != null) false else _uiState.value.isImporting,
            csvMapping = null,
            previewTransactions = emptyList(),
            previewInvestmentTransactions = emptyList(),
            previewSkippedRows = 0,
            previewAccountNumber = null,
            previewSections = emptyList(),
            selectedSectionIndex = null,
            fileContent = null
        )
    }

    fun clearResult() {
        _uiState.value = _uiState.value.copy(
            lastImportSummary = null,
            error = null
        )
    }
}

data class ImportUiState(
    val accounts: List<Account> = emptyList(),
    val selectedAccountId: Long? = null,
    val selectedFormat: ImportFormat = ImportFormat.OFX_QFX,
    val isImporting: Boolean = false,
    val lastImportSummary: ImportSummary? = null,
    val error: String? = null,
    val previewTransactions: List<ImportedTransaction> = emptyList(),
    // Rows of a brokerage statement (OFX INVSTMTRS), imported as trades instead of register rows (TODO 3.3).
    val previewInvestmentTransactions: List<ImportedInvestmentTransaction> = emptyList(),
    // Records in the previewed file that couldn't be read; shown before import and counted as
    // errors in the resulting summary so nothing is dropped silently.
    val previewSkippedRows: Int = 0,
    // The previewed file's own account number (OFX ACCTID), checked against the target account.
    val previewAccountNumber: String? = null,
    // The previewed file's currency (OFX CURDEF), checked against the target account's (TODO 5.2).
    val previewCurrency: String? = null,
    // Set when the file holds several accounts: the user picks one with selectSection().
    val previewSections: List<ImportSection> = emptyList(),
    val selectedSectionIndex: Int? = null,
    val fileContent: String? = null,
    // The previewed file's name, when it came from a drop or the watched folder.
    val fileName: String? = null,
    // Set while a CSV file is open: its columns, the chosen mapping and where that mapping came from.
    val csvMapping: CsvMappingState? = null,
    // Payee mapping fields
    val payeeMappingStep: PayeeMappingStep = PayeeMappingStep.None,
    val unresolvedPayees: List<UnresolvedPayee> = emptyList(),
    val currentPayeeIndex: Int = 0,
    val payeeMappings: Map<String, PayeeMapping> = emptyMap(),
    // Predicted category suggestions for payees under review, keyed by imported name. The dialog
    // pre-selects these and shows the reason; the user confirms or changes them.
    val categorySuggestions: Map<String, CategorySuggestion> = emptyMap(),
    val allPayees: List<Payee> = emptyList(),
    val allCategories: List<Category> = emptyList(),
    val allTags: List<Tag> = emptyList(),
    val recentlyCreatedPayees: List<Payee> = emptyList(), // Track payees created during this import session
    val similarRecentlyCreated: List<Payee> = emptyList() // Similar recently created payees for current UnresolvedPayee
) {
    /** True while a file is being read or imported, or its payees are under review: no other file can be opened. */
    val isBusy: Boolean get() = isImporting || payeeMappingStep != PayeeMappingStep.None

    /**
     * A warning when the file's account number doesn't end like the target account's stored
     * number (compared on the last four letters/digits, since stored numbers are often masked).
     * Null when either number is unknown.
     */
    /**
     * Set when the previewed statement is in a different currency than the target account. The app
     * keeps one currency and has no exchange rates (TODO 5.2), so such a file can't be imported.
     */
    val currencyMismatchError: String?
        get() {
            val target = accounts.find { it.id == selectedAccountId } ?: return null
            return currencyMismatchMessage(previewCurrency, target.name, target.currency)
        }

    val accountMismatchWarning: String?
        get() {
            val fileNumber = previewAccountNumber?.filter { it.isLetterOrDigit() }?.ifEmpty { null } ?: return null
            val target = accounts.find { it.id == selectedAccountId } ?: return null
            val stored = target.accountNumber?.filter { it.isLetterOrDigit() }?.ifEmpty { null } ?: return null
            val n = minOf(4, fileNumber.length, stored.length)
            if (fileNumber.takeLast(n).equals(stored.takeLast(n), ignoreCase = true)) return null
            return "This file is for account ending ${fileNumber.takeLast(4)}, but ${target.name} is account " +
                "ending ${stored.takeLast(4)}. Make sure you picked the right account before importing."
        }
}

/**
 * A predicted category for an imported payee, surfaced in the review dialog. [autoApply] marks a
 * prediction confident enough to have been applied without review; [reason] is the human-readable
 * explanation shown to the user.
 */
data class CategorySuggestion(
    val categoryId: Long,
    val autoApply: Boolean,
    val reason: String
)

enum class ImportFormat(val displayName: String) {
    OFX_QFX("OFX/QFX (Standard)"),
    QIF("QIF (Quicken)"),
    // Columns are chosen from the file's own header row and remembered per account.
    CSV("CSV (choose columns)")
}

enum class PayeeMappingStep {
    None,       // Not in mapping flow
    Analyzing,  // Running payee analysis
    Reviewing,  // User reviewing mappings
    Importing   // Final import in progress
}
