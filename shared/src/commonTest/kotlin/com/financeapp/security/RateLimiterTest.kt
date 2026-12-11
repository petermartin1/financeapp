package com.financeapp.security

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
class RateLimiterTest {

    private class FakeClock(var now: Instant = Instant.fromEpochMilliseconds(1_700_000_000_000)) : Clock {
        override fun now(): Instant = now
        fun advance(d: Duration) { now += d }
    }

    private val clock = FakeClock()
    private val key = "bank_connection_1"

    private fun limiter(
        maxDelay: Duration = 60.seconds,
        maxAttempts: Int = 5
    ) = RateLimiter(
        baseDelay = 1.seconds,
        maxDelay = maxDelay,
        maxAttempts = maxAttempts,
        lockoutDuration = 15.minutes,
        resetAfter = 60.minutes,
        clock = clock
    )

    /** Virtual milliseconds that checkAndWait spent waiting. */
    private suspend fun TestScope.waitedMs(limiter: RateLimiter): Long {
        val before = currentTime
        limiter.checkAndWait(key)
        return currentTime - before
    }

    private suspend fun RateLimiter.fail(times: Int) = repeat(times) { recordFailure(key) }

    @Test
    fun `a key with no failures is not delayed`() = runTest {
        assertEquals(0, waitedMs(limiter()))
    }

    @Test
    fun `one failure backs off by the base delay plus at most 20 percent jitter`() = runTest {
        val limiter = limiter().apply { fail(1) }
        val waited = waitedMs(limiter)
        assertTrue(waited in 1_000..1_200, "waited ${waited}ms")
    }

    @Test
    fun `three failures back off exponentially to four times the base`() = runTest {
        val limiter = limiter().apply { fail(3) }
        val waited = waitedMs(limiter)
        assertTrue(waited in 4_000..4_800, "waited ${waited}ms")
    }

    @Test
    fun `the backoff is capped at the maximum delay`() = runTest {
        val limiter = limiter(maxDelay = 5.seconds, maxAttempts = 100).apply { fail(10) }
        val waited = waitedMs(limiter)
        assertTrue(waited in 5_000..6_000, "2^9 s must be capped at 5 s (+jitter), waited ${waited}ms")
    }

    @Test
    fun `one failure short of the limit does not lock out`() = runTest {
        val limiter = limiter().apply { fail(4) }
        assertFalse(limiter.isLockedOut(key))
    }

    @Test
    fun `reaching the attempt limit locks the key out and says for how long`() = runTest {
        val limiter = limiter().apply { fail(5) }
        assertTrue(limiter.isLockedOut(key))
        val error = assertFailsWith<RateLimitException> { limiter.checkAndWait(key) }
        assertEquals("Too many failed attempts. Locked out for 900 more seconds.", error.message)
    }

    @Test
    fun `the lockout ends exactly when its duration has passed and the count starts over`() = runTest {
        val limiter = limiter().apply { fail(5) }
        clock.advance(15.minutes - 1.milliseconds)
        assertTrue(limiter.isLockedOut(key))
        assertFailsWith<RateLimitException> { limiter.checkAndWait(key) }

        clock.advance(1.milliseconds)
        assertFalse(limiter.isLockedOut(key))
        assertEquals(0, waitedMs(limiter), "an expired lockout must not leave a backoff behind")
        assertEquals(0, limiter.getFailureCount(key))
    }

    @Test
    fun `a success clears the failure count and any lockout`() = runTest {
        val limiter = limiter().apply { fail(5) }
        limiter.recordSuccess(key)
        assertFalse(limiter.isLockedOut(key))
        assertEquals(0, limiter.getFailureCount(key))
        assertEquals(0, waitedMs(limiter))
    }

    @Test
    fun `failures on one key do not slow down another`() = runTest {
        val limiter = limiter().apply { fail(5) }
        assertFalse(limiter.isLockedOut("bank_connection_2"))
        assertEquals(0, limiter.getFailureCount("bank_connection_2"))
        limiter.checkAndWait("bank_connection_2")
        assertEquals(0, currentTime)
    }

    @Test
    fun `failures are forgotten after an hour without attempts`() = runTest {
        val limiter = limiter()
        limiter.checkAndWait(key)          // records the attempt time
        limiter.fail(2)
        clock.advance(60.minutes + 1.milliseconds)
        assertEquals(0, waitedMs(limiter))
        assertEquals(0, limiter.getFailureCount(key))
    }

    @Test
    fun `failures within the idle window are remembered`() = runTest {
        val limiter = limiter()
        limiter.checkAndWait(key)
        limiter.fail(2)
        clock.advance(60.minutes)          // not strictly more than resetAfter
        val waited = waitedMs(limiter)
        assertTrue(waited in 2_000..2_400, "waited ${waited}ms")
        assertEquals(2, limiter.getFailureCount(key))
    }

    @Test
    fun `reset forgets one key and resetAll forgets every key`() = runTest {
        val limiter = limiter()
        limiter.fail(5)
        repeat(5) { limiter.recordFailure("other") }

        limiter.reset(key)
        assertFalse(limiter.isLockedOut(key))
        assertTrue(limiter.isLockedOut("other"))

        limiter.resetAll()
        assertFalse(limiter.isLockedOut("other"))
        assertEquals(0, limiter.getFailureCount("other"))
    }
}
