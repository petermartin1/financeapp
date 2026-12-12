package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate

class OfxParser {

    /**
     * Parses a file holding exactly one account statement. A file with statements for several
     * accounts is refused rather than merged into one account; use [parseStatements] to read
     * each account separately.
     */
    fun parse(content: String): Result<ImportResult> =
        parseStatements(content).mapCatching { statements ->
            statements.singleOrNull() ?: throw ImportError.ParseError(
                "This file has statements for ${statements.size} accounts " +
                    "(${statements.joinToString { it.account.accountId }}). Import one account at a time."
            )
        }

    /** Parses every account statement (STMTRS / CCSTMTRS) in the file, each with its own rows. */
    fun parseStatements(content: String): Result<List<ImportResult>> {
        return try {
            // Normalize SGML to be more parseable
            val normalized = normalizeOfx(content)

            val statementRegex = Regex(
                "<(CCSTMTRS|STMTRS)>(.*?)</\\1>",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            )
            val blocks = statementRegex.findAll(normalized)
                .map { it.groupValues[1].equals("CCSTMTRS", ignoreCase = true) to it.groupValues[2] }
                .toList()
                // A file without statement aggregates is read as a single statement.
                .ifEmpty { listOf(normalized.contains("<CCACCTFROM>", ignoreCase = true) to normalized) }

            Result.success(blocks.map { (isCreditCard, block) -> parseStatement(block, isCreditCard) })
        } catch (e: Exception) {
            Result.failure(ImportError.ParseError("Failed to parse OFX: ${e.message}"))
        }
    }

    private fun parseStatement(block: String, isCreditCard: Boolean): ImportResult {
        val account = if (isCreditCard || block.contains("<CCACCTFROM>", ignoreCase = true)) {
            parseCreditCardAccount(block)
        } else {
            parseBankAccount(block)
        }

        val (transactions, skipped) = parseTransactions(block)
        val (startDate, endDate) = parseDateRange(block)

        return ImportResult(
            account = account,
            transactions = transactions,
            startDate = startDate,
            endDate = endDate,
            skippedTransactions = skipped
        )
    }

    private fun normalizeOfx(content: String): String {
        // Remove headers (everything before <OFX>)
        val ofxStart = content.indexOf("<OFX>")
        if (ofxStart == -1) {
            throw ImportError.ParseError("No <OFX> tag found")
        }

        var ofx = content.substring(ofxStart)

        // SGML allows unclosed tags - convert to self-closing or add closing tags
        // This is a simplified approach for common OFX patterns
        val tagsToClose = listOf(
            "DTSERVER", "LANGUAGE", "DTSTART", "DTEND", "DTPOSTED", "DTUSER",
            "TRNAMT", "FITID", "NAME", "MEMO", "CHECKNUM", "TRNTYPE", "SIC",
            "BANKID", "ACCTID", "ACCTTYPE", "CURDEF", "BALAMT", "DTASOF",
            "ACCTID", "SEVERITY", "CODE", "MESSAGE"
        )

        for (tag in tagsToClose) {
            // Match <TAG>value without closing tag
            // Lookahead for next tag (any case) or closing tag
            val regex = Regex("<$tag>([^<]*?)(?=<[A-Za-z/])", RegexOption.IGNORE_CASE)
            ofx = ofx.replace(regex) { match ->
                "<$tag>${match.groupValues[1]}</$tag>"
            }
        }

        return ofx
    }

    private fun parseBankAccount(content: String): ImportedAccount {
        val bankId = extractTag(content, "BANKID")
        val accountId = extractTag(content, "ACCTID")
            ?: throw ImportError.ParseError("No account ID found")
        val accountTypeStr = extractTag(content, "ACCTTYPE") ?: "CHECKING"
        val currency = extractTag(content, "CURDEF") ?: "USD"

        val accountType = when (accountTypeStr.uppercase()) {
            "CHECKING" -> ImportedAccountType.CHECKING
            "SAVINGS" -> ImportedAccountType.SAVINGS
            else -> ImportedAccountType.OTHER
        }

        return ImportedAccount(
            bankId = bankId,
            accountId = accountId,
            accountType = accountType,
            currency = currency
        )
    }

    private fun parseCreditCardAccount(content: String): ImportedAccount {
        val accountId = extractTag(content, "ACCTID")
            ?: throw ImportError.ParseError("No account ID found")
        val currency = extractTag(content, "CURDEF") ?: "USD"

        return ImportedAccount(
            bankId = null,
            accountId = accountId,
            accountType = ImportedAccountType.CREDIT_CARD,
            currency = currency
        )
    }

    /** Returns the readable transactions and how many STMTTRN blocks had to be skipped. */
    private fun parseTransactions(content: String): Pair<List<ImportedTransaction>, Int> {
        val transactions = mutableListOf<ImportedTransaction>()
        var skipped = 0

        // Find all STMTTRN blocks (case-insensitive for compatibility)
        val stmtTrnRegex = Regex("<STMTTRN>(.*?)</STMTTRN>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val matches = stmtTrnRegex.findAll(content)

        for (match in matches) {
            val block = match.groupValues[1]

            val fitId = extractTag(block, "FITID") ?: run { skipped++; continue }
            val dateStr = extractTag(block, "DTPOSTED") ?: run { skipped++; continue }
            val amountStr = extractTag(block, "TRNAMT") ?: run { skipped++; continue }
            val name = extractTag(block, "NAME") ?: extractTag(block, "MEMO") ?: "Unknown"
            val memo = extractTag(block, "MEMO")
            val checkNum = extractTag(block, "CHECKNUM")
            val typeStr = extractTag(block, "TRNTYPE") ?: "OTHER"
            val sic = extractTag(block, "SIC")

            // One unreadable date skips that row rather than failing the whole file.
            val date = runCatching { parseOfxDate(dateStr) }.getOrNull() ?: run { skipped++; continue }
            // Skip the transaction when the amount can't be parsed rather than importing $0.00.
            val amount = parseAmount(amountStr) ?: run { skipped++; continue }
            val type = parseTransactionType(typeStr)

            transactions.add(ImportedTransaction(
                fitId = fitId,
                date = date,
                amount = amount,
                name = name.trim(),
                memo = memo?.trim(),
                checkNumber = checkNum,
                type = type,
                sic = sic
            ))
        }

        return transactions to skipped
    }

    private fun parseDateRange(content: String): Pair<LocalDate?, LocalDate?> {
        val startStr = extractTag(content, "DTSTART")
        val endStr = extractTag(content, "DTEND")

        return Pair(
            startStr?.let { runCatching { parseOfxDate(it) }.getOrNull() },
            endStr?.let { runCatching { parseOfxDate(it) }.getOrNull() }
        )
    }

    private fun extractTag(content: String, tag: String): String? {
        val regex = Regex("<$tag>([^<]*)</$tag>", RegexOption.IGNORE_CASE)
        return regex.find(content)?.groupValues?.get(1)?.trim()?.let(::decodeEntities)
    }

    /** Decodes the SGML character entities OFX uses for reserved characters (e.g. AT&amp;T). */
    private fun decodeEntities(value: String): String {
        if ('&' !in value) return value
        return value
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&apos;", "'", ignoreCase = true)
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&amp;", "&", ignoreCase = true) // last, so "&amp;lt;" becomes "&lt;", not "<"
    }

    private fun parseOfxDate(dateStr: String): LocalDate {
        // OFX dates are YYYYMMDD or YYYYMMDDHHMMSS
        val cleaned = dateStr.trim().take(8)
        if (cleaned.length < 8) {
            throw ImportError.InvalidData("Invalid date: $dateStr")
        }

        val year = cleaned.substring(0, 4).toInt()
        val month = cleaned.substring(4, 6).toInt()
        val day = cleaned.substring(6, 8).toInt()

        return LocalDate(year, month, day)
    }

    private fun parseAmount(amountStr: String): Long? {
        return AmountParser.parseToCents(amountStr)
    }

    private fun parseTransactionType(typeStr: String): TransactionType {
        return when (typeStr.uppercase()) {
            "CREDIT" -> TransactionType.CREDIT
            "DEBIT" -> TransactionType.DEBIT
            "CHECK" -> TransactionType.CHECK
            "ATM" -> TransactionType.ATM
            "XFER" -> TransactionType.TRANSFER
            else -> TransactionType.OTHER
        }
    }
}
