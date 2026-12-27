package com.financeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.financeapp.ui.AppViewModel
import com.financeapp.ui.accounts.AccountsScreen
import com.financeapp.ui.categories.CategoriesScreen
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import com.financeapp.ui.fileimport.ImportDropTarget
import com.financeapp.ui.fileimport.ImportScreen
import com.financeapp.ui.fileimport.ImportViewModel
import com.financeapp.ui.fileimport.PayeeMappingStep
import com.financeapp.ui.fileimport.WatchedFilesNotice
import com.financeapp.ui.fileimport.WatchedFolderViewModel
import com.financeapp.ui.reconcile.ReconcileScreen
import com.financeapp.ui.reconcile.ReconcileStartDialog
import com.financeapp.ui.reconcile.ReconcileViewModel
import com.financeapp.ui.scheduled.ScheduledScreen
import com.financeapp.ui.subscriptions.SubscriptionViewModel
import com.financeapp.ui.subscriptions.SubscriptionsScreen
import com.financeapp.ui.goals.GoalsViewModel
import com.financeapp.ui.goals.GoalsScreen
import com.financeapp.ui.scheduled.ScheduledViewModel
import com.financeapp.ui.forecast.ForecastViewModel
import com.financeapp.ui.budget.BudgetScreen
import com.financeapp.ui.budget.BudgetViewModel
import com.financeapp.ui.reports.ReportsScreen
import com.financeapp.ui.reports.ReportsViewModel
import com.financeapp.ui.backup.BackupScreen
import com.financeapp.ui.backup.BackupViewModel
import com.financeapp.ui.payees.PayeeManagementScreen
import com.financeapp.ui.payees.PayeeManagementViewModel
import com.financeapp.ui.investments.InvestmentScreen
import com.financeapp.ui.investments.InvestmentViewModel
import com.financeapp.ui.investments.PerformanceTabViewModel
import com.financeapp.ui.tags.TagsScreen
import com.financeapp.ui.tags.TagsViewModel
import com.financeapp.ui.settings.SettingsScreen
import com.financeapp.ui.dashboard.DashboardScreen
import com.financeapp.ui.dashboard.DashboardViewModel
import com.financeapp.ui.dashboard.DashboardCustomizeDialog
import com.financeapp.domain.model.TransactionTemplate
import com.financeapp.ui.templates.TemplateAccountDialog
import com.financeapp.ui.templates.TemplatesScreen
import com.financeapp.ui.templates.TemplatesViewModel
import com.financeapp.ui.accounts.AccountsViewModel
import com.financeapp.ui.categories.CategoriesViewModel
import com.financeapp.ui.VaultViewModel
import com.financeapp.ui.VaultGate
import com.financeapp.ui.lock.VaultSetupScreen
import com.financeapp.ui.lock.VaultMigrateScreen
import com.financeapp.ui.lock.VaultUnlockScreen
import com.financeapp.ui.lock.RecoveryKeyDialog
import com.financeapp.ui.transactions.TransactionPrefill
import com.financeapp.ui.transactions.TransactionsScreen
import com.financeapp.ui.transactions.TransactionsViewModel
import com.financeapp.ui.theme.FinanceAppTheme
import com.financeapp.ui.theme.ThemeMode
import com.financeapp.ui.navigation.AppNavigationRail
import com.financeapp.ui.search.SearchViewModel
import com.financeapp.ui.search.GlobalSearchDialog
import com.financeapp.ui.error.AppErrorBus
import org.koin.compose.koinInject

/**
 * [onRequestExit] quits the app the same way closing the window does (used to finish a restore).
 * [startupNotice] is a problem found before the window opened, shown over whatever screen is first.
 */
@Composable
fun App(onRequestExit: () -> Unit = {}, startupNotice: com.financeapp.ui.StartupNotice? = null) {
    val vaultViewModel: VaultViewModel = koinInject()
    val gate by vaultViewModel.gate.collectAsState()
    val recoveryToShow by vaultViewModel.recoveryToShow.collectAsState()
    val vaultError by vaultViewModel.error.collectAsState()

    FinanceAppTheme(themeMode = ThemeMode.SYSTEM) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                startupNotice?.let { com.financeapp.ui.StartupNoticeDialog(it, onRequestExit) }
                if (startupNotice !is com.financeapp.ui.StartupNotice.CannotOpen) when (gate) {
                    VaultGate.Loading -> Box(
                        Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        // A failure before unlock (unreadable vault or key store) is shown here;
                        // the app-wide error bus only runs after unlock.
                        val message = vaultError
                        if (message == null) {
                            CircularProgressIndicator()
                        } else {
                            Text(
                                message,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(32.dp)
                            )
                        }
                    }
                    VaultGate.Setup -> VaultSetupScreen(
                        vaultViewModel::checkStrength,
                        error = vaultError,
                        onCreate = vaultViewModel::setUp
                    )
                    VaultGate.Migrate -> VaultMigrateScreen(
                        vaultViewModel::checkStrength,
                        error = vaultError,
                        onMigrate = vaultViewModel::migrate
                    )
                    VaultGate.Locked -> VaultUnlockScreen(
                        vaultError,
                        vaultViewModel::unlock,
                        vaultViewModel::unlockWithRecovery
                    )
                    // First DB touch is deferred to UnlockedApp(), which is only composed once Unlocked.
                    VaultGate.Unlocked -> UnlockedApp(onRequestExit)
                }
                recoveryToShow?.let { RecoveryKeyDialog(it, vaultViewModel::dismissRecovery) }
            }
        }
    }
}

@Composable
private fun UnlockedApp(onRequestExit: () -> Unit) {
    val appViewModel: AppViewModel = koinInject()   // first DB touch happens here, post-unlock
    val vaultViewModel: VaultViewModel = koinInject()
    LaunchedEffect(Unit) { appViewModel.startPostUnlock() }
    // Idle auto-lock monitor, scoped to the unlocked UI so it is cancelled on lock/dispose
    // (and never runs in unit tests that construct the view model directly).
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            vaultViewModel.checkAutoLock()
        }
    }
    // Keyboard and mouse use in any window counts as activity for the idle timer, dialogs included.
    DisposableEffect(vaultViewModel) {
        val stop = com.financeapp.ui.watchUserActivity(vaultViewModel::noteActivity)
        onDispose { stop() }
    }
    val themeMode by appViewModel.themeMode.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    // Surface background-work failures routed through the shared error bus (N6 / R16 / R28).
    LaunchedEffect(Unit) {
        AppErrorBus.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    FinanceAppTheme(themeMode = themeMode) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(
                modifier = Modifier.fillMaxSize()
            ) {
                MainContent(onRequestExit)
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }
}

enum class Screen {
    DASHBOARD, ACCOUNTS, TRANSACTIONS, CATEGORIES, IMPORT, RECONCILE, SCHEDULED, SUBSCRIPTIONS, GOALS, BUDGET, REPORTS, BACKUP, PAYEES, INVESTMENTS, TAGS, TEMPLATES, SETTINGS
}

@Composable
private fun MainContent(onRequestExit: () -> Unit) {
    var currentScreen by remember { mutableStateOf(Screen.ACCOUNTS) }
    var navigationStack by remember { mutableStateOf(listOf<Screen>()) }
    var selectedAccountId by remember { mutableStateOf<Long?>(null) }
    val transactionsViewModel: TransactionsViewModel = koinInject()
    val importViewModel: ImportViewModel = koinInject()
    val reconcileViewModel: ReconcileViewModel = koinInject()
    val scheduledViewModel: ScheduledViewModel = koinInject()
    val forecastViewModel: ForecastViewModel = koinInject()
    val subscriptionViewModel: SubscriptionViewModel = koinInject()
    val goalsViewModel: GoalsViewModel = koinInject()
    val budgetViewModel: BudgetViewModel = koinInject()
    val reportsViewModel: ReportsViewModel = koinInject()
    val backupViewModel: BackupViewModel = koinInject()
    val payeeManagementViewModel: PayeeManagementViewModel = koinInject()
    val investmentViewModel: InvestmentViewModel = koinInject()
    val performanceTabViewModel: PerformanceTabViewModel = koinInject()
    val tagsViewModel: TagsViewModel = koinInject()
    val accountsViewModel: AccountsViewModel = koinInject()
    val categoriesViewModel: CategoriesViewModel = koinInject()
    val autoCategorizeViewModel: com.financeapp.ui.categories.AutoCategorizeViewModel = koinInject()
    val dashboardViewModel: DashboardViewModel = koinInject()
    val alertsViewModel: com.financeapp.ui.alerts.AlertsViewModel = koinInject()
    val templatesViewModel: TemplatesViewModel = koinInject()
    val appViewModel: AppViewModel = koinInject()
    val searchViewModel: SearchViewModel = koinInject()
    var selectedAccountName by remember { mutableStateOf("") }
    var showReconcileDialog by remember { mutableStateOf(false) }
    // Set by "Use" on a template; the register opens Add Transaction pre-filled with it, then clears it.
    var pendingTemplatePrefill by remember { mutableStateOf<TransactionPrefill?>(null) }
    // An any-account template being used with no register to go to: ask for the account.
    var templateNeedingAccount by remember { mutableStateOf<TransactionTemplate?>(null) }
    var showDashboardCustomize by remember { mutableStateOf(false) }
    var showGlobalSearch by remember { mutableStateOf(false) }

    val vaultViewModel: VaultViewModel = koinInject()
    val accountsState by accountsViewModel.uiState.collectAsState()
    val categoriesState by categoriesViewModel.uiState.collectAsState()
    val themeMode by appViewModel.themeMode.collectAsState()
    val importState by importViewModel.uiState.collectAsState()

    // These are created anew each time the vault unlocks, so their loaders must stop when it locks.
    DisposableEffect(Unit) {
        onDispose {
            reconcileViewModel.cleanup()
            budgetViewModel.cleanup()
            payeeManagementViewModel.cleanup()
            searchViewModel.cleanup()
        }
    }

    // While an import is in flight — especially its interactive payee-review dialog, which runs in
    // a separate window and produces no main-window pointer activity — suspend the idle auto-lock
    // so the vault isn't pulled out from under the user mid-import (bouncing them to the unlock
    // screen and losing their in-progress mappings).
    val importActive = importState.payeeMappingStep != PayeeMappingStep.None || importState.isImporting
    DisposableEffect(importActive) {
        if (importActive) vaultViewModel.beginBusy()
        onDispose { if (importActive) vaultViewModel.endBusy() }
    }

    // Auto-categorize (TODO 5.1): only scanning/applying holds off the idle auto-lock; an open
    // review does not, and it is dismissed when the vault locks.
    LaunchedEffect(autoCategorizeViewModel, vaultViewModel) {
        com.financeapp.ui.categories.linkAutoCategorizeToVault(autoCategorizeViewModel, vaultViewModel)
    }

    // Navigation functions
    val navigateTo = { screen: Screen ->
        if (currentScreen != screen) {
            navigationStack = navigationStack + currentScreen
            currentScreen = screen
        }
    }

    val navigateBack = {
        if (navigationStack.isNotEmpty()) {
            currentScreen = navigationStack.last()
            navigationStack = navigationStack.dropLast(1)
        } else {
            // Fallback: if stack is empty, go to default screen
            currentScreen = Screen.ACCOUNTS
        }
    }

    // Opens the account's register with Add Transaction pre-filled from the template.
    val useTemplate = { template: TransactionTemplate, accountId: Long ->
        selectedAccountId = accountId
        pendingTemplatePrefill = TransactionPrefill(
            amount = template.amount,
            payeeId = template.payeeId,
            categoryId = template.categoryId,
            memo = template.memo
        )
        navigateTo(Screen.TRANSACTIONS)
    }

    // Central navigation handler for NavigationRail
    val navigate = { route: String ->
        val newScreen = when (route) {
            "dashboard" -> Screen.DASHBOARD
            "accounts" -> Screen.ACCOUNTS
            "categories" -> Screen.CATEGORIES
            "import" -> Screen.IMPORT
            "scheduled" -> Screen.SCHEDULED
            "subscriptions" -> Screen.SUBSCRIPTIONS
            "goals" -> Screen.GOALS
            "budget" -> Screen.BUDGET
            "reports" -> Screen.REPORTS
            "backup" -> Screen.BACKUP
            "payees" -> Screen.PAYEES
            "investments" -> Screen.INVESTMENTS
            "tags" -> Screen.TAGS
            "templates" -> Screen.TEMPLATES
            "settings" -> Screen.SETTINGS
            else -> Screen.ACCOUNTS
        }
        // Clear navigation stack when navigating to top-level screens from rail
        navigationStack = emptyList()
        currentScreen = newScreen
    }

    // Convert current screen to route for NavigationRail
    val currentRoute = when (currentScreen) {
        Screen.DASHBOARD -> "dashboard"
        Screen.ACCOUNTS -> "accounts"
        Screen.TRANSACTIONS -> "accounts" // Transactions is a sub-screen of accounts
        Screen.CATEGORIES -> "categories"
        Screen.IMPORT -> "import"
        Screen.RECONCILE -> "accounts" // Reconcile is a sub-screen of accounts
        Screen.SCHEDULED -> "scheduled"
        Screen.SUBSCRIPTIONS -> "subscriptions"
        Screen.GOALS -> "goals"
        Screen.BUDGET -> "budget"
        Screen.REPORTS -> "reports"
        Screen.BACKUP -> "backup"
        Screen.PAYEES -> "payees"
        Screen.INVESTMENTS -> "investments"
        Screen.TAGS -> "tags"
        Screen.TEMPLATES -> "templates"
        Screen.SETTINGS -> "settings"
    }

    // First launch (no accounts yet): guide the user through adding an account and an optional
    // import before showing the app (TODO 7.3).
    val onboardingViewModel: com.financeapp.ui.onboarding.OnboardingViewModel = koinInject()
    val onboardingState by onboardingViewModel.uiState.collectAsState()
    if (onboardingState.step != com.financeapp.ui.onboarding.OnboardingStep.HIDDEN) {
        com.financeapp.ui.onboarding.OnboardingScreen(
            viewModel = onboardingViewModel,
            onImportFile = { accountId ->
                importViewModel.selectAccount(accountId)
                navigate("import")
            }
        )
        return
    }

    // New bank files in the watched folder are offered while the app is unlocked (TODO 5.10):
    // locking takes this screen away, which stops the watching.
    val watchedFolderViewModel: WatchedFolderViewModel = koinInject()
    val watchedFolder by watchedFolderViewModel.uiState.collectAsState()
    LaunchedEffect(watchedFolderViewModel) { watchedFolderViewModel.watch() }

    // A file dropped anywhere on the window opens Import with that file previewed (TODO 5.3).
    var dropHover by remember { mutableStateOf(false) }
    val dropTarget = remember {
        ImportDropTarget(
            onFiles = { files ->
                navigate("import")
                importViewModel.previewDroppedFiles(files)
            },
            onHoverChange = { dropHover = it }
        )
    }

    Box(
        modifier = Modifier.fillMaxSize().dragAndDropTarget(
            shouldStartDragAndDrop = { true },
            target = dropTarget
        )
    ) {
    Row(modifier = Modifier.fillMaxSize()) {
        AppNavigationRail(
            currentRoute = currentRoute,
            onNavigate = navigate,
            onSearchClick = { showGlobalSearch = true },
            modifier = Modifier.width(80.dp)
        )

        // Main content area
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
        // Not while a file is already open in Import: that one comes first.
        if (importState.fileContent == null && !importState.isBusy) {
            WatchedFilesNotice(
                offers = watchedFolder.offers,
                onImport = { offer ->
                    navigate("import")
                    importViewModel.previewWatchedFile(offer.file)
                },
                onIgnore = watchedFolderViewModel::ignore
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (currentScreen) {
                Screen.DASHBOARD -> DashboardScreen(
                    viewModel = dashboardViewModel,
                    onAccountClick = { accountId ->
                        selectedAccountId = accountId
                        navigateTo(Screen.TRANSACTIONS)
                    },
                    onCustomize = { showDashboardCustomize = true },
                    modifier = Modifier.fillMaxSize(),
                    alertsViewModel = alertsViewModel
                )
                Screen.ACCOUNTS -> AccountsScreen(
                    onAccountClick = { accountId ->
                        selectedAccountId = accountId
                        navigateTo(Screen.TRANSACTIONS)
                    },
                    modifier = Modifier.fillMaxSize(),
                    onBusyChange = { busy -> if (busy) vaultViewModel.beginBusy() else vaultViewModel.endBusy() }
                )
                Screen.TRANSACTIONS -> {
                    if (selectedAccountId != null) {
                        TransactionsScreen(
                            accountId = selectedAccountId!!,
                            viewModel = transactionsViewModel,
                            onBack = navigateBack,
                            onReconcile = { accountId, accountName ->
                                selectedAccountName = accountName
                                showReconcileDialog = true
                            },
                            prefill = pendingTemplatePrefill,
                            onPrefillConsumed = { pendingTemplatePrefill = null }
                        )
                    } else {
                        // Safety: Navigate back to accounts if no account selected
                        LaunchedEffect(Unit) {
                            navigateBack()
                        }
                    }
                }
                Screen.CATEGORIES -> CategoriesScreen(
                    onBack = navigateBack,
                    modifier = Modifier.fillMaxSize(),
                    autoCategorize = autoCategorizeViewModel
                )
                Screen.IMPORT -> ImportScreen(
                    viewModel = importViewModel,
                    onBack = navigateBack,
                    onPickFile = { callback ->
                        pickFile { content ->
                            callback(content)
                        }
                    }
                )
                Screen.RECONCILE -> ReconcileScreen(
                    viewModel = reconcileViewModel,
                    accountName = selectedAccountName,
                    onBack = navigateBack,
                    onComplete = navigateBack
                )
                Screen.SCHEDULED -> ScheduledScreen(
                    viewModel = scheduledViewModel,
                    accounts = accountsState.accounts.map { it.account },
                    categories = categoriesState.categories,
                    onBack = navigateBack,
                    forecastViewModel = forecastViewModel
                )
                Screen.SUBSCRIPTIONS -> SubscriptionsScreen(
                    viewModel = subscriptionViewModel,
                    onBack = navigateBack,
                    modifier = Modifier.fillMaxSize()
                )
                Screen.GOALS -> GoalsScreen(
                    viewModel = goalsViewModel,
                    onBack = navigateBack,
                    modifier = Modifier.fillMaxSize()
                )
                Screen.BUDGET -> BudgetScreen(
                    viewModel = budgetViewModel,
                    onBack = navigateBack
                )
                Screen.REPORTS -> ReportsScreen(
                    viewModel = reportsViewModel,
                    onBack = navigateBack,
                    onSaveFile = { content, filename -> saveFile(content, filename) }
                )
                Screen.BACKUP -> BackupScreen(
                    viewModel = backupViewModel,
                    onBack = navigateBack,
                    onSaveFile = { content, filename ->
                        saveFile(content, filename)
                    },
                    onQuitApp = onRequestExit,
                    onBusyChange = { busy -> if (busy) vaultViewModel.beginBusy() else vaultViewModel.endBusy() }
                )
                Screen.PAYEES -> PayeeManagementScreen(
                    viewModel = payeeManagementViewModel,
                    onBack = navigateBack
                )
                Screen.INVESTMENTS -> InvestmentScreen(
                    viewModel = investmentViewModel,
                    performanceViewModel = performanceTabViewModel,
                    onBack = navigateBack
                )
                Screen.TAGS -> TagsScreen(
                    viewModel = tagsViewModel,
                    onBack = navigateBack
                )
                Screen.TEMPLATES -> TemplatesScreen(
                    viewModel = templatesViewModel,
                    onBack = navigateBack,
                    onUseTemplate = { template ->
                        // An any-account template goes to the register opened last, if it still exists.
                        val accountId = template.accountId
                            ?: selectedAccountId?.takeIf { id -> accountsState.accounts.any { it.account.id == id } }
                        if (accountId != null) useTemplate(template, accountId) else templateNeedingAccount = template
                    }
                )
                Screen.SETTINGS -> SettingsScreen(
                    currentThemeMode = themeMode,
                    onThemeModeChange = { appViewModel.setThemeMode(it) },
                    onBack = navigateBack,
                    alertsViewModel = alertsViewModel,
                    csvLayoutsViewModel = koinInject<com.financeapp.ui.settings.CsvLayoutsViewModel>(),
                    watchedFolderViewModel = watchedFolderViewModel,
                    onPickFolder = { chooseFolderPath("Choose the Folder to Watch") }
                )
            }
        }
        }
    }
    if (dropHover) {
        Box(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f)),
            contentAlignment = Alignment.Center
        ) {
            Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
                Text(
                    "Drop to import into ${importState.accounts.find { it.id == importState.selectedAccountId }?.name ?: "an account"}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(24.dp)
                )
            }
        }
    }
    }

    if (showReconcileDialog && selectedAccountId != null) {
        ReconcileStartDialog(
            isCreditCard = accountsState.accounts
                .firstOrNull { it.account.id == selectedAccountId }
                ?.account?.type?.isLiability == true,
            onDismiss = { showReconcileDialog = false },
            onStart = { date, balance ->
                showReconcileDialog = false
                selectedAccountId?.let { accountId ->
                    reconcileViewModel.startReconciliation(accountId, date, balance)
                    navigateTo(Screen.RECONCILE)
                }
            }
        )
    }

    templateNeedingAccount?.let { template ->
        TemplateAccountDialog(
            accounts = accountsState.accounts.map { it.account },
            onDismiss = { templateNeedingAccount = null },
            onPick = { account ->
                templateNeedingAccount = null
                useTemplate(template, account.id)
            }
        )
    }

    if (showDashboardCustomize) {
        DashboardCustomizeDialog(
            viewModel = dashboardViewModel,
            onDismiss = { showDashboardCustomize = false }
        )
    }

    if (showGlobalSearch) {
        GlobalSearchDialog(
            viewModel = searchViewModel,
            onDismiss = { showGlobalSearch = false }
        )
    }
}

// Expect function for platform-specific file picking
expect fun pickFile(onFileContent: (String) -> Unit)

/** What became of a save: written, cancelled at the dialog, or not written because of an error. */
enum class SaveOutcome { SAVED, CANCELLED, FAILED }

/** Asks where to save [content] and writes it there; returns what happened (TODO 0.51). */
expect fun saveFile(content: String, suggestedFilename: String): SaveOutcome

/** Asks where to save a file; returns the chosen path, or null if cancelled. */
expect fun chooseSavePath(title: String, suggestedFilename: String): String?

/** Asks for any file to attach to a transaction (TODO 5.5); returns its path, or null if cancelled. */
expect fun chooseAttachmentPath(): String?

/** Asks for a folder; returns its path, or null if cancelled. */
expect fun chooseFolderPath(title: String): String?

/** Asks for a file to open (filtered to [extension], e.g. "fabackup"); returns its path, or null. */
expect fun chooseOpenPath(title: String, extension: String): String?
