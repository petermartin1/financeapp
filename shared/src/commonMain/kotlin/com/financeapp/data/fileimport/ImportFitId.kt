package com.financeapp.data.fileimport

import kotlinx.datetime.LocalDate

/**
 * A parsed transaction before its import id is assigned. Keeping the id out of parsing lets us
 * derive a *stable* fitId from the transaction's content (not its row position), so the same
 * logical transaction deduplicates correctly across overlapping imports.
 */
internal data class RawImported(
    val date: LocalDate,
    val amount: Long,
    val name: String,
    val memo: String?,
    val checkNumber: String?,
    val type: TransactionType,
    val sic: String? = null,
    val splits: List<ImportedSplit> = emptyList(),
    val category: String? = null,
    val payeeGiven: Boolean = false,
    val isCleared: Boolean = false,
    val isReconciled: Boolean = false,
    /** The text the import id is derived from, when it must stay what an older version read. */
    val idName: String = name,
    val idMemo: String? = memo
)

/**
 * How older versions read a Windows-1252 file: as UTF-8, with each accented letter turned into a
 * replacement mark. Text that couldn't have come from such a file is returned as it is.
 */
internal fun misreadAsUtf8(text: String): String {
    if (text.all { it.code < 128 }) return text
    val windows1252 = charset("windows-1252")
    if (!windows1252.newEncoder().canEncode(text)) return text
    return String(text.toByteArray(windows1252), Charsets.UTF_8)
}

/**
 * Assigns each transaction a content-derived fitId. Genuinely identical transactions within the
 * same file are disambiguated by an occurrence index (0, 1, 2, …) so they stay distinct, while
 * remaining stable when the same file (or an overlapping one) is re-imported.
 *
 * [oldReadings] are the ways older versions misread text; a row they change also gets the id it had
 * then ([ImportedTransaction.legacyFitIds]), so a re-imported old file still finds its duplicates.
 */
internal fun List<RawImported>.withStableFitIds(
    prefix: String,
    oldReadings: List<(String) -> String> = listOf(::misreadAsUtf8)
): List<ImportedTransaction> {
    val ids = fitIds(prefix) { it }
    val oldIds = oldReadings.map { fitIds(prefix, it) }
    return mapIndexed { i, raw ->
        val legacy = oldReadings.indices.filter { r ->
            oldReadings[r](raw.idName) != raw.idName || raw.idMemo?.let(oldReadings[r]) != raw.idMemo
        }.map { oldIds[it][i] }

        raw.toImported(ids[i], legacy.distinct())
    }
}

internal fun RawImported.toImported(fitId: String, legacyFitIds: List<String> = emptyList()) = ImportedTransaction(
    fitId = fitId,
    date = date,
    amount = amount,
    name = name,
    memo = memo,
    checkNumber = checkNumber,
    type = type,
    sic = sic,
    splits = splits,
    category = category,
    payeeGiven = payeeGiven,
    isCleared = isCleared,
    isReconciled = isReconciled,
    legacyFitIds = legacyFitIds
)

/** Each row's content-derived id, with its text as [read] gives it. */
private fun List<RawImported>.fitIds(prefix: String, read: (String) -> String): List<String> {
    val occurrences = mutableMapOf<String, Int>()
    return map { raw ->
        val name = read(raw.idName)
        val memo = raw.idMemo?.let(read)
        val key = ImportFitId.contentKey(raw.date, raw.amount, name, memo)
        val occurrence = occurrences.getOrElse(key) { 0 }
        occurrences[key] = occurrence + 1
        ImportFitId.generate(prefix, raw.date, raw.amount, name, memo, occurrence)
    }
}

internal object ImportFitId {

    fun contentKey(date: LocalDate, amountCents: Long, name: String, memo: String?): String =
        "$date|$amountCents|${name.trim().lowercase()}|${(memo ?: "").trim().lowercase()}"

    fun generate(prefix: String, date: LocalDate, amountCents: Long, name: String, memo: String?, occurrence: Int): String {
        val hash = fnv1a(contentKey(date, amountCents, name, memo))
        return "${prefix}_${date}_${amountCents}_${hash}_$occurrence"
    }

    /** Deterministic, platform-independent 64-bit FNV-1a hash (hex). */
    fun fnv1a(input: String): String {
        var hash = 0xcbf29ce484222325uL
        for (ch in input) {
            hash = hash xor ch.code.toULong()
            hash *= 0x100000001b3uL
        }
        return hash.toString(16)
    }
}
