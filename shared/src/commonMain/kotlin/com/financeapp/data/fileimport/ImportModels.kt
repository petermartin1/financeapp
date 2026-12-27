package com.financeapp.data.fileimport

import com.financeapp.domain.model.ImportedInvestmentTransaction
import kotlinx.datetime.LocalDate

data class ImportedTransaction(
    val fitId: String,  // Financial Institution Transaction ID
    val date: LocalDate,
    val amount: Long,   // In cents
    val name: String,
    val memo: String?,
    val checkNumber: String?,
    val type: TransactionType,
    val sic: String? = null,  // Standard Industrial Classification code
    /** Split lines from the file (QIF S/E/$), amounts in cents; empty when the record isn't split. */
    val splits: List<ImportedSplit> = emptyList(),
    /**
     * The file's category text for the whole transaction (QIF `L` line, e.g. "Parent:Child"), as
     * written; resolved against the user's categories at import time. Null when the file has none.
     */
    val category: String? = null,
    /** The file names a payee (QIF `P`, OFX NAME); otherwise [name] is the memo or a placeholder. */
    val payeeGiven: Boolean = false,
    /** The file's cleared and reconciled marks (QIF `C`; OFX rows are all cleared); a reconciled row is also cleared. */
    val isCleared: Boolean = false,
    val isReconciled: Boolean = false,
    /** Ids older versions gave this row because they misread the file; only for finding duplicates. */
    val legacyFitIds: List<String> = emptyList()
) {
    /**
     * A check has no meaningful payee in its imported name (banks send "CHECK", "CHECK 1234",
     * or just the number). Imports therefore must not invent a payee from that name — the
     * transaction is saved with its check number and no payee, for the user to assign later.
     *
     * Detection is deliberately broad because not every bank tags checks: some send them as a
     * plain DEBIT with no CHECKNUM and only "CHECK 1234" in the NAME. So in addition to the
     * explicit signals (TRNTYPE=CHECK / a check number) we recognise check-like names — without
     * mistaking real merchants that merely contain the word "check" (Checkers, CheckFree,
     * check-card purchases). See [CheckHeuristics].
     *
     * A check number alone doesn't hide a payee the file names (a Quicken check to "Landlord"), and
     * codes in that field (QIF "EFT", "DEP", "ATM") are not check numbers.
     */
    val isCheck: Boolean
        get() = type == TransactionType.CHECK ||
            (!payeeGiven && CheckHeuristics.isCheckNumber(checkNumber)) ||
            CheckHeuristics.isCheckName(name)

    /**
     * The check number to persist: the explicit field when present, otherwise the digits
     * recovered from a check-like name (so an untagged "CHECK 1234" still keeps its number).
     * Null for non-checks and for checks with no number.
     */
    val effectiveCheckNumber: String?
        get() = checkNumber?.takeIf { it.isNotBlank() } ?: CheckHeuristics.checkNumberFromName(name)
}

/**
 * One split line of an imported transaction. [categoryPath] is the file's category text as written
 * (QIF "Parent:Child", possibly with a "/Class" suffix or a "[Transfer Account]"); it is resolved
 * against the user's categories at import time.
 */
data class ImportedSplit(
    val categoryPath: String?,
    val memo: String?,
    val amount: Long
)

/**
 * Recognises check transactions from their imported name/description across banks that don't
 * tag checks explicitly. Matches only names that ARE a check reference — the word check
 * (check/chk/chq/cheque, optionally e-check) optionally followed by no./number/# and digits,
 * or a bare check number — and never names that merely contain "check" as part of a merchant.
 */
object CheckHeuristics {
    // "CHECK", "CHK 1234", "CHECK #1234", "CHECK NO. 1234", "CHECK NUMBER 1234", "E-CHECK 1234".
    private val checkName = Regex(
        "^(?:e-?)?(?:check|cheque|chk|chq)(?:\\s*(?:no\\.?|number|#))?\\s*#?\\s*\\d*$",
        RegexOption.IGNORE_CASE
    )
    // A check word immediately followed by a number, then any trailing boilerplate the bank
    // appends, e.g. "Check 4313 Processed Check -". Requiring digits right after the check word
    // keeps real merchants out: "CHECK INTO CASH" / "CHECK CITY" have a word (not a number) there,
    // and "CHECKERS" / "CHECKCARD 1234 ..." don't start with the check word as a separate token.
    private val checkPrefix = Regex(
        "^(?:e-?)?(?:check|cheque|chk|chq)(?:\\s*(?:no\\.?|number|#))?\\s*#?\\s*\\d+\\b",
        RegexOption.IGNORE_CASE
    )
    // A bare check number such as "1234" or "#1234" (kept short so it can't match account refs).
    private val bareNumber = Regex("^#?\\d{1,7}$")
    private val digits = Regex("\\d+")

    /** True for a number ("1042", "#1042"); false for a code such as "EFT", or for all zeros. */
    fun isCheckNumber(value: String?): Boolean {
        val number = value?.trim()?.removePrefix("#").orEmpty()
        return number.isNotEmpty() && number.all { it.isDigit() } && number.any { it != '0' }
    }

    fun isCheckName(name: String): Boolean {
        val n = name.trim()
        return n.isNotEmpty() &&
            (checkName.matches(n) || checkPrefix.containsMatchIn(n) || bareNumber.matches(n))
    }

    /** Digits from a check-like name (e.g. "CHECK 1234" -> "1234"); null if the name isn't a check. */
    fun checkNumberFromName(name: String): String? {
        val n = name.trim()
        if (!isCheckName(n)) return null
        return digits.find(n)?.value
    }
}

enum class TransactionType {
    CREDIT, DEBIT, CHECK, ATM, TRANSFER, OTHER
}

data class ImportedAccount(
    val bankId: String?,
    val accountId: String,
    val accountType: ImportedAccountType,
    val currency: String
)

enum class ImportedAccountType {
    CHECKING, SAVINGS, CREDIT_CARD, INVESTMENT, OTHER
}

data class ImportResult(
    val account: ImportedAccount,
    val transactions: List<ImportedTransaction>,
    val startDate: LocalDate?,
    val endDate: LocalDate?,
    /** STMTTRN blocks that couldn't be read (missing date/amount, or an unparseable amount). */
    val skippedTransactions: Int = 0
)

/** Parsed file contents plus how many records were present but couldn't be read (never silently lost). */
data class ParsedImport(
    val transactions: List<ImportedTransaction>,
    val skippedRows: Int,
    /** The file's own account number (OFX ACCTID), when it names one; used to warn on a mismatch. */
    val accountNumber: String? = null,
    /**
     * Set only when the file holds more than one account (a multi-statement OFX or a multi-account
     * QIF). Then [transactions] is empty and the user must pick one section to import, so one
     * account's rows are never merged into another.
     */
    val sections: List<ImportSection> = emptyList(),
    /** Brokerage statement rows (OFX INVSTMTRS), imported as trades rather than as register rows (TODO 3.3). */
    val investmentTransactions: List<ImportedInvestmentTransaction> = emptyList(),
    /** The file's statement currency (OFX CURDEF); null for formats that don't state one (QIF, CSV). */
    val currency: String? = null
)

/** One account's part of a file that holds several accounts. */
data class ImportSection(
    val label: String,
    val accountNumber: String?,
    val transactions: List<ImportedTransaction>,
    val skippedRows: Int,
    val investmentTransactions: List<ImportedInvestmentTransaction> = emptyList(),
    val currency: String? = null
) {
    val rowCount: Int get() = transactions.size + investmentTransactions.size

    fun toParsedImport() =
        ParsedImport(transactions, skippedRows, accountNumber, investmentTransactions = investmentTransactions, currency = currency)
}

sealed class ImportError : Exception() {
    data class ParseError(override val message: String) : ImportError()
    data class UnsupportedFormat(override val message: String) : ImportError()
    data class InvalidData(override val message: String) : ImportError()

    /** The statement is in a different currency than the target account (TODO 5.2: no conversion). */
    data class CurrencyMismatch(override val message: String) : ImportError()
}

/**
 * Null when a statement in [fileCurrency] may go into an account kept in [accountCurrency];
 * otherwise the message explaining why not. The app is single-currency (TODO 5.2): it has no
 * exchange rates, so foreign amounts would be stored and summed as if they were the account's own.
 * A null [fileCurrency] (the file doesn't say) is allowed.
 */
fun currencyMismatchMessage(fileCurrency: String?, accountName: String, accountCurrency: String): String? {
    val file = fileCurrency?.trim()?.uppercase()?.ifEmpty { null } ?: return null
    val account = accountCurrency.trim().uppercase()
    if (file == account) return null
    return "This statement is in $file, but $accountName is kept in $account. The app doesn't convert " +
        "currencies, so these amounts would be counted as $account. Import refused."
}
