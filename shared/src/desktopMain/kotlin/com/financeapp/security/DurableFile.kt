package com.financeapp.security

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Crash-safe file replacement for small, critical files (vault.json, finance.config, preferences).
 *
 * Writes to a temp file in the same folder, fsyncs it, atomically moves it over the target and
 * fsyncs the folder, so after a power cut the target holds either the old or the new content —
 * never an empty or half-written file (TODO 0.47). With [keepBackup], a `.bak` mirror of the
 * new content is committed the same way first, as a second copy to recover from.
 */
object DurableFile {

    fun backupOf(target: File): File = File(target.absoluteFile.parentFile, target.name + ".bak")

    fun write(target: File, bytes: ByteArray, ownerOnly: Boolean = true, keepBackup: Boolean = false) {
        val dir = target.absoluteFile.parentFile
        dir.mkdirs()
        if (keepBackup) replace(backupOf(target), bytes, ownerOnly)
        replace(target.absoluteFile, bytes, ownerOnly)
    }

    private fun replace(target: File, bytes: ByteArray, ownerOnly: Boolean) {
        val dir = target.parentFile
        val tmp = File.createTempFile(target.name, ".tmp", dir)
        try {
            // Restrict before writing so the content is never readable with default permissions.
            if (ownerOnly) restrictOwnerOnly(tmp)
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            if (ownerOnly) restrictOwnerOnly(target)
            syncDirectory(dir)
        } finally {
            tmp.delete()
        }
    }

    /** Makes the rename itself durable. Not supported on Windows, where NTFS journals it. */
    private fun syncDirectory(dir: File) {
        try {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: Exception) { /* best effort */ }
    }

    fun restrictOwnerOnly(f: File) {
        val posix = try {
            Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------"))
            true
        } catch (_: Exception) { false }
        if (!posix) {
            try {
                f.setReadable(false, false); f.setReadable(true, true)
                f.setWritable(false, false); f.setWritable(true, true)
                f.setExecutable(false, false)
            } catch (_: Exception) { /* best effort */ }
        }
    }
}
