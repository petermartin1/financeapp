package com.financeapp.data.ofx

import com.financeapp.data.fileimport.ImportSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfxStatusTest {

    // OFX 1.x is SGML: leaf elements like <CODE> are not closed.
    private val sgmlSuccess = """
        <OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>0
        <SEVERITY>INFO</STATUS><DTSERVER>20260926</SONRS></SIGNONMSGSRSV1>
        <BANKMSGSRSV1><STMTTRNRS><TRNUID>1<STATUS><CODE>0<SEVERITY>INFO</STATUS></STMTTRNRS></BANKMSGSRSV1></OFX>
    """.trimIndent()

    private val sgmlAuthFailure = """
        <OFX><SIGNONMSGSRSV1><SONRS><STATUS><CODE>15500
        <SEVERITY>ERROR</STATUS></SONRS></SIGNONMSGSRSV1></OFX>
    """.trimIndent()

    private val xmlSuccess =
        "<OFX><SONRS><STATUS><CODE>0</CODE><SEVERITY>INFO</SEVERITY></STATUS></SONRS></OFX>"

    private val xmlStatementError =
        "<OFX><SONRS><STATUS><CODE>0</CODE></STATUS></SONRS>" +
            "<STMTTRNRS><STATUS><CODE>2003</CODE><SEVERITY>ERROR</SEVERITY></STATUS></STMTTRNRS></OFX>"

    @Test
    fun `an SGML success response has no error code`() {
        assertNull(OfxStatus.firstErrorCode(sgmlSuccess))
    }

    @Test
    fun `an XML success response has no error code`() {
        assertNull(OfxStatus.firstErrorCode(xmlSuccess))
    }

    @Test
    fun `a statement-level error after a successful signon is reported`() {
        assertEquals("2003", OfxStatus.firstErrorCode(xmlStatementError))
    }

    @Test
    fun `an SGML authentication failure is detected`() {
        assertEquals("15500", OfxStatus.firstErrorCode(sgmlAuthFailure))
        assertTrue(OfxStatus.isAuthenticationError(sgmlAuthFailure))
    }

    @Test
    fun `a success response is not an authentication error`() {
        assertFalse(OfxStatus.isAuthenticationError(sgmlSuccess))
        assertFalse(OfxStatus.isAuthenticationError(xmlStatementError))
    }

    // --- per-account sync outcome ---

    private val summary = ImportSummary(totalInFile = 2, imported = 2, duplicates = 0, errors = 0)

    @Test
    fun `a bank error in the statement response fails the account without importing`() {
        var importCalled = false
        val outcome = syncStatementForAccount(Result.success(xmlStatementError)) {
            importCalled = true
            Result.success(summary)
        }
        assertIs<AccountSyncOutcome.Failed>(outcome)
        assertFalse(importCalled)
    }

    @Test
    fun `an import failure fails the account`() {
        val outcome = syncStatementForAccount(Result.success(sgmlSuccess)) {
            Result.failure(IllegalStateException("Failed to parse OFX"))
        }
        assertIs<AccountSyncOutcome.Failed>(outcome)
    }

    @Test
    fun `a fetch failure fails the account`() {
        val outcome = syncStatementForAccount(Result.failure(Exception("timeout"))) { Result.success(summary) }
        assertIs<AccountSyncOutcome.Failed>(outcome)
    }

    @Test
    fun `a successful fetch and import yields the import summary`() {
        val outcome = syncStatementForAccount(Result.success(sgmlSuccess)) { Result.success(summary) }
        assertEquals(AccountSyncOutcome.Imported(summary), outcome)
    }
}

class SyncSummaryMessageTest {
    @Test
    fun `a partial sync reports how many accounts failed`() {
        assertEquals(
            "Synced: 3 imported, 1 duplicates — 1 account failed to sync",
            SyncSummary(imported = 3, duplicates = 1, failedAccounts = 1).message()
        )
    }

    @Test
    fun `a clean sync does not mention failures`() {
        assertEquals("Synced: 3 imported, 1 duplicates", SyncSummary(imported = 3, duplicates = 1).message())
    }
}
