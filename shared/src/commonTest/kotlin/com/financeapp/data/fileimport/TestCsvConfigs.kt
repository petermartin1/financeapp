package com.financeapp.data.fileimport

/** Fixed column-number parser configurations for CsvParser tests (the app maps columns by header name). */
object TestCsvConfigs {
    /** Date, Amount, Description. */
    val GENERIC = CsvImportConfig(headerRows = 1, dateColumn = 0, amountColumn = 1, descriptionColumn = 2)

    /** Citi: Status, Date, Description, Debit, Credit. */
    val CITI = CsvImportConfig(headerRows = 1, dateColumn = 1, descriptionColumn = 2, amountColumn = 3, creditColumn = 4)
}
