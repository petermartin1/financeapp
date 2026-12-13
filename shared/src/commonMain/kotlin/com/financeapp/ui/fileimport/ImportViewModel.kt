package com.financeapp.ui.fileimport

import com.financeapp.ui.supervisedViewModelScope

import com.financeapp.data.fileimport.CsvImportConfig
import com.financeapp.data.fileimport.CsvPresets
import com.financeapp.data.fileimport.DateFormat
import com.financeapp.data.fileimport.ImportedTransaction
import com.financeapp.data.fileimport.ImportSection
import com.financeapp.data.fileimport.ImportRepository
import com.financeapp.data.fileimport.ImportSummary
import com.financeapp.data.fileimport.currencyMismatchMessage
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
    // Where dropped files are read; tests pass their own dispatcher.
    private val fileDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = supervisedViewModelScope()

    private val _uiState = MutableStateFlow(ImportUiState())
    val uiState: StateFlow<ImportUiState> = _uiState.asStateFlow()

    // Counter for generating unique temporary payee IDs (negative to distinguish from real IDs)
    // Uses monotonically decreasing values to avoid collisions even if payees are removed
    private var nextTempPayeeId = -1L

    // The running payee analysis, kept so cancelMapping() can stop it before it goes on to import.
    private var analysisJob: Job? = null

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
        _uiState.value = _uiState.value.copy(selectedAccountId = accountId)
    }

    fun selectFormat(format: ImportFormat) {
        _uiState.value = _uiState.value.copy(selectedFormat = format)
    }

    fun updateCsvConfig(config: CsvImportConfig) {
        _uiState.value = _uiState.value.copy(csvConfig = config)
    }

    // Preview file before importing
    fun previewFile(content: String) {
        val state = _uiState.value
        _uiState.value = state.copy(isImporting = true, error = null, fileContent = content)

        scope.launch {
            val result = when (state.selectedFormat) {
                ImportFormat.OFX_QFX -> importRepository.previewOfxFile(content)
                ImportFormat.QIF -> importRepository.previewQifFile(content)
                ImportFormat.CSV_CHASE -> importRepository.previewCsvFile(content, CsvPresets.CHASE_CREDIT)
                ImportFormat.CSV_CITI -> importRepository.previewCsvFile(content, CsvPresets.CITI_CREDIT)
                ImportFormat.CSV_GENERIC -> importRepository.previewCsvFile(content, CsvPresets.GENERIC)
                ImportFormat.CSV_CUSTOM -> importRepository.previewCsvFile(content, state.csvConfig)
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
        val format = file?.let { importFormatForFileName(it.name, state.selectedFormat) }
        val rejection = when {
            state.isImporting || state.payeeMappingStep != PayeeMappingStep.None ->
                "Finish the current import before dropping another file."
            file == null -> "Drop one file at a time."
            format == null -> "Can't import ${file.name}: drop an $IMPORT_FILE_TYPES file."
            state.selectedAccountId == null -> "Choose the account to import into, then drop the file again."
            else -> null
        }
        if (rejection != null || file == null || format == null) {
            _uiState.value = state.copy(error = rejection)
            return
        }

        _uiState.value = state.copy(isImporting = true, error = null)
        scope.launch {
            val content = withContext(fileDispatcher) { runCatching { readImportFile(file) } }
            content.fold(
                onSuccess = {
                    selectFormat(format)
                    previewFile(it)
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

    // Re-preview with updated CSV config
    fun refreshPreview() {
        val content = _uiState.value.fileContent ?: return
        previewFile(content)
    }

    // Import previewed transactions - initiates payee mapping flow (a brokerage statement has no payees)
    fun confirmImport() {
        // A statement in another currency is never imported: amounts would be counted as the account's (TODO 5.2).
        _uiState.value.currencyMismatchError?.let { message ->
            _uiState.value = _uiState.value.copy(error = message)
            return
        }
        if (_uiState.value.previewInvestmentTransactions.isNotEmpty()) importInvestments() else startPayeeMapping()
    }

    /** Applies a previewed brokerage statement's trades, income and cash rows to the selected account (TODO 3.3). */
    private fun importInvestments() {
        val state = _uiState.value
        val accountId = state.selectedAccountId ?: return
        val rows = state.previewInvestmentTransactions
        _uiState.value = state.copy(isImporting = true, error = null)

        scope.launch {
            val result = importRepository.importInvestmentTransactions(rows, accountId)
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

    fun skipPayee() {
        // Skip current payee - use original name
        val state = _uiState.value
        val currentPayee = state.unresolvedPayees.getOrNull(state.currentPayeeIndex) ?: return

        val updatedMappings = state.payeeMappings.toMutableMap()

        // Create mapping to keep its original name
        updatedMappings[currentPayee.importedName] = PayeeMapping(
            importedName = currentPayee.importedName,
            resolvedPayeeId = null,
            createNew = true,
            newPayeeName = currentPayee.importedName,
            rememberMapping = false
        )

        _uiState.value = state.copy(payeeMappings = updatedMappings)
        nextPayee()
    }

    fun skipAllPayees() {
        // Skip all remaining unresolved payees - use original names
        val state = _uiState.value
        val updatedMappings = state.payeeMappings.toMutableMap()

        for (payee in state.unresolvedPayees) {
            if (payee.importedName !in updatedMappings) {
                updatedMappings[payee.importedName] = PayeeMapping(
                    importedName = payee.importedName,
                    resolvedPayeeId = null,
                    createNew = true,
                    newPayeeName = payee.importedName,
                    rememberMapping = false
                )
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

        _uiState.value = state.copy(
            payeeMappingStep = PayeeMappingStep.Importing,
            error = null
        )

        scope.launch {
            val result = importRepository.importWithMappings(transactions, accountId, mappings)

            if (result.isSuccess) {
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
                    previewSkippedRows = 0,
                    previewAccountNumber = null,
                    previewSections = emptyList(),
                    selectedSectionIndex = null,
                    fileContent = null,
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
                ImportFormat.CSV_CHASE -> importRepository.importCsvFile(content, accountId, CsvPresets.CHASE_CREDIT)
                ImportFormat.CSV_CITI -> importRepository.importCsvFile(content, accountId, CsvPresets.CITI_CREDIT)
                ImportFormat.CSV_GENERIC -> importRepository.importCsvFile(content, accountId, CsvPresets.GENERIC)
                ImportFormat.CSV_CUSTOM -> importRepository.importCsvFile(content, accountId, state.csvConfig)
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
        _uiState.value = _uiState.value.copy(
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
    val csvConfig: CsvImportConfig = CsvImportConfig(
        headerRows = 1,
        dateColumn = 0,
        amountColumn = 1,
        descriptionColumn = 2,
        memoColumn = null,
        dateFormat = DateFormat.MM_DD_YYYY,
        invertAmount = false
    ),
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
    CSV_CHASE("CSV (Chase Credit Card)"),
    CSV_CITI("CSV (Citibank Credit Card)"),
    CSV_GENERIC("CSV (Generic)"),
    CSV_CUSTOM("CSV (Custom Mapping)")
}

enum class PayeeMappingStep {
    None,       // Not in mapping flow
    Analyzing,  // Running payee analysis
    Reviewing,  // User reviewing mappings
    Importing   // Final import in progress
}
