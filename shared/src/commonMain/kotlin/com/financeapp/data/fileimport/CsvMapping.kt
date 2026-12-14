package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate

/*
 * Header-based CSV mapping. A CSV file is mapped from its own header row: each field (date,
 * description, amount or debit + credit, memo) is a column chosen by name. The mapping used for a
 * successful import is saved per (account, header signature) in the encrypted database, so the next
 * file with the same headers for that account needs only its preview checked. Column positions alone
 * are never trusted: saved and suggested columns are found by header name.
 */

/** Header-name normalization and the header signature that identifies a file's layout. */
object CsvHeaders {
    /** Joins the normalized names of a signature: a control character no real header contains. */
    val SEPARATOR: String = 31.toChar().toString()

    private const val BOM = '\uFEFF'
    private val whitespace = Regex("\\s+")

    // A cell that is a number, optionally with sign, currency symbol, thousands commas or parentheses.
    private val number = Regex("^[(+-]?\\s*[$€£]?\\s*(\\d[\\d,]*(\\.\\d*)?|\\.\\d+)\\s*\\)?-?$")

    /** Trimmed, BOM and wrapping quotes removed, lower-cased, inner whitespace collapsed to one space. */
    fun normalize(name: String): String =
        displayName(name).lowercase().replace(whitespace, " ")

    /** The header as shown to the user: trimmed, without a BOM or wrapping quotes. */
    fun displayName(name: String): String =
        name.replace(BOM.toString(), "").trim().trim('"', '\'').trim()

    /** The ordered list of normalized header names, as one string. */
    fun signature(headers: List<String>): String = headers.joinToString(SEPARATOR) { normalize(it) }

    /**
     * Whether [row] reads as a header row rather than data: no cell is a date or a number. A file whose
     * first row is data has no names to recognise, so it is always mapped by column number.
     */
    fun looksLikeHeader(row: List<String>): Boolean = row.any { it.isNotBlank() } && row.none { cell ->
        val c = cell.trim()
        c.isNotEmpty() && (number.matches(c) || CsvDates.parseAny(c) != null)
    }
}

/** Date reading and date-format detection for CSV files. */
object CsvDates {
    private fun parts(text: String): List<String>? =
        text.trim().split("/", "-").takeIf { it.size == 3 }

    /** [text] read in [format]; null when it isn't a valid date in that format. */
    fun parse(text: String, format: DateFormat): LocalDate? {
        val p = parts(text) ?: return null
        return try {
            when (format) {
                DateFormat.MM_DD_YYYY -> LocalDate(expandYear(p[2]), p[0].trim().toInt(), p[1].trim().toInt())
                DateFormat.DD_MM_YYYY -> LocalDate(expandYear(p[2]), p[1].trim().toInt(), p[0].trim().toInt())
                DateFormat.YYYY_MM_DD -> LocalDate(expandYear(p[0]), p[1].trim().toInt(), p[2].trim().toInt())
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Like [parse], but only for values shaped like the format (a 4-digit year first for YYYY-MM-DD). */
    private fun plausible(text: String, format: DateFormat): Boolean {
        val p = parts(text)?.map { it.trim() } ?: return false
        if (p.any { part -> part.isEmpty() || !part.all { it.isDigit() } }) return false
        val shaped = when (format) {
            DateFormat.YYYY_MM_DD -> p[0].length == 4 && p[1].length <= 2 && p[2].length <= 2
            else -> p[0].length <= 2 && p[1].length <= 2 && p[2].length in setOf(2, 4)
        }
        return shaped && parse(text, format) != null
    }

    /** [text] read in the first format it plausibly fits, or null when it isn't a date. */
    fun parseAny(text: String): LocalDate? =
        DETECTION_ORDER.firstOrNull { plausible(text, it) }?.let { parse(text, it) }

    /**
     * The format every non-blank sample fits, or null when none does. When day and month are both
     * 12 or less everywhere, month first (US order) is assumed; the user can change it.
     */
    fun detect(samples: List<String>): DateFormat? {
        val values = samples.map { it.trim() }.filter { it.isNotEmpty() }
        if (values.isEmpty()) return null
        return DETECTION_ORDER.firstOrNull { format -> values.all { plausible(it, format) } }
    }

    private val DETECTION_ORDER = listOf(DateFormat.YYYY_MM_DD, DateFormat.MM_DD_YYYY, DateFormat.DD_MM_YYYY)
}

/** A field the user maps to a column. */
enum class CsvField(val label: String) {
    DATE("Date"), DESCRIPTION("Description"), AMOUNT("Amount"), DEBIT("Debit"), CREDIT("Credit"), MEMO("Memo")
}

/**
 * Which column (0-based, in the file being imported) holds each field. Either one [amount] column, or
 * separate [debit] (outflow) and [credit] (inflow) columns when [splitDebitCredit]. [flipSigns]
 * inverts every amount, for banks that show purchases as positive.
 */
data class CsvMapping(
    val date: Int? = null,
    val description: Int? = null,
    val amount: Int? = null,
    val debit: Int? = null,
    val credit: Int? = null,
    val memo: Int? = null,
    val splitDebitCredit: Boolean = false,
    val dateFormat: DateFormat = DateFormat.MM_DD_YYYY,
    val flipSigns: Boolean = false
) {
    fun columnFor(field: CsvField): Int? = when (field) {
        CsvField.DATE -> date
        CsvField.DESCRIPTION -> description
        CsvField.AMOUNT -> amount
        CsvField.DEBIT -> debit
        CsvField.CREDIT -> credit
        CsvField.MEMO -> memo
    }

    fun withColumn(field: CsvField, index: Int?): CsvMapping = when (field) {
        CsvField.DATE -> copy(date = index)
        CsvField.DESCRIPTION -> copy(description = index)
        CsvField.AMOUNT -> copy(amount = index)
        CsvField.DEBIT -> copy(debit = index)
        CsvField.CREDIT -> copy(credit = index)
        CsvField.MEMO -> copy(memo = index)
    }

    /** The fields an import needs, in the order they are shown. */
    val requiredFields: List<CsvField>
        get() = listOf(CsvField.DATE, CsvField.DESCRIPTION) +
            if (splitDebitCredit) listOf(CsvField.DEBIT, CsvField.CREDIT) else listOf(CsvField.AMOUNT)

    val missingFields: List<CsvField> get() = requiredFields.filter { columnFor(it) == null }

    val isComplete: Boolean get() = missingFields.isEmpty()

    /** The parser configuration for this mapping, or null until every required field has a column. */
    fun toConfig(hasHeader: Boolean): CsvImportConfig? {
        if (!isComplete) return null
        return CsvImportConfig(
            headerRows = if (hasHeader) 1 else 0,
            dateColumn = date!!,
            descriptionColumn = description!!,
            amountColumn = if (splitDebitCredit) debit!! else amount!!,
            creditColumn = if (splitDebitCredit) credit else null,
            memoColumn = memo,
            dateFormat = dateFormat,
            invertAmount = flipSigns
        )
    }
}

/** One column of a CSV file: its header (null when the file has no header row) and the first row's value. */
data class CsvColumn(val index: Int, val header: String?, val sample: String) {
    val name: String get() = header?.takeIf { it.isNotBlank() } ?: "Column ${index + 1}"

    /** What a column dropdown shows, e.g. "Amount — e.g. -42.17". */
    val label: String
        get() {
            val example = sample.trim().let { if (it.length > MAX_SAMPLE) it.take(MAX_SAMPLE) + "…" else it }
            return if (example.isEmpty()) name else "$name — e.g. $example"
        }

    private companion object { const val MAX_SAMPLE = 30 }
}

/** A CSV file's columns as read from its first rows, for mapping. */
data class CsvFileLayout(
    val hasHeader: Boolean,
    val columns: List<CsvColumn>,
    /** The first data rows (the header row excluded), for date-format detection. */
    val sampleRows: List<List<String>>
) {
    /** The header names, or null for a file with no header row. */
    val headers: List<String>? get() = if (hasHeader) columns.map { it.header.orEmpty() } else null

    /** The header signature, or null for a file with no header row (it can't be recognised). */
    val signature: String? get() = headers?.let { CsvHeaders.signature(it) }

    /**
     * The column whose header is [name] (compared normalized), or null. [hint] is a cached index tried
     * first, so a file with duplicate header names resolves to the same column it did before.
     */
    fun indexOfHeader(name: String, hint: Int? = null): Int? {
        if (!hasHeader) return null
        val wanted = CsvHeaders.normalize(name)
        if (wanted.isEmpty()) return null
        if (hint != null && columns.getOrNull(hint)?.header?.let(CsvHeaders::normalize) == wanted) return hint
        return columns.firstOrNull { CsvHeaders.normalize(it.header.orEmpty()) == wanted }?.index
    }

    fun samplesFor(index: Int): List<String> = sampleRows.map { it.getOrNull(index).orEmpty() }

    companion object {
        const val SAMPLE_ROWS = 20

        /** Reads the header (if any) and first rows of [content]; null for a file with no rows. */
        fun read(content: String, parser: CsvParser = CsvParser()): CsvFileLayout? {
            val rows = parser.readRows(content, limit = SAMPLE_ROWS + 1)
            val first = rows.firstOrNull() ?: return null
            val hasHeader = CsvHeaders.looksLikeHeader(first)
            val data = if (hasHeader) rows.drop(1) else rows
            val width = maxOf(first.size, data.maxOfOrNull { it.size } ?: 0)
            val firstData = data.firstOrNull().orEmpty()
            val columns = (0 until width).map { i ->
                CsvColumn(
                    index = i,
                    header = if (hasHeader) CsvHeaders.displayName(first.getOrNull(i).orEmpty()) else null,
                    sample = firstData.getOrNull(i).orEmpty()
                )
            }
            return CsvFileLayout(hasHeader, columns, data.take(SAMPLE_ROWS))
        }
    }
}

/** A mapped column as saved: the header name it was found under, and its position then (a cache). */
data class CsvColumnRef(val header: String, val index: Int)

/** A CSV mapping saved for one account and one header signature. */
data class SavedCsvLayout(
    val id: Long = 0,
    val accountId: Long,
    val headerSignature: String,
    /** The file's header names as shown, in order. */
    val headers: List<String>,
    val date: CsvColumnRef,
    val description: CsvColumnRef,
    val amount: CsvColumnRef? = null,
    val debit: CsvColumnRef? = null,
    val credit: CsvColumnRef? = null,
    val memo: CsvColumnRef? = null,
    val splitDebitCredit: Boolean = false,
    val dateFormat: DateFormat,
    val flipSigns: Boolean,
    /** Epoch millis of the last import that used it. */
    val lastUsedAt: Long
)

/** What a file's headers matched among the saved layouts. */
sealed interface CsvLayoutMatch {
    /** Saved for this account with the same headers: applied, the user just checks the preview. */
    data class SameAccount(val layout: SavedCsvLayout) : CsvLayoutMatch
    /** Saved with the same headers for a different account: offered, the user must confirm it. */
    data class OtherAccount(val layout: SavedCsvLayout) : CsvLayoutMatch
    data object None : CsvLayoutMatch
}

/** Where the mapping shown for a file came from. */
sealed interface CsvLayoutSource {
    data object SavedForAccount : CsvLayoutSource
    data class SavedForOtherAccount(val accountName: String) : CsvLayoutSource
    /** Headers not seen before for any account: pre-filled by header name where possible. */
    data object New : CsvLayoutSource
    /** The file has no header row: mapped by column number and never saved. */
    data object NoHeader : CsvLayoutSource
}

/** The CSV mapping step of an import: the file's columns, the chosen mapping and where it came from. */
data class CsvMappingState(
    val file: CsvFileLayout,
    val mapping: CsvMapping,
    val source: CsvLayoutSource,
    /** False only for a layout borrowed from another account, until the user confirms it. */
    val confirmed: Boolean
) {
    val message: String
        get() = when (source) {
            CsvLayoutSource.SavedForAccount -> "Using the layout you saved for this account. Check the preview, then import."
            is CsvLayoutSource.SavedForOtherAccount ->
                "Using the layout saved for ${source.accountName}. Check the signs below, then confirm."
            CsvLayoutSource.New -> "Choose which column holds each field. The layout is saved for this account when the import finishes."
            CsvLayoutSource.NoHeader -> "This file has no header row, so its columns can't be recognised. Choose which " +
                "column holds each field. This layout isn't saved."
        }
}

/** Header-name suggestions for the column dropdowns (starting points only; the preview is the check). */
data class CsvHeaderPreset(
    val name: String,
    val date: String,
    val description: String,
    val amount: String? = null,
    val debit: String? = null,
    val credit: String? = null,
    val memo: String? = null
)

object CsvPresets {
    /** Chase credit card. Chase already signs purchases negative and payments positive: no flip. */
    val CHASE_CREDIT = CsvHeaderPreset(
        name = "Chase", date = "Transaction Date", description = "Description", amount = "Amount", memo = "Memo"
    )

    /** Citibank credit card: separate Debit (charges) and Credit (payments, refunds) columns. */
    val CITI_CREDIT = CsvHeaderPreset(
        name = "Citi", date = "Date", description = "Description", debit = "Debit", credit = "Credit"
    )

    val ALL = listOf(CHASE_CREDIT, CITI_CREDIT)

    private val GENERIC: Map<CsvField, List<String>> = mapOf(
        CsvField.DATE to listOf("Date", "Transaction Date", "Trans Date", "Trans. Date", "Posted Date", "Posting Date", "Post Date"),
        CsvField.DESCRIPTION to listOf("Description", "Payee", "Name", "Merchant", "Details", "Transaction Description"),
        CsvField.AMOUNT to listOf("Amount", "Transaction Amount"),
        CsvField.DEBIT to listOf("Debit", "Debit Amount", "Withdrawal", "Withdrawals"),
        CsvField.CREDIT to listOf("Credit", "Credit Amount", "Deposit", "Deposits"),
        CsvField.MEMO to listOf("Memo", "Notes", "Note")
    )

    /** Header names that usually hold [field], most specific first. */
    fun namesFor(field: CsvField): List<String> {
        val fromPresets = ALL.mapNotNull { preset ->
            when (field) {
                CsvField.DATE -> preset.date
                CsvField.DESCRIPTION -> preset.description
                CsvField.AMOUNT -> preset.amount
                CsvField.DEBIT -> preset.debit
                CsvField.CREDIT -> preset.credit
                CsvField.MEMO -> preset.memo
            }
        }
        return (fromPresets + GENERIC.getValue(field)).distinctBy { CsvHeaders.normalize(it) }
    }
}

/** The lookup order for a CSV file's mapping, and conversion to and from saved layouts. Pure. */
object CsvLayoutMatcher {

    /**
     * a. a layout saved for [accountId] with the same [signature]; b. the most recently used layout with
     * that signature saved for another account; c. none. A file with no header ([signature] null) never matches.
     */
    fun match(accountId: Long?, signature: String?, layouts: List<SavedCsvLayout>): CsvLayoutMatch {
        if (signature == null) return CsvLayoutMatch.None
        val same = layouts.filter { it.headerSignature == signature }
        same.firstOrNull { it.accountId == accountId }?.let { return CsvLayoutMatch.SameAccount(it) }
        same.maxByOrNull { it.lastUsedAt }?.let { return CsvLayoutMatch.OtherAccount(it) }
        return CsvLayoutMatch.None
    }

    /** The account's most recently used layout (for pre-filling changed headers by name). */
    fun mostRecentFor(accountId: Long?, layouts: List<SavedCsvLayout>): SavedCsvLayout? =
        layouts.filter { it.accountId == accountId }.maxByOrNull { it.lastUsedAt }

    /** [layout] applied to [file], columns found by header name; null when a required one is missing. */
    fun apply(layout: SavedCsvLayout, file: CsvFileLayout): CsvMapping? {
        fun col(ref: CsvColumnRef?): Int? = ref?.let { file.indexOfHeader(it.header, it.index) }
        val mapping = CsvMapping(
            date = col(layout.date),
            description = col(layout.description),
            amount = col(layout.amount),
            debit = col(layout.debit),
            credit = col(layout.credit),
            memo = col(layout.memo),
            splitDebitCredit = layout.splitDebitCredit,
            dateFormat = layout.dateFormat,
            flipSigns = layout.flipSigns
        )
        return mapping.takeIf { it.isComplete }
    }

    /**
     * A starting mapping for headers no saved layout matches: each field takes the column named like the
     * account's [recent] layout's column for it, else a column with a known name (Chase, Citi, generic
     * names). Nothing is ever taken from a column's position, so a file with no header row gets nothing.
     */
    fun suggest(file: CsvFileLayout, recent: SavedCsvLayout?): CsvMapping {
        if (!file.hasHeader) return CsvMapping()
        fun byName(field: CsvField): Int? = CsvPresets.namesFor(field).firstNotNullOfOrNull { file.indexOfHeader(it) }
        fun fromRecent(ref: CsvColumnRef?): Int? = ref?.let { file.indexOfHeader(it.header) }

        val recentAmount = fromRecent(recent?.amount)
        val recentDebit = fromRecent(recent?.debit)
        val recentCredit = fromRecent(recent?.credit)
        val date = fromRecent(recent?.date) ?: byName(CsvField.DATE)
        val description = fromRecent(recent?.description) ?: byName(CsvField.DESCRIPTION)
        val amount = recentAmount ?: byName(CsvField.AMOUNT)
        val debit = recentDebit ?: byName(CsvField.DEBIT)
        val credit = recentCredit ?: byName(CsvField.CREDIT)
        val memo = fromRecent(recent?.memo) ?: byName(CsvField.MEMO)

        val split = when {
            recent?.splitDebitCredit == true && debit != null && credit != null -> true
            amount != null -> false
            else -> debit != null && credit != null
        }
        // The sign convention belongs to the amount column: keep the recent flip only when that same
        // column (by name) is the one being used.
        val sameAmountColumn = if (split) recentDebit != null && recentCredit != null else recentAmount != null
        val dateFormat = date?.let { CsvDates.detect(file.samplesFor(it)) } ?: recent?.dateFormat ?: DateFormat.MM_DD_YYYY
        return CsvMapping(
            date = date,
            description = description,
            amount = if (split) null else amount,
            debit = if (split) debit else null,
            credit = if (split) credit else null,
            memo = memo,
            splitDebitCredit = split,
            dateFormat = dateFormat,
            flipSigns = sameAmountColumn && recent?.flipSigns == true
        )
    }

    /** The mapping to show for [file] when importing into [accountId], following the lookup order. */
    fun resolve(
        file: CsvFileLayout,
        accountId: Long?,
        layouts: List<SavedCsvLayout>,
        accountName: (Long) -> String?
    ): CsvMappingState {
        if (!file.hasHeader) return CsvMappingState(file, CsvMapping(), CsvLayoutSource.NoHeader, confirmed = true)
        when (val match = match(accountId, file.signature, layouts)) {
            is CsvLayoutMatch.SameAccount -> apply(match.layout, file)?.let {
                return CsvMappingState(file, it, CsvLayoutSource.SavedForAccount, confirmed = true)
            }
            is CsvLayoutMatch.OtherAccount -> apply(match.layout, file)?.let {
                val name = accountName(match.layout.accountId) ?: "another account"
                return CsvMappingState(file, it, CsvLayoutSource.SavedForOtherAccount(name), confirmed = false)
            }
            CsvLayoutMatch.None -> Unit
        }
        return CsvMappingState(file, suggest(file, mostRecentFor(accountId, layouts)), CsvLayoutSource.New, confirmed = true)
    }

    /** The layout to save after importing [file] with [mapping]; null for a file with no header or an incomplete mapping. */
    fun toSaved(mapping: CsvMapping, file: CsvFileLayout, accountId: Long, now: Long): SavedCsvLayout? {
        val headers = file.headers ?: return null
        val signature = file.signature ?: return null
        if (!mapping.isComplete) return null
        fun ref(index: Int?): CsvColumnRef? = index?.let { i -> headers.getOrNull(i)?.let { CsvColumnRef(it, i) } }
        val split = mapping.splitDebitCredit
        return SavedCsvLayout(
            accountId = accountId,
            headerSignature = signature,
            headers = headers,
            date = ref(mapping.date) ?: return null,
            description = ref(mapping.description) ?: return null,
            amount = if (split) null else ref(mapping.amount),
            debit = if (split) ref(mapping.debit) else null,
            credit = if (split) ref(mapping.credit) else null,
            memo = ref(mapping.memo),
            splitDebitCredit = split,
            dateFormat = mapping.dateFormat,
            flipSigns = mapping.flipSigns,
            lastUsedAt = now
        )
    }
}
