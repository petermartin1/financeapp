package com.financeapp.data.fileimport

import com.financeapp.domain.model.Category

/** An imported split line with its category resolved to one of the user's categories (null = uncategorized). */
data class ResolvedSplit(val categoryId: Long?, val memo: String?, val amount: Long)

internal const val SPLIT_REMAINDER_MEMO = "Unallocated split remainder"

/**
 * Turns a file's split lines into splits ready to store (M20):
 * - each category is matched by full path ("Parent:Child"), then by a leaf name that only one
 *   category has, case-insensitively and ignoring a QIF "/Class" suffix; unknown, ambiguous and
 *   transfer ("[Account]") categories become uncategorized rather than guessed,
 * - when the lines don't sum to [parentAmount] an uncategorized remainder line is added, because
 *   stored splits must account for the whole transaction,
 * - a lone line that already equals the whole amount isn't a split, so the result is empty.
 */
fun resolveImportedSplits(
    parentAmount: Long,
    splits: List<ImportedSplit>,
    categories: List<Category>
): List<ResolvedSplit> = ImportCategoryResolver(categories).splits(parentAmount, splits)

/**
 * The category id to store on an imported transaction itself (TODO 0.13): the file's own category
 * (QIF `L`), or, for a "split" of a single line covering the whole amount, that line's category.
 * Null when the transaction is stored with split lines, or when the category is unknown, ambiguous
 * or a transfer ("[Account]") — those are left uncategorized rather than guessed.
 */
fun resolveImportedCategory(transaction: ImportedTransaction, categories: List<Category>): Long? =
    ImportCategoryResolver(categories).category(transaction)

/** Matches a file's category text against the user's categories (see [resolveImportedSplits]). */
class ImportCategoryResolver(categories: List<Category>) {
    private val byPath: Map<String, Category>
    private val byLeafName: Map<String, List<Category>>

    init {
        val byId = categories.associateBy { it.id }
        fun pathOf(category: Category): String {
            val names = mutableListOf(category.name)
            val seen = mutableSetOf(category.id)
            var parentId = category.parentId
            while (parentId != null && seen.add(parentId)) {
                val parent = byId[parentId] ?: break
                names.add(0, parent.name)
                parentId = parent.parentId
            }
            return names.joinToString(":") { it.trim().lowercase() }
        }
        byPath = categories.associateBy { pathOf(it) }
        byLeafName = categories.groupBy { it.name.trim().lowercase() }
    }

    /** The category id for [categoryPath], or null when it's blank, a transfer, unknown or ambiguous. */
    fun resolve(categoryPath: String?): Long? {
        val raw = categoryPath?.trim().orEmpty()
        if (raw.isEmpty() || raw.startsWith("[")) return null
        // A category's own name may have a slash ("Mortgage/Rent"), so the whole text is tried before
        // cutting a "/Class" off its end.
        var text = raw
        while (true) {
            val path = text.split(':').joinToString(":") { it.trim().lowercase() }
            byPath[path]?.let { return it.id }
            byLeafName[path.substringAfterLast(':')]?.let { return it.singleOrNull()?.id }
            if ('/' !in text) return null
            text = text.substringBeforeLast('/')
        }
    }

    fun splits(parentAmount: Long, splits: List<ImportedSplit>): List<ResolvedSplit> {
        if (splits.isEmpty()) return emptyList()
        val resolved = splits.map { ResolvedSplit(resolve(it.categoryPath), it.memo, it.amount) }
        val remainder = parentAmount - resolved.sumOf { it.amount }
        val complete = if (remainder == 0L) resolved else resolved + ResolvedSplit(null, SPLIT_REMAINDER_MEMO, remainder)
        return if (complete.size < 2) emptyList() else complete
    }

    fun category(transaction: ImportedTransaction): Long? {
        if (splits(transaction.amount, transaction.splits).isNotEmpty()) return null
        return resolve(transaction.category) ?: transaction.splits.singleOrNull()?.let { resolve(it.categoryPath) }
    }
}
