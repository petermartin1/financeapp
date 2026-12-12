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
    fun parseDetailed(content: String): Result<ParsedImport> {
        return try {
            val lines = content.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            if (lines.isEmpty()) {
                return Result.failure(ImportError.ParseError("Empty QIF file"))
            }

            val rawTransactions = mutableListOf<RawImported>()
            var skipped = 0
            var inTransactionSection = true
            var currentTransaction = QifTransaction()

            fun finishRecord() {
                val raw = currentTransaction.toRawImported()
                when {
                    !inTransactionSection -> Unit
                    raw != null -> rawTransactions.add(raw)
                    currentTransaction.hasTransactionFields -> skipped++
                }
                currentTransaction = QifTransaction()
            }

            for (line in lines) {
                when {
                    line.startsWith("!Type:") -> {
                        // Section header: only some sections hold transactions.
                        inTransactionSection = line.substringAfter("!Type:").trim().lowercase() !in NON_TRANSACTION_TYPES
                    }
                    line.startsWith("!") -> {
                        // !Account, !Option:AutoSwitch, ... — account lists and options, not transactions.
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

            Result.success(ParsedImport(rawTransactions.withStableFitIds("QIF"), skipped))
        } catch (e: Exception) {
            Result.failure(ImportError.ParseError("Failed to parse QIF: ${e.message}"))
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
