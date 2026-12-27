package com.financeapp.security

import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Security audit logging framework for tracking sensitive operations.
 *
 * IMPORTANT: Never put passwords, names, amounts or other sensitive data in an event's message.
 *
 * Events are logged to console and kept in memory (up to 1000 events).
 * Note: Events are NOT persisted to disk and will be lost on app restart.
 */
object SecurityAuditLogger {
    private val events = mutableListOf<SecurityEvent>()
    private const val MAX_EVENTS_IN_MEMORY = 1000

    /**
     * Log a security event.
     *
     * @param event The security event to log
     */
    fun log(event: SecurityEvent) {
        // Add timestamp if not set
        val timestampedEvent = if (event.timestamp == null) {
            event.copy(timestamp = Clock.System.now())
        } else {
            event
        }

        // Store in memory (limited size)
        synchronized(events) {
            events.add(timestampedEvent)
            if (events.size > MAX_EVENTS_IN_MEMORY) {
                events.removeAt(0)
            }
        }

        // Log to console in dev mode
        logToConsole(timestampedEvent)
    }

    /**
     * Log that the vault auto-locked after an idle timeout. Records how long the session had been
     * idle so this is diagnosable after the fact (e.g. a user surprised to land on the unlock
     * screen). Contains no sensitive data.
     */
    fun logSessionAutoLocked(idleMs: Long) {
        log(SecurityEvent(
            type = EventType.SESSION_AUTO_LOCKED,
            category = EventCategory.AUTHENTICATION,
            severity = Severity.INFO,
            message = "Vault auto-locked after ${idleMs / 1000}s idle"
        ))
    }

    /**
     * Get recent events (for debugging or UI display).
     *
     * @param count Number of recent events to return
     * @return List of recent security events
     */
    fun getRecentEvents(count: Int = 100): List<SecurityEvent> {
        return synchronized(events) {
            events.takeLast(count)
        }
    }

    /**
     * Clear all events (use with caution - for testing/dev only).
     */
    fun clear() {
        synchronized(events) {
            events.clear()
        }
    }

    // === PRIVATE HELPERS ===

    private fun logToConsole(event: SecurityEvent) {
        val level = when (event.severity) {
            Severity.INFO -> "INFO"
            Severity.WARNING -> "WARN"
            Severity.ERROR -> "ERROR"
            Severity.CRITICAL -> "CRITICAL"
        }
        println("[$level] [${event.category}] ${event.message}")
    }
}

/**
 * Security event data class.
 */
data class SecurityEvent(
    val type: EventType,
    val category: EventCategory,
    val severity: Severity,
    val message: String,
    val timestamp: Instant? = null
)

/**
 * Event types for different security operations.
 */
enum class EventType {
    SESSION_AUTO_LOCKED
}

/**
 * Event categories for organizing security events.
 */
enum class EventCategory {
    AUTHENTICATION
}

/**
 * Severity levels for security events.
 */
enum class Severity {
    INFO,
    WARNING,
    ERROR,
    CRITICAL
}
