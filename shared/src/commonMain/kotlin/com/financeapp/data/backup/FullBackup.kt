package com.financeapp.data.backup

/** A backup or restore problem with a message fit to show the user as-is. */
class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Complete, encrypted backups of the whole database (M15). A backup holds the still-encrypted
 * database file plus the vault that seals its key, so it opens with the master password that was
 * current when the backup was made. Restoring is staged and finished on the next launch, before
 * the vault or database are opened.
 */
interface FullBackup {
    /** Writes a backup of the live database to [targetPath]. */
    suspend fun createBackup(targetPath: String)

    /**
     * Checks that the backup at [sourcePath] is intact and that [password] (its master password or
     * recovery key) unlocks it, then stages it to replace the current data on the next launch.
     * Throws [BackupException] otherwise.
     */
    suspend fun stageRestore(sourcePath: String, password: CharArray)

    /** True when a restore is staged and waiting for the app to restart. */
    fun isRestorePending(): Boolean
}
