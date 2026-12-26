package com.financeapp.ui.error

import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import java.sql.SQLException
import javax.net.ssl.SSLException

/**
 * Turns an exception into text that is safe and useful to show a user: what went wrong in plain
 * words and, where we can tell, how to fix it. Raw exception text, SQL and class names are never
 * returned (they still go to the crash log via [CrashLog]). TODO 7.5.
 */
object ErrorMessages {
    const val GENERIC = "Something went wrong. Please try again."

    private val diskFull = Regex("(?i)(no space left on device|not enough space on the disk|disk full|disk quota exceeded)")

    private val technical = Regex(
        "(?i)(exception|\\bsql\\b|jdbc|\\borg\\.|\\bjava\\.|\\bkotlin\\.|\\bcom\\.|\\bat \\S+\\(|stack ?trace|\\bselect\\b.+\\bfrom\\b|\\binsert into\\b|\\bnull\\b|\\berror code\\b)"
    )

    /**
     * A user-facing explanation of [e]. Known failure kinds (database, file, network) get a fixed
     * message with a suggested fix; our own validation messages pass through unchanged; anything
     * that looks technical is replaced by [fallback].
     */
    fun describe(e: Throwable?, fallback: String = GENERIC): String {
        if (e == null) return fallback
        val chain = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(8).toList()
        if (chain.any { t -> t.message?.let(diskFull::containsMatchIn) == true }) {
            return "Your disk is full. Free up some space, then try again."
        }
        chain.firstOrNull { it is SQLException || it.javaClass.name.startsWith("org.jetbrains.exposed") || it.javaClass.name.startsWith("org.h2.") }?.let { sql ->
            val state = (sql as? SQLException)?.sqlState.orEmpty()
            return if (state.startsWith("23")) {
                "That change conflicts with existing data (for example, an item that is still in use elsewhere). " +
                    "Review what you entered and try again."
            } else {
                "The database couldn't complete that. Check that your disk has free space, then try again; " +
                    "if it keeps happening, restart the app."
            }
        }
        chain.firstOrNull { it is SSLException }?.let {
            return "Couldn't make a secure connection to the server. Check your internet connection and your computer's date and time, then try again."
        }
        // These are IOExceptions too, but the network's fault, not a file's.
        chain.firstOrNull { it is UnknownHostException || it is SocketException || it is SocketTimeoutException || it is UnresolvedAddressException }?.let {
            return "Couldn't reach the server. Check your internet connection and try again."
        }
        chain.firstOrNull { it is InterruptedIOException || it.javaClass.name.endsWith("TimeoutException") }?.let {
            return "The server took too long to answer. Try again in a few minutes."
        }
        chain.firstOrNull { it is FileNotFoundException }?.let {
            return "The file couldn't be found. Check that it still exists and hasn't been moved, then try again."
        }
        chain.firstOrNull { it is IOException }?.let {
            return "The file couldn't be read or written. Check that it isn't open in another program and that you " +
                "have permission to use it, then try again."
        }
        val msg = e.message?.trim().orEmpty()
        if (msg.isEmpty() || technical.containsMatchIn(msg)) return fallback
        return msg
    }
}
