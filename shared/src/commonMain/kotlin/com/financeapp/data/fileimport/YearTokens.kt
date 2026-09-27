package com.financeapp.data.fileimport

/**
 * Resolves a year token to a four-digit year. A two-digit year uses the common POSIX pivot
 * (00–68 → 2000–2068, 69–99 → 1969–1999), shared by every importer so the same file text means the
 * same date whichever format it arrives in (L22). Longer tokens are taken as-is.
 */
internal fun expandYear(token: String): Int {
    val year = token.trim().toInt()
    return if (token.trim().length <= 2) {
        if (year < 69) 2000 + year else 1900 + year
    } else {
        year
    }
}
