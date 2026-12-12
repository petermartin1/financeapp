package com.financeapp.domain.reporting

private val FORMULA_TRIGGERS = setOf('=', '+', '-', '@', '\t', '\r')
private val QUOTE_TRIGGERS = setOf(',', ';', '"', '\n', '\r', '\t')

/**
 * Quotes a text field for CSV, and neutralises text a spreadsheet would run as a formula by
 * prefixing it with `'` (TODO 0.50). Only text goes through here; amounts are written as-is.
 */
fun csvField(raw: String): String {
    // A trigger after leading whitespace still runs in some spreadsheets (" =1+1").
    val first = raw.firstOrNull { !it.isWhitespace() || it in FORMULA_TRIGGERS }
    val value = if (first != null && first in FORMULA_TRIGGERS) "'$raw" else raw
    // ';' and tab are the field separator in some locales, so they are quoted like ','.
    return if (value.any { it in QUOTE_TRIGGERS }) {
        "\"${value.replace("\"", "\"\"")}\""
    } else {
        value
    }
}

/** Cents as a plain CSV amount: "-1234.56" (no grouping, no currency sign). */
fun csvAmount(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    val abs = if (cents < 0) -cents else cents
    return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
}
