package com.financeapp.data.fileimport

import java.security.MessageDigest

/** What was decided about a bank file, by its contents (TODO 5.10). A file with no record is undecided. */
enum class FileOutcome {
    /** Already in the folder when it was chosen, so never offered. */
    EXISTING,
    IMPORTED,
    IGNORED,
    /** Imported in part: rows were refused, or some of its accounts are still to be imported. */
    PARTIAL
}

/** A decided file: which of its [sectionCount] accounts are in, and how many rows the last import refused. */
data class FileRecord(
    val outcome: FileOutcome,
    val sectionsDone: Set<Int> = emptySet(),
    val sectionCount: Int = 1,
    val refusedRows: Int = 0
)

/** A file found in the watched folder. */
data class SeenFile(val fingerprint: String, val name: String)

/** SHA-256 of a file's text: the same for a renamed copy, different when the contents change. */
fun fileFingerprint(content: String): String =
    MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/** Identifies the bank account a file's own account [number] names. */
fun sourceKeyForAccountNumber(number: String): String? =
    number.filter { it.isLetterOrDigit() }.lowercase().ifEmpty { null }?.let { "number:$it".take(MAX_SOURCE_KEY_LENGTH) }

/**
 * Identifies the bank account a file name such as "Chase1234_Activity20260131.csv" is for: the name
 * without its dates and copy number. Null unless digits such as a card's last four are left, since
 * a name like "transactions.csv" is the same for every account.
 */
fun sourceKeyForFileName(fileName: String): String? {
    val name = fileName.substringBeforeLast('.').lowercase()
        .replace(copyNumber, "")
        .replace(separatedDate, "")
        .replace(longNumber, "")
        .replace(yearNumber, "")
        .trim()
    return if (threeDigits.containsMatchIn(name)) "name:$name".take(MAX_SOURCE_KEY_LENGTH) else null
}

/** The longest source key stored (its column's size). */
const val MAX_SOURCE_KEY_LENGTH = 300

private val copyNumber = Regex("\\s*\\(\\d+\\)\\s*$")
private val separatedDate = Regex("(?<!\\d)(\\d{4}[-_. ]\\d{1,2}[-_. ]\\d{1,2}|\\d{1,2}[-_. ]\\d{1,2}[-_. ]\\d{4})(?!\\d)")
private val longNumber = Regex("\\d{6,}")
private val yearNumber = Regex("(?<!\\d)20\\d{2}(?!\\d)")
private val threeDigits = Regex("\\d{3}")
