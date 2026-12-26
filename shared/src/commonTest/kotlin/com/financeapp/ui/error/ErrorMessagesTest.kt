package com.financeapp.ui.error

import java.io.FileNotFoundException
import java.io.IOException
import java.net.UnknownHostException
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ErrorMessagesTest {
    @Test fun `sql errors never leak SQL and suggest a fix`() {
        val m = ErrorMessages.describe(SQLException("Syntax error in SQL statement \"SELECT * FROM TRANSACTIONS\"", "42000"))
        assertFalse(m.contains("SELECT", ignoreCase = true))
        assertTrue(m.contains("restart"), m)
    }

    @Test fun `constraint violations explain the conflict`() {
        val m = ErrorMessages.describe(RuntimeException("wrapped", SQLException("Referential integrity constraint violation: FK_X", "23506")))
        assertTrue(m.contains("conflicts with existing data"), m)
        assertFalse(m.contains("FK_X"))
    }

    @Test fun `file and network errors say what to check`() {
        assertTrue(ErrorMessages.describe(FileNotFoundException("/Users/x/a.qif (No such file)")).contains("couldn't be found"))
        assertFalse(ErrorMessages.describe(FileNotFoundException("/Users/x/a.qif")).contains("/Users"))
        assertTrue(ErrorMessages.describe(IOException("boom")).contains("permission"))
        assertTrue(ErrorMessages.describe(UnknownHostException("query1.finance.yahoo.com")).contains("internet connection"))
    }

    @Test fun `a full disk says to free up space`() {
        val m = ErrorMessages.describe(IOException("No space left on device"))
        assertTrue(m.contains("disk is full"), m)
        val wrapped = ErrorMessages.describe(RuntimeException("x", SQLException("IO Exception: There is not enough space on the disk", "90028")))
        assertTrue(wrapped.contains("disk is full"), wrapped)
    }

    @Test fun `our own validation messages pass through`() {
        assertEquals("Amount must be greater than zero.", ErrorMessages.describe(IllegalArgumentException("Amount must be greater than zero.")))
    }

    @Test fun `technical or empty messages fall back`() {
        assertEquals("fb", ErrorMessages.describe(IllegalStateException("java.lang.NullPointerException at com.x.Y(Y.kt:3)"), "fb"))
        assertEquals("fb", ErrorMessages.describe(RuntimeException(), "fb"))
        assertEquals(ErrorMessages.GENERIC, ErrorMessages.describe(RuntimeException("  ")))
    }

    @Test
    fun `a slow or insecure connection is not blamed on a file`() {
        val timeout = ErrorMessages.describe(io.ktor.client.plugins.HttpRequestTimeoutException("https://bank.example", 60_000L))
        assertTrue("took too long" in timeout, timeout)
        val ssl = ErrorMessages.describe(javax.net.ssl.SSLHandshakeException("bad cert"))
        assertTrue("secure connection" in ssl, ssl)
        val reset = ErrorMessages.describe(java.net.SocketException("Connection reset"))
        assertTrue("reach the server" in reset, reset)
    }
}
