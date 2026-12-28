package com.financeapp.data.fileimport

import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import kotlinx.datetime.LocalDate

class QifParser {

    private companion object {
        /**
         * QIF `!Type:` sections whose records are not bank-style transactions. `invst` records
         * (Buy/Sell/Div with a security, quantity and price) are read as brokerage activity instead
         * (TODO 3.7), and `security` records name each security's ticker.
         */
        val NON_TRANSACTION_TYPES = setOf("cat", "class", "memorized", "prices", "security", "invst")

        /** Import id suffix of the cash row an "X" brokerage action adds (TODO 3.7). */
        const val TRANSFER_SUFFIX = ":xfer"

        /** A QIF date (MM/DD/YY, MM/DD/YYYY, MM/DD'YY, MM-DD-YY, ...), or null if unreadable. */
        fun parseQifDateOrNull(dateStr: String): LocalDate? {
            val cleaned = dateStr.trim()

            return try {
                // QIF dates can be in various formats:
                // MM/DD/YY, MM/DD/YYYY, MM/DD'YY, MM-DD-YY, etc.
                // Quicken marks 20xx years with an apostrophe (MM/DD'YY); slash years use the shared pivot.
                val apostropheYear = cleaned.contains("'")
                val normalized = cleaned
                    .replace("'", "/")
                    .replace("-", "/")

                val parts = normalized.split("/")
                if (parts.size < 3) return null

                // Quicken pads single-digit fields with spaces ("1/ 5'24"), so trim each part.
                val month = parts[0].trim().toInt()
                val day = parts[1].trim().toInt()
                val yearToken = parts[2].trim()
                val year = if (apostropheYear && yearToken.length <= 2) 2000 + yearToken.toInt() else expandYear(yearToken)

                LocalDate(year, month, day)
            } catch (e: Exception) {
                null
            }
        }
    }

    fun parse(content: String): Result<List<ImportedTransaction>> = parseDetailed(content).map { it.transactions }

    /**
     * Like [parse], but also reports how many transaction records couldn't be read (e.g. a bad date
     * or a missing amount). Records in non-transaction sections (category/class lists, account
     * headers) are not transactions, so they are never counted as skipped.
     */
    fun parseDetailed(content: String): Result<ParsedImport> =
        parseSections(content).mapCatching { sections ->
            when (sections.size) {
                0 -> ParsedImport(emptyList(), 0)
                1 -> sections.single().let { ParsedImport(it.transactions, it.skippedRows, investmentTransactions = it.investmentTransactions) }
                else -> throw ImportError.ParseError(
                    "This file has transactions for ${sections.size} accounts " +
                        "(${sections.joinToString { it.accountName ?: "unnamed" }}). Import one account at a time."
                )
            }
        }

    /** One `!Account` block's transactions in a QIF file; [accountName] is its N line, if any. */
    data class AccountSection(
        val accountName: String?,
        val transactions: List<ImportedTransaction>,
        val skippedRows: Int,
        /** Brokerage activity from the block's `!Type:Invst` records (TODO 3.7). */
        val investmentTransactions: List<ImportedInvestmentTransaction> = emptyList()
    )

    /**
     * Splits the file by `!Account` header, so a multi-account Quicken export is read one account
     * at a time instead of merged. Account-list blocks with no transactions yield no section.
     */
    fun parseSections(content: String): Result<List<AccountSection>> {
        return try {
            val lines = content.removePrefix("\uFEFF").lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            if (lines.isEmpty()) {
                return Result.failure(ImportError.ParseError("Empty QIF file"))
            }

            // Sections in file order; records before any !Account header go to an unnamed one.
            val sections = mutableListOf<SectionBuilder>()
            var currentAccountName: String? = null
            var inTransactionSection = true
            var inAccountHeader = false
            var headerAccountName: String? = null
            var currentTransaction = QifTransaction()
            // Brokerage records (TODO 3.7) and the security list that gives their tickers.
            var inInvestmentSection = false
            var inSecuritySection = false
            var currentInvestment = QifInvestmentRecord()
            var securityName: String? = null
            var securitySymbol: String? = null
            val symbolsByName = mutableMapOf<String, String>()

            fun currentSection(): SectionBuilder =
                sections.lastOrNull()?.takeIf { it.accountName == currentAccountName }
                    ?: sections.firstOrNull { it.accountName == currentAccountName && currentAccountName != null }
                    ?: SectionBuilder(currentAccountName).also { sections.add(it) }

            fun finishRecord() {
                val raw = currentTransaction.toRawImported()
                when {
                    !inTransactionSection -> Unit
                    raw != null -> currentSection().raw.add(raw)
                    currentTransaction.hasTransactionFields -> currentSection().skipped++
                }
                currentTransaction = QifTransaction()
            }

            fun finishInvestmentRecord() {
                if (currentInvestment.hasFields) currentSection().investment.add(currentInvestment)
                currentInvestment = QifInvestmentRecord()
            }

            for (line in lines) {
                if (inInvestmentSection && !line.startsWith("!")) {
                    if (line == "^") finishInvestmentRecord() else currentInvestment.read(line)
                    continue
                }
                if (inSecuritySection && !line.startsWith("!")) {
                    when {
                        line == "^" -> {
                            val name = securityName
                            val symbol = securitySymbol
                            if (name != null && symbol != null) symbolsByName[name.lowercase()] = symbol
                            securityName = null
                            securitySymbol = null
                        }
                        line.startsWith("N") -> securityName = line.substring(1).trim().ifEmpty { null }
                        line.startsWith("S") -> securitySymbol = line.substring(1).trim().ifEmpty { null }
                    }
                    continue
                }
                if (line.startsWith("!")) {
                    // A new header ends any brokerage or security section.
                    if (inInvestmentSection) finishInvestmentRecord()
                    inInvestmentSection = false
                    inSecuritySection = false
                }
                if (inAccountHeader && !line.startsWith("!")) {
                    // Account header records: N is the account name, ^ ends one account entry.
                    when {
                        line == "^" -> { currentAccountName = headerAccountName; headerAccountName = null }
                        line.startsWith("N") -> headerAccountName = line.substring(1).trim().ifEmpty { null }
                    }
                    continue
                }
                when {
                    line.startsWith("!Type:", ignoreCase = true) -> {
                        // Section header: only some sections hold transactions.
                        if (inAccountHeader && headerAccountName != null) {
                            // An account header whose entry wasn't closed with ^ still names the account.
                            currentAccountName = headerAccountName
                            headerAccountName = null
                        }
                        inAccountHeader = false
                        val type = line.substringAfter(':').trim().lowercase()
                        inTransactionSection = type !in NON_TRANSACTION_TYPES
                        inInvestmentSection = type == "invst"
                        inSecuritySection = type == "security"
                    }
                    line.equals("!Account", ignoreCase = true) -> {
                        inAccountHeader = true
                        inTransactionSection = false
                    }
                    line.startsWith("!") -> {
                        // !Option:AutoSwitch, !Clear:AutoSwitch, ... — options, not transactions.
                        inAccountHeader = false
                        inTransactionSection = false
                    }
                    line == "^" -> finishRecord()
                    line.startsWith("D") -> {
                        currentTransaction.date = parseQifDateOrNull(line.substring(1))
                        currentTransaction.hasTransactionFields = true
                    }
                    line.startsWith("T") -> {
                        currentTransaction.amountT = parseQifAmount(line.substring(1))
                        currentTransaction.hasTransactionFields = true
                    }
                    line.startsWith("U") -> {
                        // U field is typically higher precision, prefer it over T
                        currentTransaction.amountU = parseQifAmount(line.substring(1))
                        currentTransaction.hasTransactionFields = true
                    }
                    line.startsWith("P") -> {
                        currentTransaction.payee = line.substring(1).trim()
                    }
                    line.startsWith("M") -> {
                        currentTransaction.memo = line.substring(1).trim()
                    }
                    line.startsWith("N") -> {
                        currentTransaction.checkNumber = line.substring(1).trim()
                    }
                    line.startsWith("C") -> {
                        currentTransaction.cleared = line.substring(1).trim()
                    }
                    line.startsWith("L") -> {
                        currentTransaction.category = line.substring(1).trim()
                    }
                    // Split lines: S (category), E (memo), $ (amount). A split ends at its $ line;
                    // S and E are optional, so an E with no S still opens a new split.
                    line.startsWith("S") -> {
                        currentTransaction.pendingSplit = PendingSplit(category = line.substring(1).trim().ifEmpty { null })
                    }
                    line.startsWith("E") -> {
                        val pending = currentTransaction.pendingSplit
                        val memo = line.substring(1).trim().ifEmpty { null }
                        if (pending == null || pending.memo != null) {
                            currentTransaction.pendingSplit = PendingSplit(memo = memo)
                        } else {
                            pending.memo = memo
                        }
                    }
                    line.startsWith("$") -> {
                        val pending = currentTransaction.pendingSplit ?: PendingSplit()
                        parseQifAmount(line.substring(1))?.let { amount ->
                            currentTransaction.splits.add(ImportedSplit(pending.category, pending.memo, amount))
                        }
                        currentTransaction.pendingSplit = null
                    }
                }
            }

            // Handle last record if the file doesn't end with ^
            if (currentTransaction.hasTransactionFields) finishRecord()
            if (inInvestmentSection) finishInvestmentRecord()

            Result.success(
                sections
                    .filter { it.raw.isNotEmpty() || it.skipped > 0 || it.investment.isNotEmpty() }
                    .map { section ->
                        val (investments, unreadable) = investmentRows(section.investment, symbolsByName)
                        AccountSection(section.accountName, section.raw.withStableFitIds("QIF"), section.skipped + unreadable, investments)
                    }
                    .filter { it.transactions.isNotEmpty() || it.skippedRows > 0 || it.investmentTransactions.isNotEmpty() }
            )
        } catch (e: Exception) {
            Result.failure(ImportError.ParseError("Couldn't read this QIF file. ${com.financeapp.ui.error.ErrorMessages.describe(e, "Check that it is a valid QIF export and try again.")}"))
        }
    }

    private fun parseQifAmount(amountStr: String): Long? {
        return AmountParser.parseToCents(amountStr)
    }

    private class SectionBuilder(val accountName: String?) {
        val raw = mutableListOf<RawImported>()
        val investment = mutableListOf<QifInvestmentRecord>()
        var skipped = 0
    }

    /**
     * Turns a block's `!Type:Invst` records into brokerage rows (TODO 3.7), with the number that
     * couldn't be read or aren't supported (options, grants, ...). Each row's id is derived from the
     * record's content, so re-importing the same file finds the rows already imported.
     */
    private fun investmentRows(
        records: List<QifInvestmentRecord>, symbolsByName: Map<String, String>
    ): Pair<List<ImportedInvestmentTransaction>, Int> {
        val rows = mutableListOf<ImportedInvestmentTransaction>()
        var unreadable = 0
        val occurrences = mutableMapOf<String, Int>()
        // The same row's id as older versions misread it, when that differs.
        val oldOccurrences = mutableMapOf<String, Int>()
        for (record in records) {
            val date = record.date
            val amount = record.amountU ?: record.amountT
            val keyName = listOf(record.action, record.security, record.quantityText, record.transferAccount).joinToString("|") { it ?: "" }
            val keyAmount = amount ?: 0L
            val converted = if (date == null) null else record.toRows(date, symbolsByName)
            if (date == null || converted == null) {
                unreadable++
                continue
            }
            val key = ImportFitId.contentKey(date, keyAmount, keyName, record.memo)
            val occurrence = occurrences.getOrElse(key) { 0 }
            occurrences[key] = occurrence + 1
            val fitId = ImportFitId.generate("QIFINV", date, keyAmount, keyName, record.memo, occurrence)
            val oldName = misreadAsUtf8(keyName)
            val oldMemo = record.memo?.let(::misreadAsUtf8)
            val oldKey = ImportFitId.contentKey(date, keyAmount, oldName, oldMemo)
            val oldOccurrence = oldOccurrences.getOrElse(oldKey) { 0 }
            oldOccurrences[oldKey] = oldOccurrence + 1
            val oldId = if (oldKey == key) null else ImportFitId.generate("QIFINV", date, keyAmount, oldName, oldMemo, oldOccurrence)
            converted.forEachIndexed { i, row ->
                val suffix = if (i == 0) "" else TRANSFER_SUFFIX
                rows += row.copy(fitId = fitId + suffix, legacyFitId = oldId?.plus(suffix), isCleared = isClearedMark(record.cleared))
            }
        }
        return rows to unreadable
    }

    /** One `!Type:Invst` record as written. */
    private class QifInvestmentRecord {
        var date: LocalDate? = null
        var action: String? = null
        var security: String? = null
        var price: java.math.BigDecimal? = null
        var quantityText: String? = null
        var amountT: Long? = null
        var amountU: Long? = null
        var payee: String? = null
        var memo: String? = null
        var transferAccount: String? = null
        var cleared: String? = null
        var hasFields = false

        fun read(line: String) {
            val value = line.substring(1).trim()
            hasFields = true
            when (line[0]) {
                'D' -> date = parseQifDateOrNull(value)
                'N' -> action = value.ifEmpty { null }
                'Y' -> security = value.ifEmpty { null }
                'I' -> price = AmountParser.parseDecimal(value)
                'Q' -> quantityText = value.replace(",", "").ifEmpty { null }
                'T' -> amountT = AmountParser.parseToCents(value)
                'U' -> amountU = AmountParser.parseToCents(value)
                'P' -> payee = value.ifEmpty { null }
                'M' -> memo = value.ifEmpty { null }
                'L' -> transferAccount = value.removePrefix("[").substringBefore("]").substringBefore("/").trim().ifEmpty { null }
                'C' -> cleared = value.ifEmpty { null }
                else -> Unit // O (commission, already in T), $ (the transfer amount, = T)
            }
        }

        private val quantity: Double? get() = quantityText?.toDoubleOrNull()?.let { kotlin.math.abs(it) }?.takeIf { it > 0.0 && it.isFinite() }

        /**
         * The rows this record makes: the activity itself, then, for an "X" action (paid from or
         * into another account), the cash moving in or out that offsets it here. Null when the
         * record can't be read or its action isn't supported.
         */
        fun toRows(date: LocalDate, symbolsByName: Map<String, String>): List<ImportedInvestmentTransaction>? {
            val raw = action?.lowercase() ?: return null
            val isTransfer = raw.endsWith("x") && raw !in setOf("xin", "xout")
            val base = if (isTransfer) raw.dropLast(1) else raw
            val amount = (amountU ?: amountT)?.let { kotlin.math.abs(it) }
            val name = security?.take(MAX_SECURITY_NAME_LENGTH)
            val symbol = security?.let { symbolFor(symbolsByName[it.lowercase()] ?: it) }
            val other = transferAccount ?: "another account"

            fun row(action: InvestmentAction, cents: Long, shares: Double = 0.0, incomeType: String? = null, text: String? = memo) =
                ImportedInvestmentTransaction("", date, action, symbol, name, shares, cents, incomeType, text)
            fun cash(cents: Long, text: String?) = ImportedInvestmentTransaction("", date, InvestmentAction.CASH, null, null, 0.0, cents, memo = text)
            fun traded(action: InvestmentAction, incomeType: String? = null): ImportedInvestmentTransaction? {
                val shares = quantity ?: return null
                if (symbol == null) return null
                return row(action, amount ?: return null, shares, incomeType)
            }
            fun income(type: String) = amount?.let { row(InvestmentAction.INCOME, it, incomeType = type) }

            // A contribution or withdrawal (retirement accounts) through another account is the cash
            // moving in or out itself, so it is one row; without the X there is no cash to move.
            if (base == "contrib" || base == "withdrw") {
                if (!isTransfer) return null
                val cents = amount ?: return null
                return listOf(
                    if (base == "contrib") cash(cents, payee ?: memo ?: "Contribution from $other")
                    else cash(-cents, payee ?: memo ?: "Withdrawal to $other")
                )
            }
            val main: ImportedInvestmentTransaction = when (base) {
                "buy" -> traded(InvestmentAction.BUY)
                "sell" -> traded(InvestmentAction.SELL)
                "shtsell" -> traded(InvestmentAction.SELL_SHORT)
                "cvrshrt" -> traded(InvestmentAction.BUY_TO_COVER)
                "div" -> if (symbol == null) null else income("DIV")
                "intinc" -> income("INTEREST")
                // Mid-term gains (a 1997-98 US holding period) were long-term gains.
                "cglong", "cgmid" -> income("CGLONG")
                "cgshort" -> income("CGSHORT")
                "miscinc" -> income("MISC")
                "reinvdiv" -> traded(InvestmentAction.REINVEST, "DIV")
                "reinvint" -> traded(InvestmentAction.REINVEST, "INTEREST")
                "reinvlg", "reinvmd" -> traded(InvestmentAction.REINVEST, "CGLONG")
                "reinvsh" -> traded(InvestmentAction.REINVEST, "CGSHORT")
                "shrsin" -> {
                    val shares = quantity ?: return null
                    if (symbol == null) return null
                    // T is the cost basis of the shares; without it, the price times the shares.
                    val cost = amount ?: price?.let { AmountParser.dollarsToCents(it.multiply(java.math.BigDecimal.valueOf(shares))) } ?: return null
                    row(InvestmentAction.SHARES_IN, cost, shares)
                }
                "shrsout" -> {
                    val shares = quantity ?: return null
                    if (symbol == null) return null
                    row(InvestmentAction.SHARES_OUT, 0L, shares)
                }
                // Quicken writes a split as new shares per 10 old: Q20 is 2-for-1.
                "stksplit" -> {
                    val perTen = quantity ?: return null
                    if (symbol == null) return null
                    row(InvestmentAction.SPLIT, 0L).copy(splitRatio = perTen / 10.0)
                }
                "rtrncap" -> {
                    if (symbol == null) return null
                    row(InvestmentAction.RETURN_OF_CAPITAL, amount?.takeIf { it > 0L } ?: return null)
                }
                "xin" -> cash(amount ?: return null, payee ?: memo ?: "Transfer from $other")
                "xout" -> cash(-(amount ?: return null), payee ?: memo ?: "Transfer to $other")
                "cash" -> cash(amountU ?: amountT ?: return null, payee ?: memo ?: "Cash")
                "miscexp" -> cash(-(amount ?: return null), payee ?: memo ?: "Expense")
                "margint" -> cash(-(amount ?: return null), payee ?: memo ?: "Margin interest")
                else -> null
            } ?: return null
            if (!isTransfer) return listOf(main)
            // The cash came from (or went to) another account, so it moves in (or out) here too.
            val cashIn = when (main.action) {
                InvestmentAction.BUY, InvestmentAction.BUY_TO_COVER -> true
                InvestmentAction.CASH -> main.amount < 0L // an expense paid from elsewhere
                InvestmentAction.SELL, InvestmentAction.SELL_SHORT, InvestmentAction.INCOME, InvestmentAction.RETURN_OF_CAPITAL -> false
                else -> return null // e.g. a reinvestment or split has no cash to move
            }
            val moved = if (main.action == InvestmentAction.CASH) kotlin.math.abs(main.amount) else main.amount
            return listOf(main, if (cashIn) cash(moved, "Transfer from $other") else cash(-moved, "Transfer to $other"))
        }
    }

    private class PendingSplit(var category: String? = null, var memo: String? = null)

    private data class QifTransaction(
        var date: LocalDate? = null,
        var amountT: Long? = null,  // T field - standard amount
        var amountU: Long? = null,  // U field - higher precision amount
        var payee: String? = null,
        var memo: String? = null,
        var checkNumber: String? = null,
        var cleared: String? = null,
        var category: String? = null,
        val splits: MutableList<ImportedSplit> = mutableListOf(),
        var pendingSplit: PendingSplit? = null,
        // Saw a D/T/U line, i.e. this record is meant to be a transaction.
        var hasTransactionFields: Boolean = false
    ) {
        fun toRawImported(): RawImported? {
            val d = date ?: return null
            // Prefer U (higher precision) over T when both are present
            val a = amountU ?: amountT ?: return null
            val payeeGiven = !payee.isNullOrBlank()
            val name = payee?.ifBlank { null } ?: memo?.ifBlank { null } ?: "Unknown"
            val isReconciled = isReconciledMark(cleared)

            val type = if (a >= 0) TransactionType.CREDIT else TransactionType.DEBIT

            return RawImported(
                date = d,
                amount = a,
                name = name,
                memo = if (payeeGiven) memo else null,
                checkNumber = checkNumber,
                type = type,
                splits = splits.toList(),
                category = category?.ifEmpty { null },
                payeeGiven = payeeGiven,
                isCleared = isClearedMark(cleared),
                isReconciled = isReconciled,
                // Blank lines used to count as text; the id is still derived from them.
                idName = payee ?: memo ?: "Unknown",
                idMemo = if (payee != null) memo else null
            )
        }
    }
}

/** Quicken marks a cleared row "*" or "c", and a reconciled one "X" or "R". */
private fun isReconciledMark(mark: String?): Boolean = mark?.lowercase() in setOf("x", "r")

private fun isClearedMark(mark: String?): Boolean = isReconciledMark(mark) || mark?.lowercase() in setOf("*", "c")
