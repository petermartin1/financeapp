package com.financeapp.ui.fileimport

import com.financeapp.data.repository.ImportedFileRepositoryImpl
import com.financeapp.test.createTestDatabase
import com.financeapp.test.resetTestMain
import com.financeapp.test.setTestMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchedFolderViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var repo: ImportedFileRepositoryImpl
    private lateinit var vm: WatchedFolderViewModel
    private lateinit var folder: File
    private val now = 1_800_000_000_000L

    @BeforeTest
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        folder = kotlin.io.path.createTempDirectory("watched").toFile()
        repo = ImportedFileRepositoryImpl(createTestDatabase(), dispatcher)
        vm = WatchedFolderViewModel(repo, dispatcher, now = { now })
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetTestMain()
        folder.deleteRecursively()
    }

    private fun put(name: String, content: String = name, ageMs: Long = 60_000) =
        File(folder, name).apply { writeText(content); setLastModified(now - ageMs) }

    private fun TestScope.turnOn() { vm.chooseFolder(folder.path); advanceUntilIdle() }
    private suspend fun offered(): List<String> { vm.scan(); return vm.uiState.value.offers.map { it.name } }

    @Test
    fun `nothing is offered until a folder is chosen`() = runTest(dispatcher) {
        put("a.csv")
        assertEquals(emptyList(), offered())
        assertNull(vm.uiState.value.folder)
    }

    @Test
    fun `only files that arrive after the folder is chosen are offered`() = runTest(dispatcher) {
        put("old.csv")
        turnOn()
        assertEquals(emptyList(), offered())

        put("new.ofx", ageMs = 40_000); put("newer.QFX", ageMs = 30_000); put("x.qif", ageMs = 20_000); put("y.csv", ageMs = 10_000)
        put("photo.jpg"); put(".hidden.csv"); put("empty.csv", content = "")
        File(folder, "dir.csv").mkdir()

        assertEquals(listOf("new.ofx", "newer.QFX", "x.qif", "y.csv"), offered())
    }

    @Test
    fun `a file still being written waits until it is finished`() = runTest(dispatcher) {
        turnOn()
        val file = put("a.csv", "half", ageMs = 1_000)
        assertEquals(emptyList(), offered())

        file.writeText("whole"); file.setLastModified(now - 10_000)

        assertEquals(listOf("a.csv"), offered())
    }

    @Test
    fun `an ignored file isn't offered again under another name, but new contents under its name are`() = runTest(dispatcher) {
        turnOn()
        val file = put("a.csv", "one")
        offered()
        vm.ignore(vm.uiState.value.offers.single())
        advanceUntilIdle()
        assertEquals(emptyList(), offered())

        put("a (1).csv", "one")
        assertEquals(emptyList(), offered())
        file.writeText("two"); file.setLastModified(now - 20_000)
        assertEquals(listOf("a.csv"), offered())
        assertTrue(file.exists())
    }

    @Test
    fun `two copies of one file are offered once`() = runTest(dispatcher) {
        turnOn()
        put("a.csv", "same", ageMs = 50_000); put("a (1).csv", "same", ageMs = 40_000)
        assertEquals(listOf("a.csv"), offered())
    }

    @Test
    fun `a file with refused rows or accounts left over is still offered and says why`() = runTest(dispatcher) {
        turnOn()
        put("a.ofx", "a", ageMs = 50_000); put("b.ofx", "b", ageMs = 40_000)
        offered()
        val (a, b) = vm.uiState.value.offers.map { it.fingerprint }
        repo.recordImport(a, "a.ofx", null, 1, section = 0, sections = 1, refusedRows = 2)
        repo.recordImport(b, "b.ofx", null, 1, section = 0, sections = 3, refusedRows = 0)

        assertEquals(listOf("a.ofx", "b.ofx"), offered())
        assertEquals(
            listOf("a.ofx: 2 rows weren't applied", "b.ofx: 1 of 3 accounts imported"),
            vm.uiState.value.offers.map { it.message }
        )
    }

    @Test
    fun `a folder that can't be read is reported and picked up when it is back`() = runTest(dispatcher) {
        turnOn()
        put("a.csv")
        val away = File(folder.path + "-away")
        assertTrue(folder.renameTo(away))
        assertEquals(emptyList(), offered())
        assertEquals("Can't read ${folder.path}. Check that it still exists and that the app may open it.", vm.uiState.value.error)

        assertTrue(away.renameTo(folder))
        assertEquals(listOf("a.csv"), offered())
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `a folder that can't be read isn't chosen`() = runTest(dispatcher) {
        vm.chooseFolder(folder.path + "/missing")
        advanceUntilIdle()
        assertNull(repo.folder())
        assertNotNull(vm.uiState.value.error)
    }

    @Test
    fun `choosing the same folder again keeps its undecided files`() = runTest(dispatcher) {
        turnOn()
        put("a.csv")
        turnOn()
        assertEquals(listOf("a.csv"), offered())
    }

    @Test
    fun `turning it off removes the offers`() = runTest(dispatcher) {
        turnOn()
        put("a.csv")
        offered()
        vm.turnOff()
        advanceUntilIdle()
        assertEquals(WatchedFolderState(), vm.uiState.value)
        assertNull(repo.folder())
    }

    @Test
    fun `while watching, new files and decisions show up by themselves`() = runTest(dispatcher) {
        turnOn()
        val watching = launch { vm.watch() }
        runCurrent()
        put("a.csv")
        advanceTimeBy(WATCH_INTERVAL_MS + 1)
        runCurrent()
        assertEquals(listOf("a.csv"), vm.uiState.value.offers.map { it.name })

        repo.ignore(vm.uiState.value.offers.single().fingerprint, "a.csv")
        runCurrent()

        assertEquals(emptyList(), vm.uiState.value.offers)
        watching.cancel()
    }
}
