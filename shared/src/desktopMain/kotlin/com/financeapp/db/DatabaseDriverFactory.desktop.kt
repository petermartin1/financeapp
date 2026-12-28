package com.financeapp.db

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import com.financeapp.db.schema.*
import com.financeapp.security.BankLoginCleanup
import java.io.File
import java.util.Properties
import java.io.FileInputStream
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Where the app keeps its database, key-derivation config and vault: `~/.financeapp`. */
fun defaultDataDir(): File = File(System.getProperty("user.home"), ".financeapp")

actual class DatabaseDriverFactory internal constructor(
    private val encryptionKey: String,
    dataDir: File,
    private val bankLogins: BankLoginCleanup
) {
    constructor(encryptionKey: String, dataDir: File) : this(encryptionKey, dataDir, BankLoginCleanup(dataDir))

    actual constructor(encryptionKey: String) : this(encryptionKey, defaultDataDir())

    private val databasePath = File(dataDir, "finance")
    private val configPath = File(dataDir, "finance.config")

    actual fun createDriver(): Database {
        // Ensure directory exists
        databasePath.parentFile?.mkdirs()

        // Load or create salt configuration
        val config = loadOrCreateConfig()

        // Derive encryption key from password + salt
        val derivedKey = deriveEncryptionKey(encryptionKey, config.salt, config.iterations, config.algorithm)

        // Connect to H2 with AES encryption
        val url = "jdbc:h2:${databasePath.absolutePath};CIPHER=AES"

        // H2 encryption format: "username filepassword"
        // Both are set to the derived key for simplicity
        val db = Database.connect(
            url = url,
            driver = "org.h2.Driver",
            user = "sa",
            password = "$derivedKey $derivedKey"
        )

        // Create schema if needed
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
                AnnualBudgets, // TODO 4.6; created on existing databases too
                Holdings,
                HoldingLots,
                LotSales,
                SecurityPrices,
                ManualPriceSymbols, // TODO 0.44a; created on existing databases too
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
                // Created on existing databases too: create() skips tables that already exist.
                AlertThresholds,
                HiddenAlerts,
                AlertOptions,
                CsvLayouts,
                DeletedTradeRows, // TODO 7.8
                AppliedShareEvents, // TODO 7.13
                IdenticalSymbols, // TODO 3.6
                ShortSales, OtherGains, // TODO 3.7
                WatchedFolders, ImportedFiles, ImportSources, // TODO 5.10
                SchemaMigrations
            )
        }

        // Run migrations for existing databases
        transaction(db) {
            try {
                // Migration: Add holding_id column to HoldingSnapshot table (Bug #1 fix)
                exec("ALTER TABLE ${HoldingSnapshots.tableName} ADD COLUMN IF NOT EXISTS holding_id INT REFERENCES ${Holdings.tableName}(id)")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }
        transaction(db) {
            try {
                // Migration: Add preferred_category_id to PayeeAlias for alias category hints
                exec("ALTER TABLE ${PayeeAliases.tableName} ADD COLUMN IF NOT EXISTS preferred_category_id INT REFERENCES ${Categories.tableName}(id)")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }
        transaction(db) {
            try {
                // Migration: Add day_of_month anchor to ScheduledTransaction so MONTHLY/YEARLY
                // schedules keep their original day-of-month instead of drifting to the 28th.
                exec("ALTER TABLE ${ScheduledTransactions.tableName} ADD COLUMN IF NOT EXISTS day_of_month INT")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }
        transaction(db) {
            try {
                // Migration: Add imported_name to TransactionRecord so the original bank-supplied
                // name is preserved (checks have no payee; lets the ledger show raw text and lets a
                // mis-associated payee be recovered).
                exec("ALTER TABLE ${Transactions.tableName} ADD COLUMN IF NOT EXISTS imported_name VARCHAR(1024)")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: Add previous_close to SecurityPrice so "today's change" is measured
                // against the quote's previous close, not whatever stored price came before (TODO 0.23).
                exec("ALTER TABLE ${SecurityPrices.tableName} ADD COLUMN IF NOT EXISTS previous_close BIGINT")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: Add is_tax_related to Category for the tax summary report (TODO 2.4).
                // Existing categories start unflagged.
                exec("ALTER TABLE ${Categories.tableName} ADD COLUMN IF NOT EXISTS is_tax_related BOOLEAN DEFAULT FALSE NOT NULL")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: Add rollover to Budget for envelope-style carryover (TODO 4.1).
                // Existing budgets start without rollover, so their numbers don't change.
                exec("ALTER TABLE ${Budgets.tableName} ADD COLUMN IF NOT EXISTS rollover BOOLEAN DEFAULT FALSE NOT NULL")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: Add is_possible to DetectedSubscription for the near-miss tier (TODO 4.4).
                // Existing rows all met the full detection bar, so they start as not possible.
                exec("ALTER TABLE ${DetectedSubscriptions.tableName} ADD COLUMN IF NOT EXISTS is_possible BOOLEAN DEFAULT FALSE NOT NULL")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: undo support for recorded sales (TODO 3.5). Sales recorded before it
                // keep nulls: each row undoes on its own and their cash credit is left alone.
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS sale_group_id INT")
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS lot_id INT")
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS lot_notes CLOB")
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS cash_transaction_id INT")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: tax-advantaged (IRA/401k) investment accounts (TODO 3.6). Existing
                // accounts start taxable, as before.
                exec("ALTER TABLE ${Accounts.tableName} ADD COLUMN IF NOT EXISTS is_tax_advantaged BOOLEAN DEFAULT FALSE NOT NULL")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: targets by asset class (TODO 3.8). Existing settings stay per symbol.
                exec("ALTER TABLE ${RebalanceSettings.tableName} ADD COLUMN IF NOT EXISTS target_mode VARCHAR(16) DEFAULT 'SYMBOL' NOT NULL")
                // Migration: loan follow-ups (TODO 2.9). Existing loans start with no escrow, and
                // existing schedules pay no loan.
                exec("ALTER TABLE ${LoanTermsTable.tableName} ADD COLUMN IF NOT EXISTS escrow_payment BIGINT DEFAULT 0 NOT NULL")
                exec("ALTER TABLE ${ScheduledTransactions.tableName} ADD COLUMN IF NOT EXISTS loan_account_id INT REFERENCES ${Accounts.tableName}(id)")
                // Migration: Form 8949 covered flag on recorded sales (TODO 3.6). Existing sales
                // start as basis not reported (box B/E) until the user marks them.
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS covered BOOLEAN DEFAULT FALSE NOT NULL")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: "purchase date unknown" on lots and on sales drawn from them (TODO 0.44b).
                // Existing rows start known; LotDateUnknownMigration below flags the converted ones.
                exec("ALTER TABLE ${HoldingLots.tableName} ADD COLUMN IF NOT EXISTS purchase_date_unknown BOOLEAN DEFAULT FALSE NOT NULL")
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS purchase_date_unknown BOOLEAN DEFAULT FALSE NOT NULL")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: link a loan payment's interest and escrow rows to it, so they are deleted
                // together. LoanPaymentLinkMigration below links the payments already recorded.
                exec("ALTER TABLE ${Transactions.tableName} ADD COLUMN IF NOT EXISTS loan_payment_id INT REFERENCES ${Transactions.tableName}(id)")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: what performance and net worth history need to count sales and unpriced
                // holdings correctly. Null on existing rows, meaning not known.
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS recorded_at BIGINT")
                exec("ALTER TABLE ${HoldingSnapshots.tableName} ADD COLUMN IF NOT EXISTS wash_adjustment BIGINT")
                exec("ALTER TABLE ${PortfolioSnapshots.tableName} ADD COLUMN IF NOT EXISTS unpriced_cost_basis BIGINT")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: covered flag on lots (TODO 3.6). Existing lots start unset, so sales from
                // them start in box B/E as before.
                exec("ALTER TABLE ${HoldingLots.tableName} ADD COLUMN IF NOT EXISTS covered BOOLEAN DEFAULT FALSE NOT NULL")
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS lot_covered BOOLEAN DEFAULT FALSE NOT NULL")
                // Migration: sales with no Form 1099-B (TODO 3.6). Existing sales keep their A/B/D/E box.
                exec("ALTER TABLE ${LotSales.tableName} ADD COLUMN IF NOT EXISTS no_form_1099b BOOLEAN DEFAULT FALSE NOT NULL")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: which security a deleted trade row was for (TODO 7.8).
                exec("ALTER TABLE ${DeletedTradeRows.tableName} ADD COLUMN IF NOT EXISTS symbol VARCHAR(255)")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        transaction(db) {
            try {
                // Migration: open short sales in portfolio snapshots (TODO 3.7). Null on existing rows.
                exec("ALTER TABLE ${HoldingSnapshots.tableName} ADD COLUMN IF NOT EXISTS short_sale_id INT")
            } catch (e: Exception) {
                println("Warning: Migration may have already been applied: ${e.message}")
            }
        }

        // One-time data migration: calendar dates from local midnight to UTC midnight (TODO 0.10).
        CalendarDateMigration.run(db)

        // One-time: rename apart any duplicate import ids, then add the unique (account, import id)
        // index that backstops import dedup (TODO 0.18).
        ImportIdUniqueMigration.run(db)

        // One-time: merge payees whose names differ only by case or spaces, then make payee names
        // unique ignoring case (TODO 0.34).
        PayeeNameUniqueMigration.run(db)

        // One-time: flag lots made from legacy holdings (and their sales) as purchase date
        // unknown (TODO 0.44b).
        LotDateUnknownMigration.run(db)

        // One-time: record the splits and returns of capital already applied (TODO 7.13).
        AppliedShareEventsMigration.run(db)

        // One-time: link the interest and escrow rows of earlier loan payments to their payment.
        LoanPaymentLinkMigration.run(db)

        // One-time: the built-in Credit Card Payment category becomes a transfer category.
        CreditCardPaymentMigration.run(db)

        // The Connections screen is gone: delete its saved bank logins and its tables.
        BankConnectionsRemoval.run(db, bankLogins)

        // Create indexes for better performance
        // Note: Exposed automatically creates indexes for foreign key columns
        // We only need to create indexes for non-FK columns that are frequently queried
        // When using quoted identifiers in H2, they become case-sensitive, so we use the exact column names
        // as defined in the Exposed column definitions (the string parameter, not the property name)
        transaction(db) {
            try {
                exec("CREATE INDEX IF NOT EXISTS idx_transaction_date ON ${Transactions.tableName}(\"${Transactions.date.name}\")")
                exec("CREATE INDEX IF NOT EXISTS idx_transaction_cleared ON ${Transactions.tableName}(is_cleared)")
                exec(
                    "CREATE INDEX IF NOT EXISTS idx_budget_month_year ON ${Budgets.tableName}(\"${Budgets.month.name}\", \"${Budgets.year.name}\")"
                )
                exec("CREATE INDEX IF NOT EXISTS idx_scheduled_date_active ON ${ScheduledTransactions.tableName}(next_date, is_active)")
            } catch (e: Exception) {
                println("Warning: Could not create some indexes: ${e.message}")
            }
        }

        return db
    }

    private fun loadOrCreateConfig(): DatabaseConfig {
        // A new salt could never open the existing database, and would hide what is really wrong.
        missingConfigMessage(configPath.absoluteFile.parentFile)?.let { throw IllegalStateException(it) }
        return if (configPath.exists()) {
            // Load existing configuration
            val props = Properties()
            FileInputStream(configPath).use { props.load(it) }

            DatabaseConfig(
                salt = Base64.getDecoder().decode(props.getProperty("salt")),
                iterations = props.getProperty("iterations", "100000").toInt(),
                algorithm = props.getProperty("algorithm", "PBKDF2WithHmacSHA256")
            )
        } else {
            // Generate new configuration
            val salt = ByteArray(16)
            SecureRandom().nextBytes(salt)

            val config = DatabaseConfig(
                salt = salt,
                iterations = 100000,
                algorithm = "PBKDF2WithHmacSHA256"
            )

            // Save configuration
            val props = Properties()
            props.setProperty("salt", Base64.getEncoder().encodeToString(salt))
            props.setProperty("iterations", config.iterations.toString())
            props.setProperty("algorithm", config.algorithm)
            props.setProperty("created", java.time.Instant.now().toString())

            // Durable replace: losing this salt makes the database unreadable (TODO 0.47).
            val bytes = java.io.ByteArrayOutputStream().also {
                props.store(it, "Database Configuration - Do not delete!")
            }.toByteArray()
            com.financeapp.security.DurableFile.write(configPath, bytes, ownerOnly = true)

            config
        }
    }

    private fun deriveEncryptionKey(password: String, salt: ByteArray, iterations: Int, algorithm: String): String {
        val safeIterations = if (iterations > 0) iterations else DEFAULT_ITERATIONS
        val safeAlgorithm = if (algorithm.isNotBlank()) algorithm else DEFAULT_ALGORITHM

        return try {
            val spec = PBEKeySpec(password.toCharArray(), salt, safeIterations, DERIVED_KEY_LENGTH_BITS)
            val factory = SecretKeyFactory.getInstance(safeAlgorithm)
            val keyBytes = factory.generateSecret(spec).encoded
            Base64.getEncoder().encodeToString(keyBytes)
        } catch (e: Exception) {
            val spec = PBEKeySpec(password.toCharArray(), salt, DEFAULT_ITERATIONS, DERIVED_KEY_LENGTH_BITS)
            val factory = SecretKeyFactory.getInstance(DEFAULT_ALGORITHM)
            val keyBytes = factory.generateSecret(spec).encoded
            Base64.getEncoder().encodeToString(keyBytes)
        }
    }

    private data class DatabaseConfig(
        val salt: ByteArray,
        val iterations: Int,
        val algorithm: String
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is DatabaseConfig) return false
            return salt.contentEquals(other.salt) &&
                    iterations == other.iterations &&
                    algorithm == other.algorithm
        }

        override fun hashCode(): Int {
            var result = salt.contentHashCode()
            result = 31 * result + iterations
            result = 31 * result + algorithm.hashCode()
            return result
        }
    }


    private companion object {
        private const val DEFAULT_ITERATIONS = 100000
        private const val DEFAULT_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val DERIVED_KEY_LENGTH_BITS = 256
    }
}

/**
 * Why the database in [dataDir] can't be opened when its key settings (finance.config) are gone,
 * or null when they aren't missing.
 */
fun missingConfigMessage(dataDir: File = defaultDataDir()): String? =
    if (File(dataDir, "finance.mv.db").exists() && !File(dataDir, "finance.config").exists()) {
        "The file finance.config is missing from ${dataDir.path}. The database can't be opened without it. " +
            "Put it back from the same backup as finance.mv.db, or restore a full backup."
    } else null
