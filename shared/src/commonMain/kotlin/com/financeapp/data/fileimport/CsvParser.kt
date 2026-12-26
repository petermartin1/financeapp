package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate

private const val BYTE_ORDER_MARK = '\uFEFF'

/** Older versions dropped a quote inside an unquoted field, and misread Windows-1252 accents. */
private val OLD_READINGS: List<(String) -> String> = listOf(
    { it.replace("\"", "") }, ::misreadAsUtf8, { misreadAsUtf8(it.replace("\"", "")) }
)

class CsvParser {

    fun parse(
        content: String,
        config: CsvImportConfig
    ): Result<List<ImportedTransaction>> = parseDetailed(content, config).map { it.transactions }

    /** Like [parse], but also reports how many data rows couldn't be read (bad or missing date/amount). */
    fun parseDetailed(content: String, config: CsvImportConfig): Result<ParsedImport> {
        return try {
            // Tokenize the whole document so quoted fields may contain commas and newlines
            // (RFC 4180), rather than splitting on physical lines first.
            val rows = readRows(content)

            if (rows.isEmpty()) {
                return Result.failure(ImportError.ParseError("Empty CSV file"))
            }

            // Skip header rows
            val dataRows = rows.drop(config.headerRows)

            val raw = dataRows.mapNotNull { columns -> parseRow(columns, config) }

            Result.success(ParsedImport(raw.withStableFitIds("CSV", OLD_READINGS), skippedRows = dataRows.size - raw.size))
        } catch (e: Exception) {
            Result.failure(ImportError.ParseError("Couldn't read this CSV file. ${com.financeapp.ui.error.ErrorMessages.describe(e, "Check that it has a header row and consistent columns, then try again.")}"))
        }
    }

    private fun parseRow(columns: List<String>, config: CsvImportConfig): RawImported? {
        // Some banks leave empty columns off the end of a row, so a missing one reads as empty.
        val dateStr = columns.getOrNull(config.dateColumn).orEmpty()
        val amountStr = columns.getOrNull(config.amountColumn).orEmpty()
        val description = columns.getOrNull(config.descriptionColumn).orEmpty()
        val memo = config.memoColumn?.let { columns.getOrNull(it) }

        val date = parseDate(dateStr, config.dateFormat) ?: return null
        // Drop the row when the amount can't be parsed rather than silently importing $0.00.
        val amount = if (config.creditColumn != null) {
            val signed = parseDebitCredit(amountStr, columns.getOrNull(config.creditColumn)) ?: return null
            if (config.invertAmount) -signed else signed
        } else {
            parseAmount(amountStr, config) ?: return null
        }

        val type = if (amount >= 0) TransactionType.CREDIT else TransactionType.DEBIT

        return RawImported(
            date = date,
            amount = amount,
            name = description.trim(),
            memo = memo?.trim()?.takeIf { it.isNotEmpty() },
            checkNumber = null,
            type = type
        )
    }

    /**
     * Splits the CSV document into rows of fields, honoring quoted fields that contain commas,
     * escaped quotes (""), and embedded newlines. Only a quote that starts a field quotes it; any other
     * is text (27" MONITOR). Fully-empty rows are dropped, as is a leading
     * byte-order mark. With [limit], stops once that many non-empty rows have been read.
     */
    fun readRows(content: String, limit: Int = Int.MAX_VALUE): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var fieldStarted = false
        var i = 0

        fun endField() {
            currentRow.add(field.toString().trim())
            field.clear()
            fieldStarted = false
        }
        fun endRow() {
            endField()
            if (currentRow.any { it.isNotEmpty() }) rows.add(currentRow)
            currentRow = mutableListOf()
        }

        // A UTF-8 byte-order mark (common in Windows exports) is not part of the first header.
        if (content.startsWith(BYTE_ORDER_MARK)) i = 1

        while (i < content.length && rows.size < limit) {
            val char = content[i]
            when {
                inQuotes -> when {
                    char == '"' && i + 1 < content.length && content[i + 1] == '"' -> {
                        field.append('"') // escaped quote
                        i++
                    }
                    char == '"' -> inQuotes = false
                    else -> field.append(char) // commas and newlines are literal inside quotes
                }
                char == '"' && !fieldStarted -> {
                    inQuotes = true
                    fieldStarted = true
                }
                char == ',' -> endField()
                char == '\n' -> endRow()
                char == '\r' -> { /* part of CRLF; row break handled by \n */ }
                else -> {
                    field.append(char)
                    if (!char.isWhitespace()) fieldStarted = true
                }
            }
            i++
        }
        // Flush the trailing field/row (file may not end with a newline).
        if (rows.size < limit) endRow()

        return rows
    }

    private fun parseDate(dateStr: String, format: DateFormat): LocalDate? = CsvDates.parse(dateStr, format)

    /**
     * Separate Debit/Credit columns: exactly one is filled per row. The column decides the sign
     * (debit = outflow, credit = inflow) regardless of how the bank signs the number itself.
     */
    private fun parseDebitCredit(debitStr: String, creditStr: String?): Long? {
        val debit = AmountParser.parseToCents(debitStr)
        val credit = creditStr?.let { AmountParser.parseToCents(it) }
        // Some banks write 0.00 in the unused column instead of leaving it blank.
        if (debit != null && debit != 0L) return -kotlin.math.abs(debit)
        if (credit != null && credit != 0L) return kotlin.math.abs(credit)
        return debit ?: credit
    }

    private fun parseAmount(amountStr: String, config: CsvImportConfig): Long? {
        val amount = AmountParser.parseToCents(amountStr) ?: return null

        // Apply sign inversion if configured
        return if (config.invertAmount) -amount else amount
    }
}

data class CsvImportConfig(
    val headerRows: Int = 1,
    val dateColumn: Int,
    val amountColumn: Int,
    val descriptionColumn: Int,
    val memoColumn: Int? = null,
    val dateFormat: DateFormat = DateFormat.MM_DD_YYYY,
    val invertAmount: Boolean = false,  // Some banks show debits as positive ("Flip signs")
    // When set, [amountColumn] is the Debit (outflow) column and this is the Credit (inflow)
    // column. Each column fixes its sign (debit negative, credit positive); [invertAmount] then
    // flips the result, for a file whose columns are labelled the other way round.
    val creditColumn: Int? = null
)

enum class DateFormat {
    MM_DD_YYYY,  // 12/31/2024
    DD_MM_YYYY,  // 31/12/2024
    YYYY_MM_DD   // 2024-12-31
}
