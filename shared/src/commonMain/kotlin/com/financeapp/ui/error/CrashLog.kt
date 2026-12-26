package com.financeapp.ui.error

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.sql.SQLException
import kotlin.time.Clock

/**
 * Persistent sink for errors surfaced through [AppErrorBus]. Appends a timestamped line (plus
 * the stack trace for throwables) to a log file so failures can be diagnosed after the fact
 * (R28). The desktop module is JVM-only, so java.io is used directly.
 *
 * The log is plain text beside an encrypted database, so it must not hold financial data: database
 * errors are logged without their message (H2 quotes the row), and quoted text is removed elsewhere.
 */
object CrashLog {

    /** Override in tests to capture entries instead of writing to disk. */
    var sink: (String) -> Unit = { appendTo(File(System.getProperty("user.home"), ".financeapp/logs"), it) }

    private const val MAX_BYTES = 1024 * 1024L

    fun record(message: String, throwable: Throwable? = null) {
        // Logging must never itself crash the caller.
        runCatching {
            val entry = buildString {
                append(Clock.System.now().toString())
                append("  ")
                append(withoutQuotedText(message))
                if (throwable != null) {
                    append('\n')
                    append(describe(throwable))
                }
            }
            sink(entry)
        }
    }

    private fun describe(throwable: Throwable): String =
        generateSequence(throwable) { it.cause?.takeIf { c -> c !== it } }.take(8).joinToString("Caused by: ") { t ->
            val detail = when {
                t is SQLException -> " (SQL state ${t.sqlState}, code ${t.errorCode})"
                // A wrapper made from its cause alone repeats the cause's message.
                t.message == null || generateSequence(t) { it.cause }.take(8).any(::isDatabase) -> ""
                else -> ": " + withoutQuotedText(t.message!!)
            }
            t.javaClass.name + detail + "\n" + t.stackTrace.joinToString("") { "\tat $it\n" }
        }

    private fun isDatabase(t: Throwable) = t is SQLException ||
        t.javaClass.name.startsWith("org.h2.") || t.javaClass.name.startsWith("org.jetbrains.exposed")

    private val quoted = Regex("(?s)\".*?\"|(?<!\\w)'.*?'(?!\\w)")

    private fun withoutQuotedText(text: String): String = quoted.replace(text, "[removed]")

    /** Appends to error.log in [dir], readable by its owner only; a full log is kept once as error.log.1. */
    internal fun appendTo(dir: File, entry: String) {
        dir.mkdirs()
        val log = File(dir, "error.log")
        if (log.length() > MAX_BYTES) {
            Files.move(log.toPath(), File(dir, "error.log.1").toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        log.createNewFile()
        try {
            Files.setPosixFilePermissions(log.toPath(), PosixFilePermissions.fromString("rw-------"))
        } catch (_: UnsupportedOperationException) { /* Windows: the user's folder is already private */ }
        log.appendText(entry + "\n")
    }
}
