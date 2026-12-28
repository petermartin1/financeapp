package com.financeapp.di

import com.financeapp.data.fileimport.ImportRepository
import com.financeapp.data.seed.DatabaseSeeder
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.AppLockRepositoryImpl
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeMatchingRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.PreferencesStore
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.data.repository.BudgetRepositoryImpl
import com.financeapp.domain.matching.PayeeMatcher
import com.financeapp.domain.categorize.CategoryModelStore
import com.financeapp.domain.categorize.CategoryPredictionService
import com.financeapp.domain.categorize.trainingSamples
import com.financeapp.domain.repository.BudgetRepository
import com.financeapp.db.DatabaseDriverFactory
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.PayeeMatchingRepository
import org.jetbrains.exposed.v1.jdbc.Database
import com.financeapp.domain.repository.AppLockRepository
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.PayeeRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.ui.AppViewModel
import com.financeapp.ui.VaultViewModel
import com.financeapp.ui.accounts.AccountsViewModel
import com.financeapp.ui.categories.CategoriesViewModel
import com.financeapp.ui.fileimport.ImportViewModel
import com.financeapp.ui.reconcile.ReconcileViewModel
import com.financeapp.ui.scheduled.ScheduledViewModel
import com.financeapp.ui.transactions.TransactionsViewModel
import com.financeapp.ui.budget.BudgetViewModel
import com.financeapp.ui.reports.ReportsViewModel
import com.financeapp.data.backup.ExportRepository
import com.financeapp.ui.backup.BackupViewModel
import com.financeapp.ui.payees.PayeeManagementViewModel
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.data.repository.InvestmentRepositoryImpl
import com.financeapp.ui.investments.InvestmentViewModel
import com.financeapp.domain.repository.TagRepository
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.PreferencesRepositoryImpl
import com.financeapp.domain.repository.PreferencesRepository
import com.financeapp.ui.tags.TagsViewModel
import com.financeapp.ui.dashboard.DashboardViewModel
import com.financeapp.domain.repository.TemplateRepository
import com.financeapp.data.repository.TemplateRepositoryImpl
import com.financeapp.ui.templates.TemplatesViewModel
import com.financeapp.domain.repository.ScheduledTransactionRepository
import com.financeapp.data.repository.ScheduledTransactionRepositoryImpl
import com.financeapp.domain.subscriptions.SubscriptionDetector
import com.financeapp.domain.repository.SubscriptionRepository
import com.financeapp.data.repository.SubscriptionRepositoryImpl
import com.financeapp.domain.repository.GoalRepository
import com.financeapp.data.repository.GoalRepositoryImpl
import com.financeapp.domain.service.SubscriptionScanService
import com.financeapp.ui.search.SearchViewModel
import com.financeapp.ui.investments.PerformanceTabViewModel
import com.financeapp.domain.repository.QuoteRepository
import com.financeapp.data.repository.QuoteRepositoryImpl
import com.financeapp.domain.repository.PerformanceRepository
import com.financeapp.data.repository.PerformanceRepositoryImpl
import com.financeapp.domain.service.PriceRefreshService
import com.financeapp.domain.service.SnapshotScheduler
import com.financeapp.data.quotes.YahooFinanceClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.first
import org.koin.core.module.Module
import org.koin.core.scope.Scope
import org.koin.dsl.module
import org.koin.dsl.onClose

expect fun platformModule(): Module

/** Refreshes the lists that name or point at accounts, payees and categories, after one of those changes. */
private fun Scope.notifyReferencingLists() {
    get<TemplateRepository>().notifyTemplatesChanged()
    get<ScheduledTransactionRepository>().notifyScheduledTransactionsChanged()
    get<SubscriptionRepository>().notifySubscriptionsChanged()
}

val sharedModule = module {
    single<Database> {
        get<DatabaseDriverFactory>().createDriver()
    }

    single<AppLockRepository> { AppLockRepositoryImpl(get()) }
    single<AccountRepository> {
        AccountRepositoryImpl(
            get(),
            onTransactionsChanged = { get<TransactionRepository>().notifyTransactionsChanged() },
            onAccountDeleted = {
                get<InvestmentRepository>().notifyHoldingsChanged()
                get<GoalRepository>().notifyGoalsChanged()
                notifyReferencingLists()
            }
        )
    }
    single<TransactionRepository> { TransactionRepositoryImpl(get()) }
    single<CategoryRepository> {
        CategoryRepositoryImpl(get(), onTransactionsChanged = {
            get<TransactionRepository>().notifyTransactionsChanged()
            get<PayeeRepository>().notifyPayeesChanged() // payee default categories
            notifyReferencingLists()
        })
    }
    single<PayeeRepository> {
        PayeeRepositoryImpl(
            get(),
            onTransactionsChanged = {
                get<TransactionRepository>().notifyTransactionsChanged()
                notifyReferencingLists()
            },
            transactionChanges = get<TransactionRepository>().transactionChanges
        )
    }
    single<InvestmentRepository> {
        InvestmentRepositoryImpl(get(), onCashChanged = {
            get<TransactionRepository>().notifyTransactionsChanged()
            get<AccountRepository>().notifyBalancesChanged()
        })
    }
    single<TagRepository> { TagRepositoryImpl(get()) }
    single<com.financeapp.domain.repository.AttachmentRepository> {
        com.financeapp.data.repository.AttachmentRepositoryImpl(
            get(),
            onChanged = { get<TransactionRepository>().notifyTransactionsChanged() }
        )
    }
    single<com.financeapp.domain.repository.TargetAllocationRepository> {
        com.financeapp.data.repository.TargetAllocationRepositoryImpl(get())
    }
    single<com.financeapp.domain.repository.BulkCategoryRepository> {
        com.financeapp.data.repository.BulkCategoryRepositoryImpl(get(), get())
    }
    single<com.financeapp.domain.repository.LoanRepository> {
        com.financeapp.data.repository.LoanRepositoryImpl(get(), onChanged = {
            get<TransactionRepository>().notifyTransactionsChanged()
            get<AccountRepository>().notifyBalancesChanged()
            get<ScheduledTransactionRepository>().notifyScheduledTransactionsChanged()
        })
    }
    single<PreferencesRepository> { PreferencesRepositoryImpl(get()) }
    single<com.financeapp.domain.repository.SavedSearchRepository> {
        com.financeapp.data.repository.SavedSearchRepositoryImpl(get())
    }
    single<com.financeapp.domain.repository.CsvLayoutRepository> {
        com.financeapp.data.repository.CsvLayoutRepositoryImpl(get())
    }
    single<com.financeapp.domain.repository.ImportedFileRepository> {
        com.financeapp.data.repository.ImportedFileRepositoryImpl(get())
    }
    single<TemplateRepository> { TemplateRepositoryImpl(get()) }
    single<BudgetRepository> {
        BudgetRepositoryImpl(get(), transactionChanges = get<TransactionRepository>().transactionChanges)
    }
    single<ScheduledTransactionRepository> { ScheduledTransactionRepositoryImpl(get()) }
    single { PayeeMatcher() }
    single<PayeeMatchingRepository> { PayeeMatchingRepositoryImpl(get(), get()) }
    // Category prediction: in-memory model trained from the user's categorized transactions,
    // plus bundled cold-start knowledge. No table, no migration.
    single {
        val transactionRepository = get<TransactionRepository>()
        CategoryModelStore(
            trainingData = { trainingSamples(transactionRepository.getAllTransactionsWithDetails().first()) },
            dataVersion = { transactionRepository.transactionChanges.first() }
        )
    }
    single { CategoryPredictionService(get()) }
    single {
        HttpClient {
            install(ContentNegotiation) {
                json(Json {
                    ignoreUnknownKeys = true
                    isLenient = true
                })
            }
        }
    }
    single { YahooFinanceClient(get()) }
    single<QuoteRepository> { QuoteRepositoryImpl(get(), get(), get()) }
    single<PerformanceRepository> { PerformanceRepositoryImpl(get(), get(), get()) }
    single { SubscriptionDetector() }
    // args: database, transactionRepository, scheduledTransactionRepository, detector
    single<SubscriptionRepository> { SubscriptionRepositoryImpl(get(), get(), get(), get()) }
    single { SubscriptionScanService(get(), get()) }
    // args: database, accountRepository
    single<GoalRepository> { GoalRepositoryImpl(get(), get(), investmentRepository = get()) }
    single {
        ImportRepository(
            get(), get(), get(), get(), get(), get(), get(),
            investmentRepository = get()
        )
    }
    single { ExportRepository(get()) }
    // Stopped on quit only if they were ever created: resolving them before unlock would open
    // the database (TODO 0.48). See shutdownAppServices.
    single { PriceRefreshService(get(), get()) } onClose { it?.shutdown() }
    single { SnapshotScheduler(get()) } onClose { it?.shutdown() }
    single { DatabaseSeeder(get()) }

    single { AppViewModel(get(), get(), get(), get(), get()) }
    single { VaultViewModel(get(), get(), get()) }
    single { AccountsViewModel(get(), get<InvestmentRepository>()) }
    single { com.financeapp.ui.onboarding.OnboardingViewModel(get(), get()) }
    factory { com.financeapp.ui.accounts.LoanViewModel(get(), get()) }
    factory {
        val vault = get<VaultViewModel>()
        com.financeapp.ui.transactions.AttachmentsViewModel(get(), beginBusy = vault::beginBusy, endBusy = vault::endBusy)
    }
    single { TransactionsViewModel(get(), get(), get(), get(), get(), get()) }
    single { CategoriesViewModel(get()) }
    single { com.financeapp.ui.categories.AutoCategorizeViewModel(get(), get(), get(), get()) }
    single { ImportViewModel(get(), get(), get(), get(), get(), get(), get(), get(), importedFiles = get()) }
    single { com.financeapp.ui.fileimport.WatchedFolderViewModel(get()) }
    single { com.financeapp.ui.settings.CsvLayoutsViewModel(get(), get()) }
    factory { ReconcileViewModel(get<TransactionRepository>(), get<AccountRepository>()) }
    single { ScheduledViewModel(get<ScheduledTransactionRepository>(), get<TransactionRepository>(), get<AccountRepository>(), get<PayeeRepository>(), get<com.financeapp.domain.repository.LoanRepository>()) }
    single { com.financeapp.ui.forecast.ForecastViewModel(get<AccountRepository>(), get<ScheduledTransactionRepository>(), get<SubscriptionRepository>(), get<TransactionRepository>(), get<com.financeapp.domain.repository.LoanRepository>()) }
    factory { BudgetViewModel(get()) }
    single { ReportsViewModel(get<TransactionRepository>(), get<AccountRepository>(), get<CategoryRepository>(), get<TagRepository>(), get<InvestmentRepository>(), get<PerformanceRepository>()) }
    single { BackupViewModel(get(), getOrNull()) }
    factory { PayeeManagementViewModel(get(), get(), get(), get(), get()) }
    single { InvestmentViewModel(get(), get(), get(), get()) }
    single { PerformanceTabViewModel(get(), get()) }
    single { TagsViewModel(get()) }
    single { com.financeapp.ui.subscriptions.SubscriptionViewModel(get(), get()) }
    single { com.financeapp.ui.goals.GoalsViewModel(get(), get()) }
    single { DashboardViewModel(get(), get(), get(), get(), get<InvestmentRepository>(), get<GoalRepository>(), get<SubscriptionRepository>(), get<PerformanceRepository>()) }
    single { com.financeapp.ui.alerts.AlertSettingsRepository(get<Database>(), get<PreferencesStore>()) }
    single { com.financeapp.ui.alerts.AlertsViewModel(get<AccountRepository>(), get<ScheduledTransactionRepository>(), get<SubscriptionRepository>(), get<TransactionRepository>(), get<BudgetRepository>(), get<com.financeapp.ui.alerts.AlertSettingsRepository>()) }
    single { TemplatesViewModel(get(), get(), get(), get()) }
    factory { SearchViewModel(get(), get(), get()) }
}

fun appModules() = listOf(platformModule(), sharedModule)
