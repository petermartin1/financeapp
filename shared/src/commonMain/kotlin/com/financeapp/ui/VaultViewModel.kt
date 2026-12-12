package com.financeapp.ui

import com.financeapp.domain.repository.AppLockRepository
import com.financeapp.security.SecurityAuditLogger
import com.financeapp.security.vault.KeyVault
import com.financeapp.security.vault.LegacyKeyMigration
import com.financeapp.security.vault.PasswordStrength
import com.financeapp.security.vault.RecoveryKey
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class VaultGate { Loading, Setup, Migrate, Locked, Unlocked }

class VaultViewModel(
    private val keyVault: KeyVault,
    private val migration: LegacyKeyMigration,
    private val appLock: AppLockRepository,
    private val idleTimeoutMs: Long = 10 * 60_000L,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    private val scope = supervisedViewModelScope()

    private val _gate = MutableStateFlow(VaultGate.Loading)
    val gate: StateFlow<VaultGate> = _gate.asStateFlow()

    private val _recoveryToShow = MutableStateFlow<RecoveryKey?>(null)
    val recoveryToShow: StateFlow<RecoveryKey?> = _recoveryToShow.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    @Volatile private var lastActivityMs: Long = now()

    // Number of in-progress foreground operations (e.g. an import's interactive payee review).
    // While > 0 the idle auto-lock is suspended: such flows run in their own dialog windows and
    // generate no main-window pointer activity, so the idle timer would otherwise fire and lock
    // the vault out from under the user mid-task (bouncing them to the unlock screen).
    private var activeOperations = 0

    fun noteActivity() { lastActivityMs = now() }

    /** Marks the start of a foreground operation that must not be interrupted by idle auto-lock. */
    fun beginBusy() {
        activeOperations++
        noteActivity()
    }

    /** Marks the end of a [beginBusy] operation, restarting the idle countdown from now. */
    fun endBusy() {
        if (activeOperations > 0) activeOperations--
        noteActivity()
    }

    init {
        refresh()
    }

    /**
     * Locks the vault if it has been idle past the timeout. Driven by a composition-scoped
     * ticker in the UI (see App.kt's UnlockedApp) rather than a coroutine in this view model's
     * own scope — a never-cancelled `while(true)` ticker here would pin the Main dispatcher and
     * keep test JVMs alive forever.
     */
    fun checkAutoLock() {
        if (activeOperations > 0) return
        val nowMs = now()
        if (_gate.value == VaultGate.Unlocked &&
            AutoLockPolicy.shouldLock(lastActivityMs, nowMs, idleTimeoutMs)) {
            SecurityAuditLogger.logSessionAutoLocked(nowMs - lastActivityMs)
            lock()
        }
    }

    private fun refresh() {
        scope.launch {
            try {
                _gate.value = decideGate()
            } catch (e: GateException) {
                // Stay on Loading; App shows the error there instead of a spinner (TODO 0.46).
                _error.value = e.message
            }
        }
    }

    private class GateException(message: String) : Exception(message)

    private suspend fun decideGate(): VaultGate {
        val status = try {
            keyVault.status()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw GateException(
                "Couldn't read your vault file (vault.json): ${e.message}. " +
                    "Restore it from a backup to open your data."
            )
        }
        if (status == KeyVault.Status.Unlocked) return VaultGate.Unlocked
        if (status != KeyVault.Status.NoVault) return VaultGate.Locked

        // No vault yet. Setup mints a new key, so it must never run over an existing database
        // whose key we failed to read or couldn't find (TODO 0.45).
        val hasLegacyKey = try {
            migration.hasLegacyKey()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw GateException(
                "Couldn't read the existing database key from the system key store (${e.message}). " +
                    "Setup is blocked so your existing data isn't overwritten. " +
                    "Allow access to the key store and restart the app."
            )
        }
        if (hasLegacyKey) return VaultGate.Migrate
        if (migration.databaseExists()) {
            throw GateException(
                "Found an existing database (finance.mv.db) but no key to open it. " +
                    "Setup is blocked so your data isn't overwritten. Restore vault.json from a " +
                    "backup, or move finance.mv.db aside to start fresh."
            )
        }
        return VaultGate.Setup
    }

    fun checkStrength(password: CharArray): PasswordStrength.Result = PasswordStrength.evaluate(password)

    fun setUp(password: CharArray) {
        scope.launch {
            val result = reportingFailure("Couldn't create your vault") { keyVault.setUp(password) }
                ?: return@launch
            _recoveryToShow.value = result.recoveryKey
            _error.value = null
            noteActivity()
            _gate.value = VaultGate.Unlocked
        }
    }

    fun migrate(password: CharArray) {
        scope.launch {
            val result = reportingFailure("Couldn't secure your data") { migration.migrate(password) }
                ?: return@launch
            _recoveryToShow.value = result.recoveryKey
            _error.value = null
            noteActivity()
            _gate.value = VaultGate.Unlocked
        }
    }

    /**
     * Runs a pre-unlock vault action, showing any failure in [error]. The app-wide error bus is
     * only collected after unlock, so without this a failed setup, migration or recovery reset
     * would leave the user on the same screen with no explanation (TODO 0.46).
     */
    private suspend fun <T> reportingFailure(what: String, action: suspend () -> T): T? =
        try {
            action()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            com.financeapp.ui.error.CrashLog.record(what, e)
            _error.value = "$what: ${e.message ?: e::class.simpleName}. Please try again."
            null
        }

    fun unlock(password: CharArray) {
        scope.launch { attemptUnlock(password) }
    }

    suspend fun attemptUnlock(password: CharArray): Boolean {
        if (appLock.getLockoutState().isLockedOut(now())) {
            _error.value = "Too many attempts. Try again later."
            return false
        }
        return if (keyVault.unlock(password) != null) {
            appLock.resetFailedAttempts()
            _error.value = null
            noteActivity()
            _gate.value = VaultGate.Unlocked
            true
        } else {
            val st = appLock.recordFailedAttempt()
            _error.value = if (st.lockedUntilEpochMs != null) {
                "Incorrect password. Too many attempts — try again later."
            } else {
                "Incorrect password."
            }
            false
        }
    }

    fun unlockWithRecovery(code: String, newPassword: CharArray) {
        scope.launch {
            val reset = reportingFailure("Couldn't reset your password") {
                keyVault.resetPasswordWithRecovery(code, newPassword)
            } ?: return@launch
            if (reset) {
                // Same as a password unlock: clear the failed-attempt counter and start a fresh idle
                // period, or the stale activity timestamp re-locks the vault on the next tick (M14).
                appLock.resetFailedAttempts()
                _error.value = null
                noteActivity()
                _gate.value = VaultGate.Unlocked
            } else {
                _error.value = "That recovery key was not recognized."
            }
        }
    }

    fun dismissRecovery() { _recoveryToShow.value = null }

    fun lock() {
        keyVault.lock()
        _gate.value = VaultGate.Locked
    }
}
