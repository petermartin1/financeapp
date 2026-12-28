package com.financeapp.test

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import com.financeapp.db.schema.*

/**
 * Create an in-memory H2 database for testing
 *
 * This creates a fresh database with all tables for each test.
 * The database is in-memory only and will be discarded after tests complete.
 */
private val testDatabaseCounter = java.util.concurrent.atomic.AtomicLong()

fun createTestDatabase(): Database {
    // Unique per call: two databases created in the same millisecond must not share one H2 store.
    val name = "test_${System.currentTimeMillis()}_${testDatabaseCounter.incrementAndGet()}"
    val db = Database.connect(
        url = "jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        driver = "org.h2.Driver"
    )

    // Create all tables
    transaction(db) {
        SchemaUtils.create(
            Accounts,
            Categories,
            Payees,
            PayeeAliases,
            Transactions,
            SplitItems,
            TransactionAttachments,
            Tags,
            TransactionTags,
            Budgets,
            AnnualBudgets,
            Holdings,
            HoldingLots,
            LotSales,
            SecurityPrices,
            ManualPriceSymbols,
            ScheduledTransactions,
            TransactionTemplates,
            ReconciliationSessions,
            PortfolioSnapshots,
            HoldingSnapshots,
            DividendEvents,
            DetectedSubscriptions,
            SavingsGoals,
            LoanTermsTable,
            LoanRateChanges,
            TargetAllocations,
            RebalanceSettings,
            AssetClassTargets,
            SymbolAssetClasses,
            SavedSearches,
            AlertThresholds,
            HiddenAlerts,
            AlertOptions,
            CsvLayouts,
            DeletedTradeRows,
            AppliedShareEvents,
            IdenticalSymbols,
            ShortSales, OtherGains,
            WatchedFolders, ImportedFiles, ImportSources,
            SchemaMigrations   // as in production (DatabaseDriverFactory)
        )
    }

    return db
}

/**
 * Clear all data from test database
 *
 * This drops and recreates all tables, effectively resetting the database.
 * Use this in @AfterTest or between tests to ensure clean state.
 */
fun Database.clearAllTables() {
    transaction(this) {
        // Drop tables in reverse order to handle foreign key constraints
        SchemaUtils.drop(
            WatchedFolders, ImportedFiles, ImportSources,
            ShortSales, OtherGains,
            AppliedShareEvents,
            IdenticalSymbols,
            DeletedTradeRows,
            CsvLayouts,
            AlertOptions,
            HiddenAlerts,
            AlertThresholds,
            SavedSearches,
            SymbolAssetClasses,
            AssetClassTargets,
            RebalanceSettings,
            TargetAllocations,
            LoanRateChanges,
            LoanTermsTable,
            SavingsGoals,
            DetectedSubscriptions,
            DividendEvents,
            HoldingSnapshots,
            PortfolioSnapshots,
            ReconciliationSessions,
            TransactionTemplates,
            ScheduledTransactions,
            SecurityPrices,
            ManualPriceSymbols,
            LotSales,
            HoldingLots,
            Holdings,
            AnnualBudgets,
            Budgets,
            TransactionTags,
            Tags,
            SplitItems,
            TransactionAttachments,
            Transactions,
            PayeeAliases,
            Payees,
            Categories,
            Accounts
        )

        // Recreate tables
        SchemaUtils.create(
            Accounts,
            Categories,
            Payees,
            PayeeAliases,
            Transactions,
            SplitItems,
            TransactionAttachments,
            Tags,
            TransactionTags,
            Budgets,
            AnnualBudgets,
            Holdings,
            HoldingLots,
            LotSales,
            SecurityPrices,
            ManualPriceSymbols,
            ScheduledTransactions,
            TransactionTemplates,
            ReconciliationSessions,
            PortfolioSnapshots,
            HoldingSnapshots,
            DividendEvents,
            DetectedSubscriptions,
            SavingsGoals,
            LoanTermsTable,
            LoanRateChanges,
            TargetAllocations,
            RebalanceSettings,
            AssetClassTargets,
            SymbolAssetClasses,
            SavedSearches,
            AlertThresholds,
            HiddenAlerts,
            AlertOptions,
            CsvLayouts,
            DeletedTradeRows,
            AppliedShareEvents,
            IdenticalSymbols,
            ShortSales, OtherGains,
            WatchedFolders, ImportedFiles, ImportSources
        )
    }
}

/**
 * Delete all rows from a single table by its SQL name (e.g. "TransactionRecord"), with
 * referential integrity temporarily disabled so FK-referenced rows can be wiped in one shot.
 */
fun Database.clearTable(tableName: String) = transaction(this) {
    // Unquoted so H2 (PostgreSQL mode) resolves the folded, unquoted identifier the schema created.
    exec("SET REFERENTIAL_INTEGRITY FALSE")
    exec("DELETE FROM $tableName")
    exec("SET REFERENTIAL_INTEGRITY TRUE")
}

/**
 * Execute a block within a database transaction
 *
 * This is useful for test setup that needs to insert data directly.
 */
fun <T> Database.runInTransaction(block: () -> T): T {
    return transaction(this) {
        block()
    }
}

