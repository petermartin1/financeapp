package com.financeapp.data.ofx

import com.financeapp.data.fileimport.ImportSummary

/**
 * Reads OFX `<STATUS><CODE>` values. OFX 1.x responses are SGML and leave leaf elements unclosed
 * (`<CODE>0`), while OFX 2.x is XML (`<CODE>0</CODE>`), so codes are matched without requiring a
 * closing tag. A response can carry several status blocks (signon, then each statement).
 */
object OfxStatus {
    // 0 = success, 1 = "client is up-to-date" (informational). Anything else is a failure.
    private val OK_CODES = setOf("0", "1")

    private val AUTH_CODES = setOf(
        "2000",  // General authentication error
        "2002",  // Account locked
        "15500", // Signon invalid
        "15000"  // Must change password
    )

    private val CODE = Regex("<CODE>\\s*(\\d+)", RegexOption.IGNORE_CASE)

    fun codes(response: String): List<String> = CODE.findAll(response).map { it.groupValues[1] }.toList()

    /** The first non-success status code in [response], or null if every status is a success. */
    fun firstErrorCode(response: String): String? = codes(response).firstOrNull { it !in OK_CODES }

    fun isAuthenticationError(response: String): Boolean = codes(response).any { it in AUTH_CODES }
}

sealed class AccountSyncOutcome {
    data class Imported(val summary: ImportSummary) : AccountSyncOutcome()
    data class Failed(val reason: String) : AccountSyncOutcome()
}

/**
 * Decides one connected account's sync result: a fetch failure, a bank error status in the
 * statement response, or a failed import all count as a failed account (never a silent success),
 * and nothing is imported from a response the bank marked as an error.
 */
internal inline fun syncStatementForAccount(
    fetched: Result<String>,
    import: (String) -> Result<ImportSummary>
): AccountSyncOutcome {
    val content = fetched.getOrElse { return AccountSyncOutcome.Failed("Fetch failed") }
    OfxStatus.firstErrorCode(content)?.let { return AccountSyncOutcome.Failed("Bank returned error code $it") }
    return import(content).fold(
        onSuccess = { AccountSyncOutcome.Imported(it) },
        onFailure = { AccountSyncOutcome.Failed("Import failed") }
    )
}
