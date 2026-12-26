package com.financeapp.data.backup

import com.financeapp.data.fileimport.loadCategoriesForSplits
import com.financeapp.domain.reporting.categoryPathName
import com.financeapp.domain.reporting.csvField

import com.financeapp.domain.time.toCalendarDate
import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.AnnualBudgets
import com.financeapp.db.schema.Budgets
import com.financeapp.db.schema.Categories
import com.financeapp.db.schema.Payees
import com.financeapp.db.schema.SplitItems
import com.financeapp.db.schema.Transactions
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.ExportFormat
import com.financeapp.domain.model.ExportOptions
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class ExportRepository(
    private val database: Database
) {

    fun exportTransactions(options: ExportOptions): Pair<String, Int> {
        return when (options.format) {
            ExportFormat.CSV -> exportToCsv(options)
            ExportFormat.OFX -> exportToOfx(options)
        }
    }

    private fun exportToCsv(options: ExportOptions): Pair<String, Int> = transaction(database) {
        val transactions = if (options.accountId != null) {
            Transactions.selectAll().where { Transactions.accountId eq options.accountId.toInt() }.toList()
        } else {
            Transactions.selectAll().toList()
        }

        val accounts = Accounts.selectAll().associate { it[Accounts.id].value.toLong() to it[Accounts.name] }
        val categories = categoryPaths()
        val payees = Payees.selectAll().associate { it[Payees.id].value.toLong() to it[Payees.name] }
        // A split transaction is written as one row per split line (TODO 0.49).
        val splitsByTx = SplitItems.selectAll().orderBy(SplitItems.id to SortOrder.ASC)
            .groupBy { it[SplitItems.transactionId].value.toLong() }
        // The other side of a transfer, by its transaction id, so each row can name that account.
        val transferIds = transactions.mapNotNull { it[Transactions.transferId]?.value }
        val transferAccountOf: Map<Long, Long> = if (transferIds.isEmpty()) emptyMap() else Transactions
            .selectAll()
            .where { Transactions.id inList transferIds }
            .associate { it[Transactions.id].value.toLong() to it[Transactions.accountId].value.toLong() }

        val sb = StringBuilder()
        sb.appendLine("Date,Account,Payee,Category,Amount,Memo,Cleared,Reconciled,Transfer")

        var count = 0
        transactions.forEach { tx ->
            if (!options.includeCleared && tx[Transactions.isCleared]) return@forEach
            if (!options.includeReconciled && tx[Transactions.isReconciled]) return@forEach

            val date = formatDate(tx[Transactions.date])
            val account = escapeCsv(accounts[tx[Transactions.accountId].value.toLong()] ?: "")
            val payee = escapeCsv(tx[Transactions.payeeId]?.value?.toLong()?.let { payees[it] } ?: "")
            val txMemo = tx[Transactions.memo]
            val cleared = if (tx[Transactions.isCleared]) "Y" else "N"
            val reconciled = if (tx[Transactions.isReconciled]) "Y" else "N"
            val transfer = escapeCsv(
                tx[Transactions.transferId]?.value?.toLong()
                    ?.let { transferAccountOf[it] }?.let { accounts[it] } ?: ""
            )

            fun row(categoryId: Long?, cents: Long, memo: String?) {
                val category = escapeCsv(categoryId?.let { categories[it] } ?: "")
                val amount = formatAmount(cents)
                val memoText = escapeCsv(memo ?: "")
                sb.appendLine("$date,$account,$payee,$category,$amount,$memoText,$cleared,$reconciled,$transfer")
            }

            val splits = splitsByTx[tx[Transactions.id].value.toLong()]
            if (splits.isNullOrEmpty()) {
                row(tx[Transactions.categoryId]?.value?.toLong(), tx[Transactions.amount], txMemo)
            } else {
                splits.forEach { split ->
                    row(split[SplitItems.categoryId]?.value?.toLong(), split[SplitItems.amount], split[SplitItems.memo] ?: txMemo)
                }
            }
            count++
        }

        sb.toString() to count
    }

    private fun exportToOfx(options: ExportOptions): Pair<String, Int> = transaction(database) {
        val transactions = if (options.accountId != null) {
            Transactions.selectAll().where { Transactions.accountId eq options.accountId.toInt() }.toList()
        } else {
            Transactions.selectAll().toList()
        }

        val accounts = Accounts.selectAll().toList()
        val payees = Payees.selectAll().associate { it[Payees.id].value.toLong() to it[Payees.name] }

        val sb = StringBuilder()
        sb.appendLine("OFXHEADER:100")
        sb.appendLine("DATA:OFXSGML")
        sb.appendLine("VERSION:102")
        sb.appendLine("SECURITY:NONE")
        // The file is written as UTF-8 (FilePicker uses writeText), so say so rather than claim
        // Windows-1252 and garble non-ASCII payee names (TODO 0.52).
        sb.appendLine("ENCODING:UTF-8")
        sb.appendLine("CHARSET:NONE")
        sb.appendLine("COMPRESSION:NONE")
        sb.appendLine("OLDFILEUID:NONE")
        sb.appendLine("NEWFILEUID:NONE")
        sb.appendLine()
        sb.appendLine("<OFX>")
        // OFX 1.02 requires a sign-on response before any statement (TODO 0.52).
        sb.appendLine("<SIGNONMSGSRSV1>")
        sb.appendLine("<SONRS>")
        sb.appendLine(OFX_STATUS_OK)
        sb.appendLine("<DTSERVER>${formatOfxDate(kotlin.time.Clock.System.now().toEpochMilliseconds())}</DTSERVER>")
        sb.appendLine("<LANGUAGE>ENG</LANGUAGE>")
        sb.appendLine("</SONRS>")
        sb.appendLine("</SIGNONMSGSRSV1>")

        val today = formatOfxDate(kotlin.time.Clock.System.now().toEpochMilliseconds())
        var totalCount = 0
        val bankStatements = StringBuilder()
        val cardStatements = StringBuilder()

        // Group transactions by account
        val txByAccount = transactions.groupBy { it[Transactions.accountId].value.toLong() }

        accounts.forEach { account ->
            val accountId = account[Accounts.id].value.toLong()
            val accountTxs = txByAccount[accountId] ?: return@forEach
            val isCard = account[Accounts.type] == AccountType.CREDIT_CARD.name

            val stmt = StringBuilder()
            val dates = mutableListOf<String>()
            accountTxs.forEach { tx ->
                if (!options.includeCleared && tx[Transactions.isCleared]) return@forEach
                if (!options.includeReconciled && tx[Transactions.isReconciled]) return@forEach

                val amount = tx[Transactions.amount]
                dates += formatOfxDate(tx[Transactions.date])
                // Payee, else the bank's text, else the memo, as the register titles it.
                val payeeName = tx[Transactions.payeeId]?.value?.toLong()?.let { payees[it] }
                    ?: tx[Transactions.importedName]?.takeIf { it.isNotBlank() }
                    ?: tx[Transactions.memo]?.takeIf { it.isNotBlank() }
                    ?: "Unknown"
                // The format allows 32 characters; a longer name is kept whole in the memo when that is free.
                val name = payeeName.take(MAX_OFX_NAME_LENGTH).trim()
                val memo = tx[Transactions.memo]?.takeIf { it.isNotBlank() } ?: payeeName.takeIf { it.length > MAX_OFX_NAME_LENGTH }
                // Keep the bank's own FITID for imported rows, so re-importing this export into the
                // same account deduplicates against them; locally-entered rows get a local id.
                val fitId = tx[Transactions.importId] ?: "LOCAL-${tx[Transactions.id].value}"

                stmt.appendLine("<STMTTRN>")
                val trnType = when {
                    tx[Transactions.transferId] != null -> "XFER"
                    amount >= 0 -> "CREDIT"
                    else -> "DEBIT"
                }
                stmt.appendLine("<TRNTYPE>$trnType</TRNTYPE>")
                stmt.appendLine("<DTPOSTED>${formatOfxDate(tx[Transactions.date])}</DTPOSTED>")
                stmt.appendLine("<TRNAMT>${formatAmountFromCents(amount)}</TRNAMT>")
                stmt.appendLine("<FITID>${escapeXml(fitId)}</FITID>")
                stmt.appendLine("<NAME>${escapeXml(name)}</NAME>")
                memo?.let { stmt.appendLine("<MEMO>${escapeXml(it)}</MEMO>") }
                stmt.appendLine("</STMTTRN>")
                totalCount++
            }

            // OFX requires a date range on every transaction list and a ledger balance on every statement.
            // The balance is the account's own, whatever rows the options leave out of the file.
            val dateRange = "<DTSTART>${dates.minOrNull() ?: today}</DTSTART>\n<DTEND>${dates.maxOrNull() ?: today}</DTEND>"
            val balance = accountTxs.sumOf { it[Transactions.amount] }
            val balanceDate = maxOf(today, accountTxs.maxOf { formatOfxDate(it[Transactions.date]) })
            val ledgerBalance = "<LEDGERBAL>\n<BALAMT>${formatAmountFromCents(balance)}</BALAMT>\n<DTASOF>$balanceDate</DTASOF>\n</LEDGERBAL>"

            // Credit cards use OFX's credit-card statement (CCSTMTRS/CCACCTFROM); bank ACCTTYPE only
            // allows CHECKING/SAVINGS/MONEYMRKT/CREDITLINE, so other local types are mapped (M21).
            if (isCard) {
                cardStatements.appendLine("<CCSTMTTRNRS>")
                cardStatements.appendLine("<TRNUID>0</TRNUID>")
                cardStatements.appendLine(OFX_STATUS_OK)
                cardStatements.appendLine("<CCSTMTRS>")
                cardStatements.appendLine("<CURDEF>${account[Accounts.currency]}</CURDEF>")
                cardStatements.appendLine("<CCACCTFROM>")
                cardStatements.appendLine("<ACCTID>$accountId</ACCTID>")
                cardStatements.appendLine("</CCACCTFROM>")
                cardStatements.appendLine("<BANKTRANLIST>")
                cardStatements.appendLine(dateRange)
                cardStatements.append(stmt)
                cardStatements.appendLine("</BANKTRANLIST>")
                cardStatements.appendLine(ledgerBalance)
                cardStatements.appendLine("</CCSTMTRS>")
                cardStatements.appendLine("</CCSTMTTRNRS>")
            } else {
                bankStatements.appendLine("<STMTTRNRS>")
                bankStatements.appendLine("<TRNUID>0</TRNUID>")
                bankStatements.appendLine(OFX_STATUS_OK)
                bankStatements.appendLine("<STMTRS>")
                bankStatements.appendLine("<CURDEF>${account[Accounts.currency]}</CURDEF>")
                bankStatements.appendLine("<BANKACCTFROM>")
                bankStatements.appendLine("<BANKID>000000000</BANKID>")
                bankStatements.appendLine("<ACCTID>$accountId</ACCTID>")
                bankStatements.appendLine("<ACCTTYPE>${ofxBankAccountType(account[Accounts.type])}</ACCTTYPE>")
                bankStatements.appendLine("</BANKACCTFROM>")
                bankStatements.appendLine("<BANKTRANLIST>")
                bankStatements.appendLine(dateRange)
                bankStatements.append(stmt)
                bankStatements.appendLine("</BANKTRANLIST>")
                bankStatements.appendLine(ledgerBalance)
                bankStatements.appendLine("</STMTRS>")
                bankStatements.appendLine("</STMTTRNRS>")
            }
        }

        if (bankStatements.isNotEmpty()) {
            sb.appendLine("<BANKMSGSRSV1>")
            sb.append(bankStatements)
            sb.appendLine("</BANKMSGSRSV1>")
        }
        if (cardStatements.isNotEmpty()) {
            sb.appendLine("<CREDITCARDMSGSRSV1>")
            sb.append(cardStatements)
            sb.appendLine("</CREDITCARDMSGSRSV1>")
        }
        sb.appendLine("</OFX>")

        sb.toString() to totalCount
    }

    /** Each category's name with its parents' ("Auto > Insurance"), by id. Call inside a DB transaction. */
    private fun categoryPaths(): Map<Long, String> {
        val byId = loadCategoriesForSplits().associateBy { it.id }
        return byId.mapValues { (_, category) -> categoryPathName(category, byId, separator = " > ") }
    }

    fun exportAccounts(): Pair<String, Int> = transaction(database) {
        val accounts = Accounts.selectAll().toList()

        val sb = StringBuilder()
        sb.appendLine("Name,Type,Institution,Currency,Active")

        accounts.forEach { account ->
            val name = escapeCsv(account[Accounts.name])
            val institution = escapeCsv(account[Accounts.institution] ?: "")
            val currency = escapeCsv(account[Accounts.currency])
            val active = if (account[Accounts.isActive]) "Y" else "N"
            sb.appendLine("$name,${account[Accounts.type]},$institution,$currency,$active")
        }

        sb.toString() to accounts.size
    }

    fun exportCategories(): Pair<String, Int> = transaction(database) {
        val categories = Categories.selectAll().toList()

        val sb = StringBuilder()
        sb.appendLine("Name,Type,Icon,Color")
        val paths = categoryPaths()

        categories.forEach { category ->
            val name = escapeCsv(paths.getValue(category[Categories.id].value.toLong()))
            val icon = escapeCsv(category[Categories.icon] ?: "")
            val color = escapeCsv(category[Categories.color] ?: "")
            sb.appendLine("$name,${category[Categories.type]},$icon,$color")
        }

        sb.toString() to categories.size
    }

    fun exportBudgets(): Pair<String, Int> = transaction(database) {
        val categories = categoryPaths()

        // Query all budgets at once and sort in code
        val allBudgets = Budgets
            .selectAll()
            .orderBy(Budgets.year to SortOrder.ASC, Budgets.month to SortOrder.ASC, Budgets.categoryId to SortOrder.ASC)
            .toList()

        // Annual budgets (TODO 4.6) follow the monthly ones, with a blank month and Period "Annual".
        val annualBudgets = AnnualBudgets
            .selectAll()
            .orderBy(AnnualBudgets.year to SortOrder.ASC, AnnualBudgets.categoryId to SortOrder.ASC)
            .toList()

        val sb = StringBuilder()
        sb.appendLine("Category,Amount,Year,Month,Period")

        allBudgets.forEach { budget ->
            val categoryId = budget[Budgets.categoryId].value.toLong()
            val categoryName = escapeCsv(categories[categoryId] ?: "Unknown")
            val amount = formatAmountFromCents(budget[Budgets.amount])
            val year = budget[Budgets.year]
            val month = budget[Budgets.month]
            sb.appendLine("$categoryName,$amount,$year,$month,Monthly")
        }
        annualBudgets.forEach { budget ->
            val categoryName = escapeCsv(categories[budget[AnnualBudgets.categoryId].value.toLong()] ?: "Unknown")
            val amount = formatAmountFromCents(budget[AnnualBudgets.amount])
            sb.appendLine("$categoryName,$amount,${budget[AnnualBudgets.year]},,Annual")
        }

        sb.toString() to (allBudgets.size + annualBudgets.size)
    }

    private fun ofxBankAccountType(localType: String): String = when (localType) {
        AccountType.SAVINGS.name -> "SAVINGS"
        AccountType.INVESTMENT.name -> "MONEYMRKT"   // the account's cash side
        // OFX 1.02 has no loan statement (LOANMSGSRSV1/LOANACCTFROM arrived in OFX 2.1, so they can't
        // appear in this VERSION:102 file). CREDITLINE is the 1.02 bank type for money owed, so
        // importers treat the account as a liability with the same signs (TODO 2.9).
        AccountType.LOAN.name -> "CREDITLINE"
        else -> "CHECKING"                           // CHECKING, CASH
    }

    private fun formatDate(millis: Long): String {
        val dt = millis.toCalendarDate()
        return "${dt.year}-${dt.monthNumber.toString().padStart(2, '0')}-${dt.dayOfMonth.toString().padStart(2, '0')}"
    }

    private fun formatOfxDate(millis: Long): String {
        val dt = millis.toCalendarDate()
        return "${dt.year}${dt.monthNumber.toString().padStart(2, '0')}${dt.dayOfMonth.toString().padStart(2, '0')}"
    }

    private fun formatAmount(cents: Long): String {
        return formatAmountFromCents(cents)
    }

    /**
     * Format cents as a decimal string using integer-only math to avoid
     * floating-point precision issues.
     */
    private fun formatAmountFromCents(cents: Long): String {
        val sign = if (cents < 0) "-" else ""
        val absCents = kotlin.math.abs(cents)
        val dollars = absCents / 100
        val remainder = absCents % 100
        return "$sign$dollars.${remainder.toString().padStart(2, '0')}"
    }

    private fun escapeCsv(raw: String): String = csvField(raw)

    private fun escapeXml(value: String): String {
        return value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}

private const val OFX_STATUS_OK = "<STATUS><CODE>0</CODE><SEVERITY>INFO</SEVERITY></STATUS>"

/** The longest NAME an OFX transaction may have. */
private const val MAX_OFX_NAME_LENGTH = 32
