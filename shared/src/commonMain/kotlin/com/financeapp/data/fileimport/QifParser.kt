package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate

class QifParser {

    private companion object {
        /**
         * QIF `!Type:` sections whose records are not bank-style transactions. `invst` records
         * (Buy/Sell/Div with a security, quantity and price) would otherwise read as plain deposits,
         * so they are skipped until investment import exists.
         */
        val NON_TRANSACTION_TYPES = setOf("cat", "class", "memorized", "prices", "security", "invst")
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
                1 -> ParsedImport(sections.single().transactions, sections.single().skippedRows)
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
        val skippedRows: Int
    )

    /**
     * Splits the file by `!Account` header, so a multi-account Quicken export is read one account
     * at a time instead of merged. Account-list blocks with no transactions yield no section.
     */
    fun parseSections(content: String): Result<List<AccountSection>> {
        return try {
            val lines = content.lines()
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

            for (line in lines) {
                if (inAccountHeader && !line.startsWith("!")) {
                    // Account header records: N is the account name, ^ ends one account entry.
                    when {
                        line == "^" -> { currentAccountName = headerAccountName; headerAccountName = null }
                        line.startsWith("N") -> headerAccountName = line.substring(1).trim().ifEmpty { null }
                    }
                    continue
                }
                when {
                    line.startsWith("!Type:") -> {
                        // Section header: only some sections hold transactions.
                        if (inAccountHeader && headerAccountName != null) {
                            // An account header whose entry wasn't closed with ^ still names the account.
                            currentAccountName = headerAccountName
                            headerAccountName = null
                        }
                        inAccountHeader = false
                        inTransactionSection = line.substringAfter("!Type:").trim().lowercase() !in NON_TRANSACTION_TYPES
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
                        currentTransaction.date = parseQifDate(line.substring(1))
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

            Result.success(
                sections
                    .filter { it.raw.isNotEmpty() || it.skipped > 0 }
                    .map { AccountSection(it.accountName, it.raw.withStableFitIds("QIF"), it.skipped) }
            )
        } catch (e: Exception) {
            Result.failure(ImportError.ParseError("Couldn't read this QIF file. ${com.financeapp.ui.error.ErrorMessages.describe(e, "Check that it is a valid QIF export and try again.")}"))
        }
    }

    private fun parseQifDate(dateStr: String): LocalDate? {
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

    private fun parseQifAmount(amountStr: String): Long? {
        return AmountParser.parseToCents(amountStr)
    }

    private class SectionBuilder(val accountName: String?) {
        val raw = mutableListOf<RawImported>()
        var skipped = 0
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
            val name = payee ?: memo ?: "Unknown"

            val type = if (a >= 0) TransactionType.CREDIT else TransactionType.DEBIT

            return RawImported(
                date = d,
                amount = a,
                name = name,
                memo = if (payee != null) memo else null,
                checkNumber = checkNumber,
                type = type,
                splits = splits.toList(),
                category = category?.ifEmpty { null }
            )
        }
    }
}
