package com.financeapp.data.repository

import com.financeapp.test.MapPreferencesStore
import kotlinx.coroutines.test.runTest
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.*

/** Stored-hash handling of [AppLockRepositoryImpl]: legacy upgrade and damaged values. */
class AppLockRepositoryHashTest {

    private val store = MapPreferencesStore()
    private val repo = AppLockRepositoryImpl(store) { 0L }
    private val hashKey = "app_lock_pin_hash"

    private fun sha256Hex(s: String) =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `a lock is set up only once a pin has been saved`() = runTest {
        assertFalse(repo.isLockSetUp())
        repo.setPin("2468")
        assertTrue(repo.isLockSetUp())
    }

    @Test
    fun `a saved pin is stored salted, never as the pin itself`() = runTest {
        repo.setPin("2468")
        val stored = store.values.getValue(hashKey)
        assertTrue(stored.startsWith("v2:PBKDF2WithHmacSHA256:100000:"), stored)
        assertFalse(stored.contains("2468"))
        assertNotEquals(sha256Hex("2468"), stored)
    }

    @Test
    fun `the same pin saved twice gets a different salt`() = runTest {
        repo.setPin("2468")
        val first = store.values.getValue(hashKey)
        repo.setPin("2468")
        assertNotEquals(first, store.values.getValue(hashKey))
        assertTrue(repo.verifyPin("2468"))
    }

    @Test
    fun `a legacy unsalted hash still unlocks and is upgraded to a salted hash`() = runTest {
        store.values[hashKey] = sha256Hex("1357")
        assertTrue(repo.verifyPin("1357"))
        val upgraded = store.values.getValue(hashKey)
        assertTrue(upgraded.startsWith("v2:"), "legacy hash must be replaced, got $upgraded")
        assertTrue(repo.verifyPin("1357"), "the upgraded hash must still accept the pin")
    }

    @Test
    fun `a wrong pin against a legacy hash fails and leaves the hash alone`() = runTest {
        store.values[hashKey] = sha256Hex("1357")
        assertFalse(repo.verifyPin("0000"))
        assertEquals(sha256Hex("1357"), store.values[hashKey])
        assertEquals(1, repo.getLockoutState().failedAttempts)
    }

    @Test
    fun `damaged stored hashes never unlock and never throw`() = runTest {
        val salt = Base64.getEncoder().encodeToString(ByteArray(16))
        val hash = Base64.getEncoder().encodeToString(ByteArray(32))
        val damaged = listOf(
            "v2:PBKDF2WithHmacSHA256:0:$salt:$hash",          // zero iterations
            "v2:PBKDF2WithHmacSHA256:abc:$salt:$hash",        // non-numeric iterations
            "v2: :100000:$salt:$hash",                         // blank algorithm
            "v2:PBKDF2WithHmacSHA256:100000:!!!:$hash",        // bad base64
            "v2:NoSuchAlgorithm:100000:$salt:$hash",          // unknown algorithm
            "v1:PBKDF2WithHmacSHA256:100000:$salt:$hash",     // unknown version
            ""
        )
        for (value in damaged) {
            store.values[hashKey] = value
            assertFalse(repo.verifyPin(""), "stored '$value' must not unlock")
            assertFalse(repo.verifyPin("1234"), "stored '$value' must not unlock")
            repo.resetFailedAttempts()
        }
    }

    @Test
    fun `with no pin saved nothing unlocks`() = runTest {
        assertFalse(repo.verifyPin("1234"))
    }

    @Test
    fun `a failure below the threshold records no lockout time`() = runTest {
        val state = repo.recordFailedAttempt()
        assertEquals(1, state.failedAttempts)
        assertNull(state.lockedUntilEpochMs)
        assertNull(store.values["app_lock_locked_until"])
    }

    @Test
    fun `the lockout doubles per extra failure and stops at fifteen minutes`() = runTest {
        repeat(4) { repo.recordFailedAttempt() }
        assertEquals(30_000L, repo.recordFailedAttempt().lockedUntilEpochMs)     // 5th: 30 s
        assertEquals(60_000L, repo.recordFailedAttempt().lockedUntilEpochMs)     // 6th: 60 s
        repeat(4) { repo.recordFailedAttempt() }                                  // 10th: 960 s > cap
        assertEquals(900_000L, repo.getLockoutState().lockedUntilEpochMs)
    }
}
