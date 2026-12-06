package com.financeapp.security

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class SecurityAuditLoggerTest {

    @BeforeTest fun setUp() = SecurityAuditLogger.clear()
    @AfterTest fun tearDown() = SecurityAuditLogger.clear()

    private fun last() = SecurityAuditLogger.getRecentEvents(1).single()

    @Test
    fun `user ids are masked to their first three characters`() {
        SecurityAuditLogger.logAuthFailure("johnsmith42", "Chase", "bad password")
        val event = last()
        assertEquals("joh***", event.userId)
        assertFalse(event.message.contains("johnsmith42"))
        assertEquals("Authentication failed: bad password", event.message)
        assertEquals(Severity.WARNING, event.severity)
    }

    @Test
    fun `a user id of three characters or fewer is masked entirely`() {
        SecurityAuditLogger.logAuthSuccess("bob", "Chase")
        assertEquals("***", last().userId)
    }

    @Test
    fun `passwords, tokens and keys are scrubbed from connection errors`() {
        SecurityAuditLogger.logConnectionFailure(
            "johnsmith", "Chase",
            "POST failed user=john password=hunter2 token=abc.def key=K123 status=500"
        )
        assertEquals(
            "Connection failed: POST failed user=john password=*** token=*** key=*** status=500",
            last().message
        )
    }

    @Test
    fun `credential keys hide their trailing numeric id`() {
        SecurityAuditLogger.logCredentialStored("bank_connection_123")
        assertEquals("Credential stored: bank_connection_XXX", last().message)
        SecurityAuditLogger.logCredentialRetrieved("ofx_password_7")
        assertEquals("Credential retrieved: ofx_password_XXX", last().message)
        SecurityAuditLogger.logCredentialDeleted("plain")
        assertEquals("Credential deleted: plain", last().message)
    }

    @Test
    fun `each helper records the matching event type and category`() {
        SecurityAuditLogger.logAuthSuccess("user1", "B")
        SecurityAuditLogger.logAuthFailure("user1", "B", "r")
        SecurityAuditLogger.logRateLimitExceeded("user1", "B")
        SecurityAuditLogger.logConnectionAttempt("user1", "B")
        SecurityAuditLogger.logConnectionSuccess("user1", "B")
        SecurityAuditLogger.logConnectionFailure("user1", "B", "e")
        SecurityAuditLogger.logCredentialStored("k")
        SecurityAuditLogger.logCredentialRetrieved("k")
        SecurityAuditLogger.logCredentialDeleted("k")
        SecurityAuditLogger.logCertificateValidationFailure("bank.example.com", "pin mismatch")
        SecurityAuditLogger.logSessionAutoLocked(600_000)

        assertEquals(
            listOf(
                EventType.AUTH_SUCCESS to EventCategory.AUTHENTICATION,
                EventType.AUTH_FAILURE to EventCategory.AUTHENTICATION,
                EventType.RATE_LIMIT_EXCEEDED to EventCategory.SECURITY,
                EventType.CONNECTION_ATTEMPT to EventCategory.CONNECTION,
                EventType.CONNECTION_SUCCESS to EventCategory.CONNECTION,
                EventType.CONNECTION_FAILURE to EventCategory.CONNECTION,
                EventType.CREDENTIAL_STORED to EventCategory.CREDENTIAL_MANAGEMENT,
                EventType.CREDENTIAL_RETRIEVED to EventCategory.CREDENTIAL_MANAGEMENT,
                EventType.CREDENTIAL_DELETED to EventCategory.CREDENTIAL_MANAGEMENT,
                EventType.CERT_VALIDATION_FAILURE to EventCategory.SECURITY,
                EventType.SESSION_AUTO_LOCKED to EventCategory.AUTHENTICATION
            ),
            SecurityAuditLogger.getRecentEvents().map { it.type to it.category }
        )
    }

    @Test
    fun `a certificate failure is logged as an error naming the host`() {
        SecurityAuditLogger.logCertificateValidationFailure("bank.example.com", "pin mismatch")
        val event = last()
        assertEquals(Severity.ERROR, event.severity)
        assertEquals("Certificate validation failed for bank.example.com: pin mismatch", event.message)
    }

    @Test
    fun `auto-lock records the idle time in whole seconds`() {
        SecurityAuditLogger.logSessionAutoLocked(600_000)
        assertEquals("Vault auto-locked after 600s idle", last().message)
        SecurityAuditLogger.logSessionAutoLocked(1_999)
        assertEquals("Vault auto-locked after 1s idle", last().message)
    }

    @Test
    fun `events get a timestamp unless they already have one`() {
        SecurityAuditLogger.logAuthSuccess("user1", "B")
        assertNotNull(last().timestamp)

        val fixed = Instant.fromEpochMilliseconds(1_000)
        SecurityAuditLogger.log(
            SecurityEvent(EventType.AUTH_SUCCESS, EventCategory.AUTHENTICATION, Severity.INFO, "m", timestamp = fixed)
        )
        assertEquals(fixed, last().timestamp)
    }

    @Test
    fun `only the newest 1000 events are kept`() {
        repeat(1_001) { i ->
            SecurityAuditLogger.log(SecurityEvent(EventType.AUTH_SUCCESS, EventCategory.AUTHENTICATION, Severity.INFO, "e$i"))
        }
        val kept = SecurityAuditLogger.getRecentEvents(5_000)
        assertEquals(1_000, kept.size)
        assertEquals("e1", kept.first().message, "the oldest event is dropped first")
        assertEquals("e1000", kept.last().message)
    }

    @Test
    fun `recent events returns the last n in logged order`() {
        repeat(5) { i ->
            SecurityAuditLogger.log(SecurityEvent(EventType.AUTH_SUCCESS, EventCategory.AUTHENTICATION, Severity.INFO, "e$i"))
        }
        assertEquals(listOf("e3", "e4"), SecurityAuditLogger.getRecentEvents(2).map { it.message })
    }

    @Test
    fun `events can be filtered by category and by severity`() {
        SecurityAuditLogger.logAuthSuccess("user1", "B")                         // AUTH / INFO
        SecurityAuditLogger.logConnectionFailure("user1", "B", "x")              // CONNECTION / WARNING
        SecurityAuditLogger.logCertificateValidationFailure("h", "r")            // SECURITY / ERROR

        assertEquals(listOf(EventType.CONNECTION_FAILURE),
            SecurityAuditLogger.getEventsByCategory(EventCategory.CONNECTION).map { it.type })
        assertEquals(listOf(EventType.CERT_VALIDATION_FAILURE),
            SecurityAuditLogger.getEventsBySeverity(Severity.ERROR).map { it.type })
        assertTrue(SecurityAuditLogger.getEventsBySeverity(Severity.CRITICAL).isEmpty())
    }

    @Test
    fun `clear removes every event`() {
        SecurityAuditLogger.logAuthSuccess("user1", "B")
        SecurityAuditLogger.clear()
        assertTrue(SecurityAuditLogger.getRecentEvents().isEmpty())
    }
}
