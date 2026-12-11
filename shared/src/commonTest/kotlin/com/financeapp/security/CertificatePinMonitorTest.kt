package com.financeapp.security

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class CertificatePinMonitorTest {

    private val host = "bank.example.com"

    @BeforeTest fun setUp() = CertificatePinMonitor.clear()
    @AfterTest fun tearDown() = CertificatePinMonitor.clear()

    private fun daysAgo(days: Int) = Clock.System.now() - days.days

    @Test
    fun `a host with a primary and a backup pin of recent age has no warnings`() {
        CertificatePinMonitor.registerPin(host, "pinA")
        CertificatePinMonitor.registerPin(host, "pinB")
        assertEquals(emptyList(), CertificatePinMonitor.checkPinHealth())
    }

    @Test
    fun `a host with a single pin is flagged high for having no backup`() {
        CertificatePinMonitor.registerPin(host, "pinA")
        val warnings = CertificatePinMonitor.checkPinHealth()
        assertEquals(1, warnings.size)
        assertEquals(WarningSeverity.HIGH, warnings[0].severity)
        assertEquals("Only 1 pin(s) configured for bank.example.com. Add backup pins.", warnings[0].message)
    }

    @Test
    fun `a pin older than a year must be rotated immediately`() {
        CertificatePinMonitor.registerPin(host, "old", addedDate = daysAgo(400))
        CertificatePinMonitor.registerPin(host, "new")
        val warnings = CertificatePinMonitor.checkPinHealth()
        assertEquals(listOf(WarningSeverity.CRITICAL), warnings.map { it.severity })
        assertEquals("Pin for bank.example.com is 400 days old. Rotate immediately.", warnings[0].message)
    }

    @Test
    fun `a pin inside the warning window before its first birthday gets a medium warning`() {
        // Default window is 90 days: warn once a pin is more than 275 days old.
        CertificatePinMonitor.registerPin(host, "aging", addedDate = daysAgo(300))
        CertificatePinMonitor.registerPin(host, "fresh", addedDate = daysAgo(270))
        val warnings = CertificatePinMonitor.checkPinHealth()
        assertEquals(listOf(WarningSeverity.MEDIUM), warnings.map { it.severity })
        assertEquals("Pin for bank.example.com is 300 days old. Consider rotating soon.", warnings[0].message)
    }

    @Test
    fun `a shorter warning window delays the medium warning`() {
        CertificatePinMonitor.registerPin(host, "a", addedDate = daysAgo(300), expirationWarningDays = 30)
        CertificatePinMonitor.registerPin(host, "b", addedDate = daysAgo(340), expirationWarningDays = 30)
        val warnings = CertificatePinMonitor.checkPinHealth()
        assertEquals(1, warnings.size, "only the 340-day pin is within 30 days of a year")
        assertTrue(warnings[0].message.contains("340 days"))
    }

    @Test
    fun `each host is judged on its own pins`() {
        CertificatePinMonitor.registerPin(host, "a")
        CertificatePinMonitor.registerPin(host, "b")
        CertificatePinMonitor.registerPin("other.example.com", "c")
        val warnings = CertificatePinMonitor.checkPinHealth()
        assertEquals(listOf("other.example.com"), warnings.map { it.hostname })
    }

    @Test
    fun `registering the same pin twice replaces it rather than counting as a backup`() {
        CertificatePinMonitor.registerPin(host, "a", addedDate = daysAgo(400))
        CertificatePinMonitor.registerPin(host, "a")
        assertEquals(1, CertificatePinMonitor.getPinsForHost(host).size)
        assertEquals(listOf(WarningSeverity.HIGH), CertificatePinMonitor.checkPinHealth().map { it.severity })
    }

    @Test
    fun `removing a rotated-out pin keeps the host's other pins`() {
        CertificatePinMonitor.registerPin(host, "a")
        CertificatePinMonitor.registerPin(host, "b")
        CertificatePinMonitor.registerPin("other.example.com", "a")
        CertificatePinMonitor.removePin(host, "a")
        assertEquals(listOf("b"), CertificatePinMonitor.getPinsForHost(host).map { it.pin })
        assertEquals(listOf("a"), CertificatePinMonitor.getPinsForHost("other.example.com").map { it.pin })
    }
}
