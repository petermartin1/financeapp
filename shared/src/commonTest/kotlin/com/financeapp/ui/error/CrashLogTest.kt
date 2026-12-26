package com.financeapp.ui.error

import com.financeapp.db.schema.Payees
import com.financeapp.test.createTestDatabase
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.*

/** The log is plain text beside an encrypted database: it must never hold what the database holds. */
class CrashLogTest {

    private val entries = mutableListOf<String>()
    private val realSink = CrashLog.sink

    @BeforeTest fun capture() { CrashLog.sink = { entries += it } }
    @AfterTest fun restore() { CrashLog.sink = realSink }

    @Test
    fun `a database error is logged without the values H2 quotes`() {
        val db = createTestDatabase()
        val error = assertFails {
            transaction(db) { repeat(2) { Payees.insert { it[name] = "Dr Secret Clinic" } } }
        }
        assertTrue(generateSequence(error as Throwable) { it.cause }.any { "Secret" in it.message.orEmpty() }, "the raw error must hold the value")

        CrashLog.record("Couldn't save the payee", error)

        val entry = entries.single()
        assertFalse("Secret" in entry, entry)
        assertTrue("23505" in entry, "the SQL state is kept for diagnosis: $entry")
        assertTrue("CrashLogTest" in entry, "the stack trace is kept")
    }

    @Test
    fun `quoted names are removed from messages but apostrophes are left alone`() {
        CrashLog.record("Couldn't rename: a payee named \"Acme Loans\" already exists", IllegalStateException("can't use 'Acme Loans' here"))
        val entry = entries.single()
        assertFalse("Acme" in entry, entry)
        assertTrue("Couldn't rename: a payee named [removed] already exists" in entry, entry)
        assertTrue("can't use [removed] here" in entry, entry)
    }

    @Test
    fun `the log file is private to its owner and stops growing`() {
        val dir = Files.createTempDirectory("crashlog").toFile()
        try {
            val log = File(dir, "error.log")
            CrashLog.appendTo(dir, "first")
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(log.toPath())))

            log.appendText("x".repeat(1024 * 1024 + 1))
            CrashLog.appendTo(dir, "after the limit")
            assertEquals("after the limit\n", log.readText())
            assertTrue(File(dir, "error.log.1").readText().startsWith("first"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
