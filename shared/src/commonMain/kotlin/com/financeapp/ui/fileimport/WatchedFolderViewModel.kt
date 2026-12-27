package com.financeapp.ui.fileimport

import com.financeapp.data.fileimport.FileOutcome
import com.financeapp.data.fileimport.FileRecord
import com.financeapp.data.fileimport.SeenFile
import com.financeapp.data.fileimport.fileFingerprint
import com.financeapp.domain.repository.ImportedFileRepository
import com.financeapp.ui.supervisedViewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** How often the watched folder is looked at while the app is open and unlocked. */
const val WATCH_INTERVAL_MS = 10_000L

/** A file changed more recently than this may still be downloading, so it waits. */
private const val SETTLE_MS = 5_000L

/** A bank file in the watched folder waiting for Import or Ignore; [record] is set once part of it is in. */
data class WatchedFileOffer(val file: File, val fingerprint: String, val record: FileRecord? = null) {
    val name: String get() = file.name

    val message: String
        get() = when {
            record == null -> "New bank file: $name"
            record.refusedRows == 1 -> "$name: 1 row wasn't applied"
            record.refusedRows > 1 -> "$name: ${record.refusedRows} rows weren't applied"
            else -> "$name: ${record.sectionsDone.size} of ${record.sectionCount} accounts imported"
        }
}

data class WatchedFolderState(
    val folder: String? = null,
    val offers: List<WatchedFileOffer> = emptyList(),
    val error: String? = null,
    /** True while a newly chosen folder's files are being read. */
    val isChanging: Boolean = false
)

/**
 * Offers the bank files that appear in a folder the user chose (TODO 5.10). It only reads the
 * folder: importing goes through the usual preview, and no file is ever moved, renamed or deleted.
 */
class WatchedFolderViewModel(
    private val repository: ImportedFileRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    private val scope = supervisedViewModelScope()
    private val _uiState = MutableStateFlow(WatchedFolderState())
    val uiState: StateFlow<WatchedFolderState> = _uiState.asStateFlow()

    // One look at the folder at a time, so an older one can't overwrite a newer one's result.
    private val scanning = Mutex()

    private data class Version(val size: Long, val modified: Long)

    /** Fingerprints of files already read, so an unchanged file isn't read again. Used under [scanning]. */
    private var known = emptyMap<File, Pair<Version, String>>()

    /** Looks at the folder now, every [WATCH_INTERVAL_MS], and after each decision, until cancelled. */
    suspend fun watch() = coroutineScope {
        launch { repository.changes.collect { scan() } }
        while (true) {
            delay(WATCH_INTERVAL_MS)
            scan()
        }
    }

    suspend fun scan() = scanning.withLock {
        try {
            val folder = repository.folder()
            if (folder == null) {
                known = emptyMap()
                _uiState.value = WatchedFolderState(isChanging = _uiState.value.isChanging)
                return@withLock
            }
            val files = withContext(ioDispatcher) { readFolder(File(folder), settledBy = now() - SETTLE_MS) }
            if (files == null) {
                _uiState.value = _uiState.value.copy(folder = folder, offers = emptyList(), error = unreadable(folder))
                return@withLock
            }
            val records = repository.records()
            _uiState.value = _uiState.value.copy(
                folder = folder,
                error = null,
                offers = files.distinctBy { it.second }.mapNotNull { (file, fingerprint) ->
                    val record = records[fingerprint]
                    if (record == null || record.outcome == FileOutcome.PARTIAL) WatchedFileOffer(file, fingerprint, record) else null
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.value = _uiState.value.copy(offers = emptyList(), error = "Couldn't check the watched folder. The app will try again.")
        }
    }

    /** Watches [path]. The files already in it aren't offered; choosing the same folder again changes nothing. */
    fun chooseFolder(path: String) {
        if (_uiState.value.isChanging) return
        _uiState.value = _uiState.value.copy(isChanging = true, error = null)
        scope.launch {
            var failure: String? = null
            try {
                if (repository.folder() != path) {
                    val existing = scanning.withLock { withContext(ioDispatcher) { readFolder(File(path), settledBy = Long.MAX_VALUE) } }
                    if (existing == null) failure = unreadable(path)
                    else repository.setFolder(path, existing.map { (file, fingerprint) -> SeenFile(fingerprint, file.name) })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = "Couldn't save the watched folder. Try again."
            }
            scan()
            _uiState.value = _uiState.value.copy(isChanging = false, error = failure ?: _uiState.value.error)
        }
    }

    fun turnOff() {
        scope.launch {
            repository.clearFolder()
            scan()
        }
    }

    /** Stops offering this file, and any copy with the same contents. */
    fun ignore(offer: WatchedFileOffer) {
        scope.launch {
            repository.ignore(offer.fingerprint, offer.name)
            scan()
        }
    }

    /**
     * The bank files directly in [folder] last changed by [settledBy], oldest first, with their
     * fingerprints; null when the folder can't be read. A file that can't be read is left for next time.
     */
    private fun readFolder(folder: File, settledBy: Long): List<Pair<File, String>>? {
        val listed = folder.listFiles() ?: return null
        val candidates = listed
            .filter { importFormatForFileName(it.name) != null && !it.name.startsWith(".") && it.isFile }
            .map { it to Version(it.length(), it.lastModified()) }
            .filter { (_, version) -> version.size in 1..MAX_IMPORT_FILE_BYTES && version.modified <= settledBy }
            .sortedWith(compareBy({ it.second.modified }, { it.first.name }))
        val read = LinkedHashMap<File, Pair<Version, String>>()
        for ((file, version) in candidates) {
            val fingerprint = known[file]?.takeIf { it.first == version }?.second
                ?: runCatching { fileFingerprint(readImportFile(file)) }.getOrNull()
                ?: continue
            read[file] = version to fingerprint
        }
        known = read
        return read.map { (file, seen) -> file to seen.second }
    }

    private fun unreadable(path: String) = "Can't read $path. Check that it still exists and that the app may open it."
}
