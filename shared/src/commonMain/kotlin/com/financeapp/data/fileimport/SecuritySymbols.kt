package com.financeapp.data.fileimport

/** The most characters a security's symbol can have in the database. */
private const val MAX_SYMBOL_LENGTH = 20

/** The most characters a security's name can have in the database. */
internal const val MAX_SECURITY_NAME_LENGTH = 255

/**
 * The symbol to file a security under when the file gives [text], its ticker or (with no security
 * list) its full name. Text too long for a symbol becomes its start plus a hash of all of it, so
 * the same name always gets the same symbol and similar names ("... Index", "... ETF") don't share one.
 */
internal fun symbolFor(text: String): String {
    val symbol = text.trim()
    if (symbol.length <= MAX_SYMBOL_LENGTH) return symbol
    val hash = ImportFitId.fnv1a(symbol.uppercase()).takeLast(6).padStart(6, '0').uppercase()
    return symbol.take(MAX_SYMBOL_LENGTH - hash.length - 1) + "~" + hash
}
