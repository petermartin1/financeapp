package com.financeapp.db.schema

import org.jetbrains.exposed.v1.core.dao.id.IntIdTable
import org.jetbrains.exposed.v1.core.ReferenceOption

// Accounts (bank accounts, credit cards, investment accounts)
object Accounts : IntIdTable("Account") {
    val name = varchar("name", 255)
    val type = varchar("type", 50) // CHECKING, SAVINGS, CREDIT_CARD, INVESTMENT, CASH, LOAN
    val institution = varchar("institution", 255).nullable()
    val accountNumber = varchar("account_number", 255).nullable()
    val currency = varchar("currency", 3).default("USD")
    val isActive = bool("is_active").default(true)
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    /** A tax-advantaged investment account (IRA/401k, TODO 3.6): sales not taxable, wash-sale losses lost for good. */
    val isTaxAdvantaged = bool("is_tax_advantaged").default(false)
}

// Categories for transactions
object Categories : IntIdTable("Category") {
    val name = varchar("name", 255)
    val parentId = reference("parent_id", Categories).nullable()
    val type = varchar("type", 50) // INCOME, EXPENSE, TRANSFER
    val icon = varchar("icon", 50).nullable()
    val color = varchar("color", 20).nullable()
    /** Included in the tax summary report (TODO 2.4); subcategories count under a flagged parent. */
    val isTaxRelated = bool("is_tax_related").default(false)
}

// Payees (who you pay or receive from)
object Payees : IntIdTable("Payee") {
    val name = varchar("name", 255).uniqueIndex()
    val defaultCategoryId = reference("default_category_id", Categories).nullable()
}

// Payee aliases (for mapping imported payee names to canonical payees)
object PayeeAliases : IntIdTable("PayeeAlias") {
    val aliasName = varchar("alias_name", 255).uniqueIndex() // lowercase normalized
    val canonicalPayeeId = reference("canonical_payee_id", Payees)
    val matchType = varchar("match_type", 50) // EXACT, FUZZY, MANUAL
    val confidence = double("confidence").nullable() // 0.0-1.0 for fuzzy matches
    val preferredCategoryId = reference("preferred_category_id", Categories).nullable() // Category preference from import
    val createdAt = long("created_at")

    init {
        index(false, aliasName)
        index(false, canonicalPayeeId)
    }
}

// Transactions
object Transactions : IntIdTable("TransactionRecord") {
    val accountId = reference("account_id", Accounts)
    val date = long("date") // calendar date: UTC-midnight millis (TODO 0.10)
    val amount = long("amount") // stored in cents
    val payeeId = reference("payee_id", Payees).nullable()
    val categoryId = reference("category_id", Categories).nullable()
    val memo = text("memo").nullable()
    val checkNumber = varchar("check_number", 50).nullable()
    val importedName = varchar("imported_name", 1024).nullable()
    val isCleared = bool("is_cleared").default(false)
    val isReconciled = bool("is_reconciled").default(false)
    val transferId = reference("transfer_id", Transactions).nullable()
    val importId = varchar("import_id", 255).nullable()
    val transactionType = varchar("transaction_type", 50).nullable()
    val sic = varchar("sic", 50).nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    /** On a loan payment's interest and escrow rows: the payment's loan-side transfer leg. They are deleted with it. */
    val loanPaymentId = reference("loan_payment_id", Transactions).nullable()

    init {
        // Backstop for import dedup (TODO 0.18): a bank row is stored at most once per account.
        // NULL import ids (hand-entered rows) are not constrained. Existing databases get this
        // index from ImportIdUniqueMigration.
        uniqueIndex("uq_transaction_account_import", accountId, importId)
    }
}

// Split transaction items
object SplitItems : IntIdTable("SplitItem") {
    val transactionId = reference("transaction_id", Transactions)
    val categoryId = reference("category_id", Categories).nullable()
    val amount = long("amount")
    val memo = text("memo").nullable()
}

// Files attached to a transaction, e.g. receipts (TODO 5.5). The bytes live in the database so they
// are encrypted at rest with it and carried by full backups; MAX_ATTACHMENT_BYTES caps each file.
// Transaction and account deletes remove these rows first (FK on).
object TransactionAttachments : IntIdTable("TransactionAttachment") {
    val transactionId = reference("transaction_id", Transactions)
    val fileName = varchar("file_name", 255)
    val sizeBytes = long("size_bytes")
    val data = blob("data")
    val createdAt = long("created_at")

    init {
        index(false, transactionId)
    }
}

// Tags
object Tags : IntIdTable("Tag") {
    val name = varchar("name", 255).uniqueIndex()
    val color = varchar("color", 20).nullable()
}

// Transaction-Tag relationship (many-to-many)
object TransactionTags : org.jetbrains.exposed.v1.core.Table("TransactionTag") {
    val transactionId = reference("transaction_id", Transactions)
    val tagId = reference("tag_id", Tags)
    override val primaryKey = PrimaryKey(transactionId, tagId)
}

// Budgets
object Budgets : IntIdTable("Budget") {
    val categoryId = reference("category_id", Categories)
    val amount = long("amount") // monthly budget in cents
    val year = integer("year")
    val month = integer("month")
    val rollover = bool("rollover").default(false) // carry leftover into next month (TODO 4.1)

    init {
        uniqueIndex(categoryId, year, month)
    }
}

// Annual budgets: a yearly amount for a category instead of monthly budgets (TODO 4.6)
object AnnualBudgets : IntIdTable("AnnualBudget") {
    val categoryId = reference("category_id", Categories)
    val year = integer("year")
    val amount = long("amount") // cents for the whole year

    init {
        uniqueIndex(categoryId, year)
    }
}

// Investment holdings
object Holdings : IntIdTable("Holding") {
    val accountId = reference("account_id", Accounts)
    val symbol = varchar("symbol", 20)
    val name = varchar("name", 255).nullable()
    val shares = double("shares")
    val costBasis = long("cost_basis") // in cents

    init {
        uniqueIndex(accountId, symbol)
    }
}

// Lots for investment holdings (multiple purchase lots per holding)
object HoldingLots : IntIdTable("HoldingLot") {
    val holdingId = reference("holding_id", Holdings, onDelete = ReferenceOption.CASCADE)
    val acquiredDate = long("acquired_date")
    val purpose = varchar("purpose", 255).nullable()
    val shares = double("shares")
    val costBasis = long("cost_basis")
    val notes = text("notes").nullable()
    // True when the real purchase date isn't known (TODO 0.44b): the lot was made from a holding
    // recorded before lots existed, and [acquiredDate] is only a placeholder until the user enters it.
    val dateUnknown = bool("purchase_date_unknown").default(false)
    // Basis reported to the IRS (TODO 3.6): what [LotSales.covered] starts as on a sale from this lot.
    val covered = bool("covered").default(false)

    init {
        index(false, holdingId, acquiredDate)
    }
}

// Cash rows of imported trades that were deleted from the register (TODO 7.8). The trade's shares stay,
// so importing the file again must not apply it a second time. Written when the row is deleted and
// dropped when the trade's sale is undone, the trade is applied again, or the account is deleted.
object DeletedTradeRows : IntIdTable("DeletedTradeRow") {
    val accountId = reference("account_id", Accounts)
    val importId = varchar("import_id", 255)
    val transactionId = integer("transaction_id") // the deleted row's id (LotSales.cashTransactionId)
    val symbol = varchar("symbol", 255).nullable() // read from the row's memo; null when the user had changed it

    init {
        index(false, accountId, importId)
    }
}

// Splits, returns of capital and share transfers out that were applied to an account's lots (TODO 7.13).
// The register row for one can be edited or deleted without changing the lots, so what depends on it
// (undoing a sale, importing older trades, wash sales) reads this instead.
object AppliedShareEvents : IntIdTable("AppliedShareEvent") {
    val accountId = reference("account_id", Accounts)
    val symbol = varchar("symbol", 255)
    val kind = varchar("kind", 20) // the register row's type: SPLIT, RETOFCAP or SHRSOUT
    val ratio = double("ratio").nullable() // SPLIT only: new shares per old share
    val date = long("event_date")
    val recordedAt = long("recorded_at")
    val transactionId = integer("transaction_id") // the register row, which may be gone

    init {
        index(false, accountId, symbol)
    }
}

// Symbols the user treats as substantially identical for wash sales (TODO 3.6): those with the same
// [groupId]. A symbol is in one group at most. Plain symbols, like [LotSales], as sales outlive holdings.
object IdenticalSymbols : IntIdTable("IdenticalSymbol") {
    val groupId = integer("group_id")
    val symbol = varchar("symbol", 20).uniqueIndex()
}

// Realized sales (TODO 3.1): the shares one sale took from one lot, with that lot's cost and its
// share of the proceeds. Keyed by account and symbol rather than holding/lot, so the record (tax
// history for the realized-gains report) outlives deleting the holding or the used-up lot.
object LotSales : IntIdTable("LotSale") {
    val accountId = reference("account_id", Accounts)
    val symbol = varchar("symbol", 20)
    val acquiredDate = long("acquired_date")   // the lot's acquired date (calendar date)
    val saleDate = long("sale_date")           // calendar date
    val shares = double("shares")
    val costBasis = long("cost_basis")         // cents: the part of the lot's cost that was sold
    val proceeds = long("proceeds")            // cents: this lot's share of the sale proceeds
    val lotPurpose = varchar("lot_purpose", 255).nullable()
    // Undo support (TODO 3.5). Null on sales recorded before it. The rows of one sale share
    // [saleGroupId] (its first row's id); [lotId] is the lot drawn on and [lotNotes] its notes, so
    // a used-up lot can be put back as it was; [cashTransactionId] is the "Sell SYMBOL" credit.
    // Plain ints, not foreign keys: the lot and the credit may be deleted on their own.
    val saleGroupId = integer("sale_group_id").nullable()
    val lotId = integer("lot_id").nullable()
    val lotNotes = text("lot_notes").nullable()
    val cashTransactionId = integer("cash_transaction_id").nullable()
    // Basis reported to the IRS (Form 8949 box A/D) (TODO 3.6). Off until the user says so.
    val covered = bool("covered").default(false)
    // The lot's purchase date was unknown when this was sold (TODO 0.44b), so [acquiredDate] and
    // the gain's term may be wrong. Copied from the lot, since the lot may be used up.
    val dateUnknown = bool("purchase_date_unknown").default(false)
    // When the sale was entered (epoch millis), so performance can tell which snapshots it falls
    // between: a sale is often entered or imported days after [saleDate]. Null on older sales.
    val recordedAt = long("recorded_at").nullable()
    // The lot's own covered flag when sold (TODO 3.6), so undo can put a used-up lot back as it was
    // even when [covered] was changed on the sale.
    val lotCovered = bool("lot_covered").default(false)
    // No Form 1099-B was issued (Form 8949 box C/F) (TODO 3.6). Never set together with [covered].
    val noForm1099B = bool("no_form_1099b").default(false)

    init {
        index(false, accountId, symbol, saleDate)
    }
}

// Shares sold short (TODO 3.7), kept apart from Holdings so no holding goes below zero shares. [shares]
// and [proceeds] are the part still open; a fully covered one stays with 0 shares so its cover can be
// undone. Splits scale [shares]; [soldShares] and [soldProceeds] stay as they were sold.
object ShortSales : IntIdTable("ShortSale") {
    val accountId = reference("account_id", Accounts)
    val symbol = varchar("symbol", 20)
    val name = varchar("name", 255).nullable()
    val openedDate = long("opened_date")       // calendar date
    val shares = double("shares")
    val proceeds = long("proceeds")            // cents, after fees
    val soldShares = double("sold_shares")
    val soldProceeds = long("sold_proceeds")   // cents
    val importId = varchar("import_id", 255).nullable()
    val cashTransactionId = integer("cash_transaction_id").nullable() // the register row, which may be gone
    val recordedAt = long("recorded_at")

    init {
        index(false, accountId, symbol, openedDate)
    }
}

// Realized gains that aren't the sale of a lot (TODO 3.7): a buy to cover, one row per short sale it
// covered (kind COVER), and the part of a return of capital above a lot's cost (kind RETOFCAP).
object OtherGains : IntIdTable("OtherGain") {
    val accountId = reference("account_id", Accounts)
    val symbol = varchar("symbol", 20)
    val kind = varchar("kind", 20)             // OtherGainKind
    val startDate = long("start_date")         // when the short was opened, or the lot bought
    val gainDate = long("gain_date")           // when it was covered, or the payment made
    val shares = double("shares")
    val proceeds = long("proceeds")            // cents: from the short sale, or the excess over cost
    val costBasis = long("cost_basis")         // cents: paid to cover (fees included), or 0
    val sourceId = integer("source_id")        // the ShortSale or HoldingLot row; the lot may be gone
    val groupId = integer("group_id").nullable() // its cover's or payment's first row
    val covered = bool("covered").default(false) // as LotSales.covered
    val noForm1099B = bool("no_form_1099b").default(false) // as LotSales.noForm1099B
    val dateUnknown = bool("purchase_date_unknown").default(false)
    val importId = varchar("import_id", 255).nullable()
    val cashTransactionId = integer("cash_transaction_id").nullable()
    val recordedAt = long("recorded_at")

    init {
        index(false, accountId, symbol, gainDate)
    }
}

// Security prices
object SecurityPrices : IntIdTable("SecurityPrice") {
    val symbol = varchar("symbol", 20)
    val date = long("date")
    val price = long("price") // in cents
    // The quote source's previous-session close (cents), for "today's change". Null for manual prices.
    val previousClose = long("previous_close").nullable()

    init {
        uniqueIndex(symbol, date)
    }
}

// Symbols whose price was typed in by hand (TODO 0.44a). Automatic quote refreshes skip them until
// the user chooses "Use quotes again". A per-symbol table rather than a column on SecurityPrices:
// the flag belongs to the symbol, not to one day's price row (a quote for a later day would land in
// a new row), and it must not depend on which price row happens to be the latest. [setAt] is when
// the price was set (epoch millis). Cleared when the symbol's last holding goes.
object ManualPriceSymbols : org.jetbrains.exposed.v1.core.Table("ManualPriceSymbol") {
    val symbol = varchar("symbol", 20)
    val setAt = long("set_at")
    override val primaryKey = PrimaryKey(symbol)
}

// Scheduled/recurring transactions
object ScheduledTransactions : IntIdTable("ScheduledTransaction") {
    val accountId = reference("account_id", Accounts)
    val payeeId = reference("payee_id", Payees).nullable()
    val categoryId = reference("category_id", Categories).nullable()
    val amount = long("amount")
    val memo = text("memo").nullable()
    val frequency = varchar("frequency", 50) // DAILY, WEEKLY, BIWEEKLY, MONTHLY, YEARLY
    val nextDate = long("next_date")
    val endDate = long("end_date").nullable()
    val isActive = bool("is_active").default(true)
    // Intended day-of-month anchor (1-31) for MONTHLY/YEARLY schedules, so a "31st" schedule keeps
    // landing on month-end instead of permanently drifting to the 28th. Nullable for legacy rows.
    val dayOfMonth = integer("day_of_month").nullable()
    // Set when this schedule pays a LOAN account (TODO 2.9): entering it records a loan payment from
    // [accountId] split into principal/interest(/escrow) by the loan's amortization, not a plain row.
    val loanAccountId = reference("loan_account_id", Accounts).nullable()
}

// Transaction templates (for quick entry)
object TransactionTemplates : IntIdTable("TransactionTemplate") {
    val name = varchar("name", 255)
    val accountId = reference("account_id", Accounts).nullable()
    val payeeId = reference("payee_id", Payees).nullable()
    val categoryId = reference("category_id", Categories).nullable()
    val amount = long("amount").nullable()
    val memo = text("memo").nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
}

// Reconciliation sessions
object ReconciliationSessions : IntIdTable("ReconciliationSession") {
    val accountId = reference("account_id", Accounts)
    val statementDate = long("statement_date")
    val statementBalance = long("statement_balance")
    val isCompleted = bool("is_completed").default(false)
    val completedAt = long("completed_at").nullable()
    val createdAt = long("created_at")
}

// Portfolio snapshots for performance tracking
object PortfolioSnapshots : IntIdTable("PortfolioSnapshot") {
    val date = long("date") // timestamp (daily snapshot at market close)
    val totalValue = long("total_value") // in cents
    val totalCostBasis = long("total_cost_basis") // in cents
    val totalGainLoss = long("total_gain_loss") // in cents
    val snapshotType = varchar("snapshot_type", 20).default("DAILY") // DAILY, WEEKLY, MONTHLY
    // Cost of the holdings left out of [totalValue] because they had no price; null on older rows.
    val unpricedCostBasis = long("unpriced_cost_basis").nullable()

    init {
        uniqueIndex(date, snapshotType)
    }
}

// Individual holding snapshots (detailed tracking)
object HoldingSnapshots : IntIdTable("HoldingSnapshot") {
    val portfolioSnapshotId = reference("portfolio_snapshot_id", PortfolioSnapshots)
    val holdingId = reference("holding_id", Holdings).nullable() // nullable for migration compatibility
    val symbol = varchar("symbol", 20)
    val shares = double("shares")
    val costBasis = long("cost_basis") // in cents
    val marketValue = long("market_value") // in cents
    val price = long("price") // in cents
    // The wash-sale adjustment included in [costBasis]; null on older rows.
    val washAdjustment = long("wash_adjustment").nullable()
    // Set for an open short sale (TODO 3.7), whose shares, cost (what it was sold for) and value are negative.
    val shortSaleId = integer("short_sale_id").nullable()
}

// Dividend events
object DividendEvents : IntIdTable("DividendEvent") {
    val holdingId = reference("holding_id", Holdings)
    val symbol = varchar("symbol", 20)
    val paymentDate = long("payment_date")
    val amount = long("amount") // total dividend in cents
    val perShare = long("per_share") // dividend per share in cents
    val shares = double("shares") // number of shares at time of dividend
    val isReinvested = bool("is_reinvested").default(false)
}

// Detected subscriptions (recurring charges surfaced for awareness). See
// docs/superpowers/specs/2026-07-01-subscription-detection-design.md.
object DetectedSubscriptions : IntIdTable("DetectedSubscription") {
    val payeeId = reference("payee_id", Payees).nullable()
    val matchKey = varchar("match_key", 512).uniqueIndex()
    val cadence = varchar("cadence", 50)              // WEEKLY, BIWEEKLY, MONTHLY, YEARLY
    val status = varchar("status", 20).default("CANDIDATE") // CANDIDATE, CONFIRMED, DISMISSED
    val medianAmount = long("median_amount")          // absolute cents
    val minAmount = long("min_amount")
    val maxAmount = long("max_amount")
    val isVariable = bool("is_variable").default(false)
    val occurrenceCount = integer("occurrence_count")
    val firstSeen = long("first_seen")                // epoch millis
    val lastSeen = long("last_seen")
    val nextExpectedDate = long("next_expected_date")
    val confidence = integer("confidence")            // 0-100
    val isActive = bool("is_active").default(true)
    val origin = varchar("origin", 20).default("DETECTED")   // DETECTED, MANUAL
    val isPossible = bool("is_possible").default(false)      // near-miss tier (TODO 4.4)
    val scheduledTransactionId =                        // set by the action bridge; null otherwise
        reference("scheduled_transaction_id", ScheduledTransactions).nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
}

// Savings goals: target amount + optional deadline, progress = linked account's balance. The
// account link is nullable ONLY so account deletion can unlink (never silently delete) goals.
// See docs/superpowers/specs/2026-07-09-savings-goals-design.md.
object SavingsGoals : IntIdTable("SavingsGoal") {
    val name = varchar("name", 100)
    val targetAmount = long("target_amount")                     // cents, > 0
    val accountId = reference("account_id", Accounts).nullable()
    val deadline = long("deadline").nullable()                   // calendar date: UTC-midnight millis
    val createdAt = long("created_at")                           // epoch millis
    val archived = bool("archived").default(false)
}

// Repayment terms of a LOAN account (TODO 2.3); at most one row per account. The amount owed is the
// account's balance, not stored here. Account deletion removes the row (FK).
object LoanTermsTable : IntIdTable("LoanTerms") {
    val accountId = reference("account_id", Accounts).uniqueIndex()
    val annualRateMilliPercent = integer("annual_rate_milli_percent") // 6.125% = 6125
    val monthlyPayment = long("monthly_payment")                       // cents, principal + interest
    val paymentDay = integer("payment_day")                            // 1..31, clamped to month end
    val escrowPayment = long("escrow_payment").default(0L)             // cents of tax/insurance escrow (TODO 2.9)
}

// Adjustable-rate (ARM) changes of a loan (TODO 2.9): from effective_date on, payments use the new
// rate and, if set, the new principal + interest payment. One change per loan per date.
object LoanRateChanges : IntIdTable("LoanRateChange") {
    val accountId = reference("account_id", Accounts)
    val effectiveDate = long("effective_date")                         // UTC-midnight epoch millis
    val annualRateMilliPercent = integer("annual_rate_milli_percent")
    val monthlyPayment = long("monthly_payment").nullable()           // cents; null keeps the payment

    init {
        uniqueIndex(accountId, effectiveDate)
    }
}

// Target share of the portfolio per symbol, for rebalancing suggestions (TODO 3.4). Keyed by
// symbol, not holding, so a target covers the symbol across accounts and outlives selling it.
object TargetAllocations : org.jetbrains.exposed.v1.core.Table("TargetAllocation") {
    val symbol = varchar("symbol", 20)
    val targetBasisPoints = integer("target_basis_points") // 60% = 6000
    override val primaryKey = PrimaryKey(symbol)
}

// Portfolio-wide rebalancing settings (TODO 3.8): a single row, id = 1, written on first change.
object RebalanceSettings : org.jetbrains.exposed.v1.core.Table("RebalanceSetting") {
    val id = integer("id")
    val minTradeCents = long("min_trade_cents") // 0 = no minimum
    // TargetMode name: SYMBOL (per-symbol targets) or ASSET_CLASS (TODO 3.8).
    val targetMode = varchar("target_mode", 16).default("SYMBOL")
    override val primaryKey = PrimaryKey(id)
}

// Target share of the portfolio per asset class, for rebalancing by class (TODO 3.8). Kept apart
// from the per-symbol targets so switching modes loses neither.
object AssetClassTargets : org.jetbrains.exposed.v1.core.Table("AssetClassTarget") {
    val assetClass = varchar("asset_class", 16) // AssetClass name
    val targetBasisPoints = integer("target_basis_points")
    override val primaryKey = PrimaryKey(assetClass)
}

// The asset class a symbol belongs to (TODO 3.8); a symbol with no row counts as stocks. Keyed by
// symbol like TargetAllocations, so it covers the symbol across accounts and outlives selling it.
object SymbolAssetClasses : org.jetbrains.exposed.v1.core.Table("SymbolAssetClass") {
    val symbol = varchar("symbol", 20)
    val assetClass = varchar("asset_class", 16) // AssetClass name
    override val primaryKey = PrimaryKey(symbol)
}

// Named register searches (TODO 5.4). category_id has no foreign key on purpose: deleting a
// category needs no clean-up here, and a saved search whose category is gone applies without it.
object SavedSearches : IntIdTable("SavedSearch") {
    val name = varchar("name", 100).uniqueIndex()
    val query = text("query")
    val categoryId = long("category_id").nullable()
    val showCleared = bool("show_cleared")
    val showUncleared = bool("show_uncleared")
    val minAmount = long("min_amount").nullable()    // cents
    val maxAmount = long("max_amount").nullable()    // cents
    val startDate = long("start_date").nullable()    // calendar date (toStoredMillis)
    val endDate = long("end_date").nullable()        // calendar date (toStoredMillis)
}

// Per-account low-balance alert threshold overriding the default (TODO 4.7); cents. Account
// deletion removes the row (FK), see AccountRepositoryImpl.deleteAccount.
object AlertThresholds : org.jetbrains.exposed.v1.core.Table("AlertThreshold") {
    val accountId = reference("account_id", Accounts)
    val thresholdCents = long("threshold_cents")
    override val primaryKey = PrimaryKey(accountId)
}

// Alert options that aren't per account (TODO 4.7): a single row, id = 1, written on first change.
object AlertOptions : org.jetbrains.exposed.v1.core.Table("AlertOption") {
    val id = integer("id")
    val billWindowDays = integer("bill_window_days") // bills due this many days ahead are alerted
    override val primaryKey = PrimaryKey(id)
}

// Dashboard alerts the user dismissed or snoozed (TODO 4.7), keyed by alertKey(). Keys from
// earlier versions embed subscription and category names, so it lives here and not in the preferences file.
// hidden_until is the epoch day the alert comes back on; Long.MAX_VALUE means never.
object HiddenAlerts : org.jetbrains.exposed.v1.core.Table("HiddenAlert") {
    val alertKey = varchar("alert_key", 1024)
    val hiddenUntil = long("hidden_until")
    override val primaryKey = PrimaryKey(alertKey)
}

// Saved CSV column layouts: the mapping used for a successful CSV import, one per (account, header
// signature), so the next file with the same headers for that account needs only its preview checked.
// Mapped columns are stored by header name (with the index as a cache). Kept in the encrypted database
// because header names and account links describe the user's banks. Account deletion removes the
// rows (FK), see AccountRepositoryImpl.deleteAccount. Matching is done in Kotlin, not by SQL equality
// on the text columns.
object CsvLayouts : IntIdTable("CsvLayout") {
    val accountId = reference("account_id", Accounts)
    val headerSignature = text("header_signature")  // CsvHeaders.signature: normalized names joined
    val headers = text("headers")                    // header names as shown, joined by CsvHeaders.SEPARATOR
    val dateHeader = text("date_header")
    val dateIndex = integer("date_index")
    val descriptionHeader = text("description_header")
    val descriptionIndex = integer("description_index")
    val amountHeader = text("amount_header").nullable()
    val amountIndex = integer("amount_index").nullable()
    val debitHeader = text("debit_header").nullable()
    val debitIndex = integer("debit_index").nullable()
    val creditHeader = text("credit_header").nullable()
    val creditIndex = integer("credit_index").nullable()
    val memoHeader = text("memo_header").nullable()
    val memoIndex = integer("memo_index").nullable()
    val splitDebitCredit = bool("split_debit_credit")
    val dateFormat = varchar("date_format", 16)      // DateFormat name
    val flipSigns = bool("flip_signs")
    val lastUsedAt = long("last_used_at")            // epoch millis
}

// The folder watched for new bank files (TODO 5.10): one row, or none when it is off.
object WatchedFolders : IntIdTable("WatchedFolder") {
    val path = text("path")
}

// What was decided about each bank file, by its contents (FileOutcome). An undecided file has no row.
object ImportedFiles : IntIdTable("ImportedFile") {
    val fingerprint = varchar("fingerprint", 64).uniqueIndex() // SHA-256 of the file's text
    val name = text("name").nullable()               // null when chosen by hand: only its contents are known
    val outcome = varchar("outcome", 16)
    val sectionsDone = text("sections_done")         // indexes of its accounts already imported, e.g. "0,2"
    val sectionCount = integer("section_count")
    val refusedRows = integer("refused_rows")        // rows the last import couldn't apply
    val decidedAt = long("decided_at")               // epoch millis
}

// Which account a bank account's files were last imported into. Account deletion removes the rows.
object ImportSources : IntIdTable("ImportSource") {
    val sourceKey = varchar("source_key", 300).uniqueIndex() // see sourceKeyForAccountNumber / sourceKeyForFileName
    val accountId = reference("account_id", Accounts)
}

// One row per one-time data migration already applied to this database, so it never runs twice.
object SchemaMigrations : org.jetbrains.exposed.v1.core.Table("SchemaMigration") {
    val name = varchar("name", 100)
    val appliedAt = long("applied_at")
    override val primaryKey = PrimaryKey(name)
}
