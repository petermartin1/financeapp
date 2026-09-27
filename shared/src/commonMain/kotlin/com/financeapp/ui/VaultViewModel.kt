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
            _gate.value = when {
                keyVault.status() == KeyVault.Status.Unlocked -> VaultGate.Unlocked
                migration.needsMigration() -> VaultGate.Migrate
                keyVault.status() == KeyVault.Status.NoVault -> VaultGate.Setup
                else -> VaultGate.Locked
            }
        }
    }

    fun checkStrength(password: CharArray): PasswordStrength.Result = PasswordStrength.evaluate(password)

    fun setUp(password: CharArray) {
        scope.launch {
            val result = keyVault.setUp(password)
            _recoveryToShow.value = result.recoveryKey
            noteActivity()
            _gate.value = VaultGate.Unlocked
        }
    }

    fun migrate(password: CharArray) {
        scope.launch {
            val result = migration.migrate(password)
            _recoveryToShow.value = result.recoveryKey
            noteActivity()
            _gate.value = VaultGate.Unlocked
        }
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
            if (keyVault.resetPasswordWithRecovery(code, newPassword)) {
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
