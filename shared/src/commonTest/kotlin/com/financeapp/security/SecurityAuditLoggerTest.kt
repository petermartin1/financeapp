package com.financeapp.security

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class SecurityAuditLoggerTest {

    @BeforeTest fun setUp() = SecurityAuditLogger.clear()
    @AfterTest fun tearDown() = SecurityAuditLogger.clear()

    private fun last() = SecurityAuditLogger.getRecentEvents(1).single()

    @Test
    fun `auto-lock records the idle time in whole seconds`() {
        SecurityAuditLogger.logSessionAutoLocked(600_000)
        assertEquals("Vault auto-locked after 600s idle", last().message)
        SecurityAuditLogger.logSessionAutoLocked(1_999)
        assertEquals("Vault auto-locked after 1s idle", last().message)
    }

    @Test
    fun `events get a timestamp unless they already have one`() {
        SecurityAuditLogger.logSessionAutoLocked(1_000)
        assertNotNull(last().timestamp)

        val fixed = Instant.fromEpochMilliseconds(1_000)
        SecurityAuditLogger.log(
            SecurityEvent(EventType.SESSION_AUTO_LOCKED, EventCategory.AUTHENTICATION, Severity.INFO, "m", timestamp = fixed)
        )
        assertEquals(fixed, last().timestamp)
    }

    @Test
    fun `only the newest 1000 events are kept`() {
        repeat(1_001) { i ->
            SecurityAuditLogger.log(SecurityEvent(EventType.SESSION_AUTO_LOCKED, EventCategory.AUTHENTICATION, Severity.INFO, "e$i"))
        }
        val kept = SecurityAuditLogger.getRecentEvents(5_000)
        assertEquals(1_000, kept.size)
        assertEquals("e1", kept.first().message, "the oldest event is dropped first")
        assertEquals("e1000", kept.last().message)
    }

    @Test
    fun `recent events returns the last n in logged order`() {
        repeat(5) { i ->
            SecurityAuditLogger.log(SecurityEvent(EventType.SESSION_AUTO_LOCKED, EventCategory.AUTHENTICATION, Severity.INFO, "e$i"))
        }
        assertEquals(listOf("e3", "e4"), SecurityAuditLogger.getRecentEvents(2).map { it.message })
    }

    @Test
    fun `clear removes every event`() {
        SecurityAuditLogger.logSessionAutoLocked(1_000)
        SecurityAuditLogger.clear()
        assertTrue(SecurityAuditLogger.getRecentEvents().isEmpty())
    }
}
