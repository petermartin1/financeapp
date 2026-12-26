package com.financeapp.ui

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AppLockRepositoryImpl
import com.financeapp.data.repository.PreferencesStore
import com.financeapp.security.EventType
import com.financeapp.security.SecurityAuditLogger
import com.financeapp.security.vault.*
import com.financeapp.ui.error.CrashLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.*

/** The unlock gate: which screen shows, and what each vault action does to it. */
@OptIn(ExperimentalCoroutinesApi::class)
class VaultViewModelTest {

    private class MapPrefs : PreferencesStore {
        val m = mutableMapOf<String, String>()
        override suspend fun getString(key: String) = m[key]
        override suspend fun putString(key: String, value: String) { m[key] = value }
        override suspend fun remove(key: String) { m.remove(key) }
    }

    private val cheap = Argon2Params(1024, 1, 1)
    private val password = "correct horse battery staple"
    private val store = InMemoryVaultStore()
    private val crashLog = mutableListOf<String>()
    private var t = 0L
    private val lock = AppLockRepositoryImpl(MapPrefs()) { t }

    @BeforeTest fun setUp() {
        Dispatchers.setTestMain(UnconfinedTestDispatcher())
        CrashLog.sink = { crashLog += it }
        SecurityAuditLogger.clear()
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetTestMain()
        CrashLog.sink = {}
        SecurityAuditLogger.clear()
    }

    private fun vm(
        keyVault: KeyVault = KeyVault(store, cheap),
        legacyKey: String? = null,
        onMigrated: () -> Unit = {},
        idleTimeoutMs: Long = 10 * 60_000L
    ) = VaultViewModel(
        keyVault,
        LegacyKeyMigration(keyVault, legacyKeyProvider = { legacyKey }, onMigrated = onMigrated),
        lock,
        idleTimeoutMs = idleTimeoutMs,
        workDispatcher = Dispatchers.Unconfined,
        now = { t }
    )

    private suspend fun existingVault() = KeyVault(store, cheap).setUp(password.toCharArray())

    private fun vmWith(
        legacyKeyProvider: () -> String?,
        databaseExists: () -> Boolean = { false }
    ): VaultViewModel {
        val keyVault = KeyVault(store, cheap)
        return VaultViewModel(
            keyVault,
            LegacyKeyMigration(keyVault, legacyKeyProvider, onMigrated = {}, databaseExists = databaseExists),
            lock,
            workDispatcher = Dispatchers.Unconfined,
            now = { t }
        )
    }

    // --- TODO 0.45: never offer Setup over a database whose key we just failed to find ---

    @Test
    fun `a keystore lookup that fails is reported and Setup is not offered`() = runTest {
        val vm = vmWith(legacyKeyProvider = { throw IllegalStateException("Keychain access denied") })
        assertNotEquals(VaultGate.Setup, vm.gate.value)
        assertNotEquals(VaultGate.Migrate, vm.gate.value)
        assertTrue(vm.error.value!!.contains("Setup is blocked"), vm.error.value)
        assertNull(store.read(), "no vault may be written")
    }

    @Test
    fun `an existing database with no vault and no old key is reported instead of offering Setup`() {
        val vm = vmWith(legacyKeyProvider = { null }, databaseExists = { true })
        assertNotEquals(VaultGate.Setup, vm.gate.value)
        assertTrue(vm.error.value!!.contains("Setup is blocked"), vm.error.value)
    }

    @Test
    fun `an existing database with its old key still migrates`() {
        assertEquals(VaultGate.Migrate, vmWith(legacyKeyProvider = { "legacyKey==" }, databaseExists = { true }).gate.value)
    }

    @Test
    fun `a first launch with no database still offers Setup`() {
        val vm = vmWith(legacyKeyProvider = { null }, databaseExists = { false })
        assertEquals(VaultGate.Setup, vm.gate.value)
        assertNull(vm.error.value)
    }

    // --- which screen the gate opens on ---

    @Test
    fun `a first launch with no vault and no old key asks to create a master password`() {
        assertEquals(VaultGate.Setup, vm().gate.value)
    }

    @Test
    fun `an install with an old keystore key and no vault asks to migrate`() {
        assertEquals(VaultGate.Migrate, vm(legacyKey = "legacyKey==").gate.value)
    }

    @Test
    fun `an existing vault opens on the unlock screen`() = runTest {
        existingVault()
        assertEquals(VaultGate.Locked, vm(legacyKey = "legacyKey==").gate.value,
            "a vault that already exists must never be migrated over")
    }

    @Test
    fun `an already-unlocked vault skips the unlock screen`() = runTest {
        val kv = KeyVault(store, cheap)
        kv.setUp(password.toCharArray())
        assertEquals(VaultGate.Unlocked, vm(keyVault = kv).gate.value)
    }

    // --- setup and migration ---

    @Test
    fun `creating a vault unlocks it and shows a recovery key that really unlocks it`() = runTest {
        val kv = KeyVault(store, cheap)
        val vm = vm(keyVault = kv)
        vm.setUp(password.toCharArray())

        assertEquals(VaultGate.Unlocked, vm.gate.value)
        val shown = assertNotNull(vm.recoveryToShow.value)
        assertEquals(kv.currentDek(), KeyVault(store, cheap).unlockWithRecovery(shown.display))

        vm.dismissRecovery()
        assertNull(vm.recoveryToShow.value)
    }

    @Test
    fun `migrating keeps the old database key and then deletes it from the keystore`() = runTest {
        var deleted = 0
        val kv = KeyVault(store, cheap)
        val vm = vm(keyVault = kv, legacyKey = "legacyKey==", onMigrated = { deleted++ })

        vm.migrate(password.toCharArray())

        assertEquals(VaultGate.Unlocked, vm.gate.value)
        assertEquals("legacyKey==", kv.currentDek(), "the existing database only opens with its old key")
        assertEquals(1, deleted)
        assertNotNull(vm.recoveryToShow.value)
        assertEquals("legacyKey==", KeyVault(store, cheap).unlock(password.toCharArray()))
    }

    // --- unlocking ---

    @Test
    fun `a wrong password says so and stays locked`() = runTest {
        existingVault()
        val vm = vm()
        assertFalse(vm.attemptUnlock("wrong wrong wrong".toCharArray()))
        assertEquals(VaultGate.Locked, vm.gate.value)
        assertEquals("Incorrect password.", vm.error.value)
        assertEquals(1, lock.getLockoutState().failedAttempts)
    }

    @Test
    fun `the fifth wrong password warns that the user is now locked out`() = runTest {
        existingVault()
        val vm = vm()
        repeat(4) { vm.attemptUnlock("wrong wrong wrong".toCharArray()) }
        assertEquals("Incorrect password.", vm.error.value)
        vm.attemptUnlock("wrong wrong wrong".toCharArray())
        assertEquals("Incorrect password. Too many attempts — try again later.", vm.error.value)
    }

    @Test
    fun `while locked out even the right password is refused without counting another failure`() = runTest {
        existingVault()
        val vm = vm()
        repeat(5) { vm.attemptUnlock("wrong wrong wrong".toCharArray()) }

        assertFalse(vm.attemptUnlock(password.toCharArray()))
        assertEquals(VaultGate.Locked, vm.gate.value)
        assertEquals("Too many attempts. Try again later.", vm.error.value)
        assertEquals(5, lock.getLockoutState().failedAttempts)
    }

    @Test
    fun `the right password works again once the 30 second lockout has passed`() = runTest {
        existingVault()
        val vm = vm()
        repeat(5) { vm.attemptUnlock("wrong wrong wrong".toCharArray()) }

        t = 29_999
        assertFalse(vm.attemptUnlock(password.toCharArray()))
        t = 30_000
        assertTrue(vm.attemptUnlock(password.toCharArray()))
        assertEquals(VaultGate.Unlocked, vm.gate.value)
        assertNull(vm.error.value, "a successful unlock clears the old error")
    }

    @Test
    fun `unlock from the screen runs the same check`() = runTest {
        existingVault()
        val vm = vm()
        vm.unlock(password.toCharArray())
        // The lockout check runs on Dispatchers.IO, so wait in real time, not virtual time.
        kotlinx.coroutines.withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(10_000) { vm.gate.first { it == VaultGate.Unlocked } }
        }
    }

    @Test
    fun `an unrecognised recovery key is reported and the vault stays locked`() = runTest {
        existingVault()
        val vm = vm()
        vm.unlockWithRecovery(RecoveryKey.generate().display, "a brand new passphrase here".toCharArray())
        assertEquals("That recovery key was not recognized.", vm.error.value)
        assertEquals(VaultGate.Locked, vm.gate.value)
        assertNotNull(KeyVault(store, cheap).unlock(password.toCharArray()), "the password must be unchanged")
    }

    // --- locking ---

    @Test
    fun `locking forgets the database key and returns to the unlock screen`() = runTest {
        val kv = KeyVault(store, cheap)
        kv.setUp(password.toCharArray())
        val vm = vm(keyVault = kv)
        vm.lock()
        assertEquals(VaultGate.Locked, vm.gate.value)
        assertNull(kv.currentDek())
    }

    @Test
    fun `activity restarts the idle countdown`() = runTest {
        existingVault()
        val vm = vm(idleTimeoutMs = 1_000)
        assertTrue(vm.attemptUnlock(password.toCharArray()))   // t = 0
        t = 900; vm.noteActivity()
        t = 1_500; vm.checkAutoLock()
        assertEquals(VaultGate.Unlocked, vm.gate.value)
        t = 1_900; vm.checkAutoLock()
        assertEquals(VaultGate.Locked, vm.gate.value)
    }

    @Test
    fun `an extra endBusy cannot cancel out a later beginBusy`() = runTest {
        existingVault()
        val vm = vm(idleTimeoutMs = 1_000)
        assertTrue(vm.attemptUnlock(password.toCharArray()))
        vm.endBusy()      // unmatched
        vm.beginBusy()    // a real operation starts
        t = 60_000
        vm.checkAutoLock()
        assertEquals(VaultGate.Unlocked, vm.gate.value)
    }

    @Test
    fun `the idle check does nothing while the vault is already locked`() = runTest {
        existingVault()
        val vm = vm(idleTimeoutMs = 1_000)
        t = 60_000
        vm.checkAutoLock()
        assertEquals(VaultGate.Locked, vm.gate.value)
        assertTrue(SecurityAuditLogger.getRecentEvents().none { it.type == EventType.SESSION_AUTO_LOCKED })
    }

    @Test
    fun `password strength is checked with the vault policy`() {
        val vm = vm()
        assertFalse(vm.checkStrength("short".toCharArray()).acceptable)
        assertTrue(vm.checkStrength(password.toCharArray()).acceptable)
    }

    @Test
    fun `a damaged vault file is reported instead of spinning forever`() = runTest {
        existingVault()
        store.write(store.read()!!.copy(version = 999))
        val vm = vm()
        assertTrue(vm.gate.value != VaultGate.Loading || vm.error.value != null,
            "the user must see why the app can't open")
        assertNotNull(vm.error.value)
    }

    // --- TODO 0.46: failures in Setup / Migrate / recovery must reach the screen ---

    private class FailingWriteStore(private val inner: VaultStore = InMemoryVaultStore()) : VaultStore by inner {
        var failWrites = true
        override suspend fun write(vault: VaultFile) {
            if (failWrites) throw java.io.IOException("disk full") else inner.write(vault)
        }
    }

    @Test
    fun `a setup whose vault can't be saved shows why and stays on setup`() = runTest {
        val failing = FailingWriteStore()
        val vm = vm(keyVault = KeyVault(failing, cheap))
        assertEquals(VaultGate.Setup, vm.gate.value)
        vm.setUp(password.toCharArray())
        assertEquals(VaultGate.Setup, vm.gate.value)
        assertTrue(vm.error.value!!.contains("disk is full"), vm.error.value)
        assertFalse(vm.error.value!!.contains(".."), vm.error.value)
        assertEquals(1, Regex("try again").findAll(vm.error.value!!).count(), vm.error.value)
        assertNull(vm.recoveryToShow.value)
    }

    @Test
    fun `a migration whose vault can't be saved shows why and stays on migrate`() = runTest {
        var deleted = 0
        val vm = vm(keyVault = KeyVault(FailingWriteStore(), cheap), legacyKey = "legacyKey==", onMigrated = { deleted++ })
        assertEquals(VaultGate.Migrate, vm.gate.value)
        vm.migrate(password.toCharArray())
        assertEquals(VaultGate.Migrate, vm.gate.value)
        assertTrue(vm.error.value!!.contains("disk is full"), vm.error.value)
        assertFalse(vm.error.value!!.contains(".."), vm.error.value)
        assertEquals(1, Regex("try again").findAll(vm.error.value!!).count(), vm.error.value)
        assertEquals(0, deleted, "the old key must be kept when migration fails")
    }

    @Test
    fun `a recovery reset whose vault can't be saved shows why and stays locked`() = runTest {
        val failing = FailingWriteStore()
        failing.failWrites = false
        val shown = KeyVault(failing, cheap).setUp(password.toCharArray()).recoveryKey!!
        failing.failWrites = true
        val vm = vm(keyVault = KeyVault(failing, cheap))
        vm.unlockWithRecovery(shown.display, "a brand new passphrase here".toCharArray())
        assertEquals(VaultGate.Locked, vm.gate.value)
        assertTrue(vm.error.value!!.contains("disk is full"), vm.error.value)
        assertFalse(vm.error.value!!.contains(".."), vm.error.value)
        assertEquals(1, Regex("try again").findAll(vm.error.value!!).count(), vm.error.value)
    }

    @Test
    fun `a successful setup after a failed one clears the error`() = runTest {
        val failing = FailingWriteStore()
        val vm = vm(keyVault = KeyVault(failing, cheap))
        vm.setUp(password.toCharArray())
        assertNotNull(vm.error.value)
        failing.failWrites = false
        vm.setUp(password.toCharArray())
        assertEquals(VaultGate.Unlocked, vm.gate.value)
        assertNull(vm.error.value)
    }

    // --- TODO 0.52: key derivation off the UI thread, and no double submit ---

    private class RecordingStore(private val gate: java.util.concurrent.CountDownLatch? = null) : VaultStore {
        private val inner = InMemoryVaultStore()
        val writeThreads = java.util.Collections.synchronizedList(mutableListOf<String>())
        override suspend fun read() = inner.read()
        override suspend fun write(vault: VaultFile) {
            gate?.await(10, java.util.concurrent.TimeUnit.SECONDS)
            writeThreads += Thread.currentThread().name
            inner.write(vault)
        }
        override suspend fun deleteVault() = inner.deleteVault()
    }

    private fun workerVm(store: VaultStore, worker: kotlinx.coroutines.CoroutineDispatcher): VaultViewModel {
        val kv = KeyVault(store, cheap)
        return VaultViewModel(
            kv, LegacyKeyMigration(kv, legacyKeyProvider = { null }, onMigrated = {}), lock,
            workDispatcher = worker, now = { t }
        )
    }

    private fun awaitGate(vm: VaultViewModel, gate: VaultGate) {
        val deadline = System.currentTimeMillis() + 10_000
        while (vm.gate.value != gate && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(gate, vm.gate.value)
    }

    @Test
    fun `creating a vault derives the key off the UI thread`() {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "vault-worker") }
        val worker = executor.asCoroutineDispatcher()
        try {
            val store = RecordingStore()
            val vm = workerVm(store, worker)
            awaitGate(vm, VaultGate.Setup)
            vm.setUp(password.toCharArray())
            awaitGate(vm, VaultGate.Unlocked)
            assertEquals(1, store.writeThreads.size)
            assertTrue(store.writeThreads.single().startsWith("vault-worker"), store.writeThreads.single())
        } finally {
            worker.close()
        }
    }

    @Test
    fun `pressing Create twice sets up the vault only once`() {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "vault-worker") }
        val worker = executor.asCoroutineDispatcher()
        try {
            val release = java.util.concurrent.CountDownLatch(1)
            val store = RecordingStore(release)
            val vm = workerVm(store, worker)
            awaitGate(vm, VaultGate.Setup)
            vm.setUp(password.toCharArray())
            vm.setUp(password.toCharArray())
            release.countDown()
            awaitGate(vm, VaultGate.Unlocked)
            Thread.sleep(100)   // give a second (wrong) setup time to land
            assertEquals(1, store.writeThreads.size, "a second vault would replace the shown recovery key")
            val shown = assertNotNull(vm.recoveryToShow.value)
            assertNotNull(runBlocking { KeyVault(store, cheap).unlockWithRecovery(shown.display) })
        } finally {
            worker.close()
        }
    }

    @Test
    fun `an unlock that fails for another reason says so and isn't counted as a wrong password`() = runTest {
        existingVault()
        val good = store.read()!!
        var broken = false
        val failing = object : VaultStore {
            override suspend fun read(): VaultFile? = if (broken) throw java.io.IOException("read error") else good
            override suspend fun write(vault: VaultFile) = Unit
            override suspend fun deleteVault() = Unit
        }
        val vm = vm(KeyVault(failing, cheap))
        broken = true
        repeat(10) { assertFalse(vm.attemptUnlock(password.toCharArray())) }
        assertTrue(vm.error.value!!.startsWith("Couldn't unlock"), vm.error.value)

        broken = false
        assertTrue(vm.attemptUnlock(password.toCharArray()), "failures that aren't the user's must not lock them out")
    }
}
