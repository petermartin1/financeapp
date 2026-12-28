package com.financeapp.data.fileimport

import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import kotlinx.datetime.LocalDate

/** One brokerage account's statement (OFX INVSTMTRS), with how many rows couldn't be read or aren't supported. */
data class InvestmentStatement(
    val account: ImportedAccount,
    val transactions: List<ImportedInvestmentTransaction>,
    val skippedTransactions: Int = 0
)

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
            Result.failure(ImportError.ParseError("Couldn't read this OFX/QFX file. ${com.financeapp.ui.error.ErrorMessages.describe(e, "Check that it is a complete download from your bank and try again.")}"))
        }
    }

    /** True when the file has bank or credit-card statements (STMTRS / CCSTMTRS), not just brokerage ones. */
    fun hasBankStatements(content: String): Boolean =
        Regex("<(CC)?STMTRS>", RegexOption.IGNORE_CASE).containsMatchIn(content)

    /**
     * Parses every brokerage statement (INVSTMTRS) in the file (TODO 3.3): buys, sells, income,
     * reinvestments and cash rows, with securities named by the ticker from the file's SECLIST
     * (the CUSIP when it has none), plus splits, returns of capital, transfers in kind, expenses,
     * margin interest, journal rows, short sales and covers (TODO 3.7). Options are counted as skipped. A file with no brokerage statement yields an empty list.
     */
    fun parseInvestmentStatements(content: String): Result<List<InvestmentStatement>> {
        if (!content.contains("<INVSTMTRS>", ignoreCase = true)) return Result.success(emptyList())
        return try {
            val normalized = normalizeOfx(content)
            val securities = parseSecurities(normalized)
            val statementRegex = Regex("<INVSTMTRS>(.*?)</INVSTMTRS>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            Result.success(statementRegex.findAll(normalized).map { parseInvestmentStatement(it.groupValues[1], securities) }.toList())
        } catch (e: Exception) {
            Result.failure(ImportError.ParseError("Couldn't read this OFX/QFX file. ${com.financeapp.ui.error.ErrorMessages.describe(e, "Check that it is a complete download from your bank and try again.")}"))
        }
    }

    private data class Security(val ticker: String?, val name: String?)

    /** SECLIST: unique id (CUSIP) -> ticker and name. */
    private fun parseSecurities(content: String): Map<String, Security> =
        Regex("<SECINFO>(.*?)</SECINFO>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(content)
            .mapNotNull { match ->
                val block = match.groupValues[1]
                val id = extractTag(block, "UNIQUEID")?.ifEmpty { null } ?: return@mapNotNull null
                id to Security(
                    extractTag(block, "TICKER")?.ifEmpty { null },
                    extractTag(block, "SECNAME")?.ifEmpty { null }?.take(MAX_SECURITY_NAME_LENGTH)
                )
            }
            .toMap()

    private fun parseInvestmentStatement(block: String, securities: Map<String, Security>): InvestmentStatement {
        val account = ImportedAccount(
            bankId = extractTag(block, "BROKERID"),
            accountId = extractTag(block, "ACCTID") ?: throw ImportError.ParseError("No account ID found"),
            accountType = ImportedAccountType.INVESTMENT,
            currency = extractTag(block, "CURDEF") ?: "USD"
        )
        val rows = mutableListOf<ImportedInvestmentTransaction>()
        var skipped = 0
        val rowRegex = Regex(
            "<(BUY(?:STOCK|MF|OTHER|DEBT|OPT)|SELL(?:STOCK|MF|OTHER|DEBT|OPT)|INCOME|REINVEST|INVBANKTRAN|TRANSFER|SPLIT|RETOFCAP|INVEXPENSE|MARGININTEREST|JRNLFUND|JRNLSEC|CLOSUREOPT)>(.*?)</\\1>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        for (match in rowRegex.findAll(block)) {
            val row = runCatching { parseInvestmentRow(match.groupValues[1].uppercase(), match.groupValues[2], securities) }.getOrNull()
            if (row == null) skipped++ else rows += row
        }
        return InvestmentStatement(account, rows, skipped)
    }

    /** One INVTRANLIST row, or null when it is unsupported or missing what it needs. */
    private fun parseInvestmentRow(kind: String, block: String, securities: Map<String, Security>): ImportedInvestmentTransaction? {
        if (kind == "INVBANKTRAN") {
            val fitId = extractTag(block, "FITID")?.ifEmpty { null } ?: return null
            val date = parseOfxDate(extractTag(block, "DTPOSTED") ?: return null)
            val amount = parseAmount(extractTag(block, "TRNAMT") ?: return null) ?: return null
            val name = extractTag(block, "NAME")?.ifEmpty { null } ?: extractTag(block, "MEMO")?.ifEmpty { null }
            return ImportedInvestmentTransaction(fitId, date, InvestmentAction.CASH, null, null, 0.0, amount, memo = name)
        }
        if (kind == "INVEXPENSE" || kind == "MARGININTEREST" || kind == "JRNLFUND" || kind == "JRNLSEC") {
            return parseCashOrJournal(kind, block, securities)
        }
        val action = when {
            // Options (contracts, not shares) aren't supported yet: skipped rather than read as share trades.
            kind == "BUYOPT" || kind == "SELLOPT" || kind == "CLOSUREOPT" -> return null
            extractTag(block, "SELLTYPE").equals("SELLSHORT", ignoreCase = true) -> InvestmentAction.SELL_SHORT
            extractTag(block, "BUYTYPE").equals("BUYTOCOVER", ignoreCase = true) -> InvestmentAction.BUY_TO_COVER
            kind.startsWith("BUY") -> InvestmentAction.BUY
            kind.startsWith("SELL") -> InvestmentAction.SELL
            kind == "INCOME" -> InvestmentAction.INCOME
            kind == "REINVEST" -> InvestmentAction.REINVEST
            kind == "SPLIT" || kind == "RETOFCAP" || kind == "TRANSFER" -> null
            else -> return null
        }
        val fitId = extractTag(block, "FITID")?.ifEmpty { null } ?: return null
        val date = parseOfxDate(extractTag(block, "DTTRADE") ?: return null)
        val securityId = extractTag(block, "UNIQUEID")?.ifEmpty { null }
        val security = securityId?.let { securities[it] }
        val symbol = (security?.ticker ?: securityId)?.let(::symbolFor)
        val memo = extractTag(block, "MEMO")?.ifEmpty { null }
        if (action == null) {
            // Splits, returns of capital and transfers in kind (TODO 3.7); all need a security.
            if (symbol == null) return null
            return when (kind) {
                "SPLIT" -> parseSplit(block)?.let { (ratio, newUnits, cashInLieu) ->
                    ImportedInvestmentTransaction(
                        fitId, date, InvestmentAction.SPLIT, symbol, security?.name, newUnits, cashInLieu,
                        memo = memo, splitRatio = ratio
                    )
                }
                "RETOFCAP" -> {
                    val total = parseAmount(extractTag(block, "TOTAL") ?: return null) ?: return null
                    if (total <= 0L) return null
                    ImportedInvestmentTransaction(fitId, date, InvestmentAction.RETURN_OF_CAPITAL, symbol, security?.name, 0.0, total, memo = memo)
                }
                else -> parseTransfer(block, fitId, date, symbol, security?.name, memo)
            }
        }
        val total = parseAmount(extractTag(block, "TOTAL") ?: return null) ?: return null
        val needsShares = action != InvestmentAction.INCOME
        val shares = if (needsShares) {
            val units = extractTag(block, "UNITS")?.let(AmountParser::parseShares)?.let { kotlin.math.abs(it) } ?: return null
            if (units <= 0.0 || symbol == null) return null
            units
        } else 0.0
        // Buys and reinvestments carry a negative TOTAL (cash out); the row keeps the money involved.
        val amount = if (action == InvestmentAction.INCOME) total else kotlin.math.abs(total)
        return ImportedInvestmentTransaction(
            fitId = fitId,
            date = date,
            action = action,
            symbol = symbol,
            securityName = security?.name,
            shares = shares,
            amount = amount,
            incomeType = extractTag(block, "INCOMETYPE")?.ifEmpty { null },
            memo = memo
        )
    }

    /**
     * An investment expense or margin interest (TODO 3.7): cash taken from the account, whatever
     * sign the broker gives TOTAL. Or a journal row moving cash (JRNLFUND) or shares (JRNLSEC)
     * between sub-accounts of the same account: a [InvestmentAction.JOURNAL] row with no amount
     * or shares, its memo saying what moved.
     */
    private fun parseCashOrJournal(kind: String, block: String, securities: Map<String, Security>): ImportedInvestmentTransaction? {
        val fitId = extractTag(block, "FITID")?.ifEmpty { null } ?: return null
        val date = parseOfxDate(extractTag(block, "DTTRADE") ?: return null)
        val securityId = extractTag(block, "UNIQUEID")?.ifEmpty { null }
        val security = securityId?.let { securities[it] }
        val symbol = security?.ticker ?: securityId
        val memo = extractTag(block, "MEMO")?.ifEmpty { null }
        val from = extractTag(block, "SUBACCTFROM")?.ifEmpty { null }
        val to = extractTag(block, "SUBACCTTO")?.ifEmpty { null }
        val route = if (from != null && to != null) "from $from to $to" else "between sub-accounts"
        return when (kind) {
            "INVEXPENSE", "MARGININTEREST" -> {
                val total = parseAmount(extractTag(block, "TOTAL") ?: return null) ?: return null
                val label = if (kind == "INVEXPENSE") listOfNotNull("Expense", symbol).joinToString(" ") else "Margin interest"
                ImportedInvestmentTransaction(fitId, date, InvestmentAction.CASH, null, null, 0.0, -kotlin.math.abs(total), memo = memo ?: label)
            }
            "JRNLFUND" -> {
                val total = parseAmount(extractTag(block, "TOTAL") ?: return null) ?: return null
                val moved = java.math.BigDecimal.valueOf(kotlin.math.abs(total), 2).toPlainString()
                ImportedInvestmentTransaction(fitId, date, InvestmentAction.JOURNAL, null, null, 0.0, 0L, memo = "Journal: $moved moved $route")
            }
            else -> {
                if (symbol == null) return null
                val units = extractTag(block, "UNITS")?.let(AmountParser::parseDecimal)?.abs()?.takeIf { it.signum() > 0 } ?: return null
                ImportedInvestmentTransaction(
                    fitId, date, InvestmentAction.JOURNAL, symbolFor(symbol), security?.name, 0.0, 0L,
                    memo = "Journal: ${units.stripTrailingZeros().toPlainString()} $symbol moved $route"
                )
            }
        }
    }

    /**
     * A SPLIT row's new-per-old ratio (NUMERATOR/DENOMINATOR, else NEWUNITS/OLDUNITS), its
     * post-split share count (0 if absent) and any cash in lieu (FRACCASH, in cents). Null when no
     * usable ratio is given.
     */
    private fun parseSplit(block: String): Triple<Double, Double, Long>? {
        fun number(tag: String) = extractTag(block, tag)?.let(AmountParser::parseShares)
        val numerator = number("NUMERATOR")
        val denominator = number("DENOMINATOR")
        val oldUnits = number("OLDUNITS")
        val newUnits = number("NEWUNITS")
        val ratio = when {
            numerator != null && denominator != null && numerator > 0.0 && denominator > 0.0 -> numerator / denominator
            oldUnits != null && newUnits != null && oldUnits > 0.0 && newUnits > 0.0 -> newUnits / oldUnits
            else -> return null
        }
        val cashInLieu = extractTag(block, "FRACCASH")?.let { parseAmount(it) ?: return null }?.let { kotlin.math.abs(it) } ?: 0L
        return Triple(ratio, newUnits?.takeIf { it > 0.0 } ?: 0.0, cashInLieu)
    }

    /**
     * A TRANSFER row: shares moved in (with their total cost, from the per-share AVGCOSTBASIS, and
     * the original DTPURCHASE) or out. A transfer in with no cost basis is unreadable (null) rather
     * than given a zero cost.
     */
    private fun parseTransfer(
        block: String, fitId: String, date: LocalDate, symbol: String, name: String?, memo: String?
    ): ImportedInvestmentTransaction? {
        // A short position moved between brokers: the file doesn't give what it was sold for.
        if (extractTag(block, "POSTYPE").equals("SHORT", ignoreCase = true)) return null
        val units = extractTag(block, "UNITS")?.let(AmountParser::parseDecimal)?.abs()?.takeIf { it.signum() > 0 } ?: return null
        return when (extractTag(block, "TFERACTION")?.uppercase()) {
            "IN" -> {
                val perShare = extractTag(block, "AVGCOSTBASIS")?.let(AmountParser::parseDecimal) ?: return null
                if (perShare.signum() < 0) return null
                val cost = AmountParser.dollarsToCents(perShare.multiply(units)) ?: return null
                val purchased = extractTag(block, "DTPURCHASE")?.let { runCatching { parseOfxDate(it) }.getOrNull() }
                ImportedInvestmentTransaction(
                    fitId, date, InvestmentAction.SHARES_IN, symbol, name, units.toDouble(), cost, memo = memo, acquiredDate = purchased
                )
            }
            "OUT" -> ImportedInvestmentTransaction(fitId, date, InvestmentAction.SHARES_OUT, symbol, name, units.toDouble(), 0L, memo = memo)
            else -> null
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
        val ofxStart = content.indexOf("<OFX>", ignoreCase = true)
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
            "ACCTID", "SEVERITY", "CODE", "MESSAGE",
            // Brokerage statements (INVSTMTRS) and their security list (TODO 3.3)
            "BROKERID", "DTTRADE", "DTSETTLE", "UNIQUEID", "UNIQUEIDTYPE", "TICKER", "SECNAME", "UNITS",
            "UNITPRICE", "COMMISSION", "FEES", "TAXES", "LOAD", "TOTAL", "INCOMETYPE", "SUBACCTSEC",
            "SUBACCTFUND", "BUYTYPE", "SELLTYPE", "TFERACTION", "POSTYPE", "MARKUP", "MARKDOWN", "WITHHOLDING",
            // Splits and transfers in kind (TODO 3.7)
            "OLDUNITS", "NEWUNITS", "NUMERATOR", "DENOMINATOR", "FRACCASH", "AVGCOSTBASIS", "DTPURCHASE",
            // Journal rows between sub-accounts (TODO 3.7)
            "SUBACCTTO", "SUBACCTFROM"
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
        // Each row with its FITID, null when the bank gives none.
        val rows = mutableListOf<Pair<String?, RawImported>>()
        var skipped = 0

        // Find all STMTTRN blocks (case-insensitive for compatibility)
        val stmtTrnRegex = Regex("<STMTTRN>(.*?)</STMTTRN>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val matches = stmtTrnRegex.findAll(content)

        for (match in matches) {
            val block = match.groupValues[1]

            val fitId = extractTag(block, "FITID")?.ifEmpty { null }
            val dateStr = extractTag(block, "DTPOSTED") ?: run { skipped++; continue }
            val amountStr = extractTag(block, "TRNAMT") ?: run { skipped++; continue }
            val payee = extractTag(block, "NAME")?.ifEmpty { null }
            val memo = extractTag(block, "MEMO")
            val name = payee ?: memo?.ifEmpty { null } ?: "Unknown"
            val checkNum = extractTag(block, "CHECKNUM")
            val typeStr = extractTag(block, "TRNTYPE") ?: "OTHER"
            val sic = extractTag(block, "SIC")

            // One unreadable date skips that row rather than failing the whole file.
            val date = runCatching { parseOfxDate(dateStr) }.getOrNull() ?: run { skipped++; continue }
            // Skip the transaction when the amount can't be parsed rather than importing $0.00.
            val amount = parseAmount(amountStr) ?: run { skipped++; continue }
            val type = parseTransactionType(typeStr)

            rows += fitId to RawImported(
                date = date,
                amount = amount,
                name = name.trim(),
                memo = memo?.trim(),
                checkNumber = checkNum,
                type = type,
                sic = sic,
                payeeGiven = payee != null,
                isCleared = true // STMTTRN lists posted transactions only (TODO 5.9)
            )
        }

        // Rows with no FITID get an id from their content. Older versions stored the first of them
        // under the empty FITID, hence the empty legacy id.
        val derived = rows.filter { it.first == null }.map { it.second }.withStableFitIds("OFX").iterator()
        val transactions = rows.map { (fitId, raw) ->
            if (fitId == null) derived.next().copy(legacyFitIds = listOf("")) else raw.toImported(fitId)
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
