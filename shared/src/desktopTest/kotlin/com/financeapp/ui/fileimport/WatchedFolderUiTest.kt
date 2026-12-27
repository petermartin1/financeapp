package com.financeapp.ui.fileimport

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.financeapp.data.fileimport.FileOutcome
import com.financeapp.data.fileimport.FileRecord
import com.financeapp.ui.settings.WatchedFolderSection
import org.junit.Rule
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class WatchedFolderUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val imported = mutableListOf<String>()
    private val ignored = mutableListOf<String>()
    private var chosen = 0
    private var turnedOff = 0

    private fun notice(vararg offers: WatchedFileOffer) = compose.setContent {
        MaterialTheme { WatchedFilesNotice(offers.toList(), { imported += it.name }, { ignored += it.name }) }
    }

    private fun section(state: WatchedFolderState) = compose.setContent {
        MaterialTheme { WatchedFolderSection(state, { chosen++ }, { turnedOff++ }) }
    }

    @Test
    fun `the notice names the first file and offers to import or ignore it`() {
        notice(WatchedFileOffer(File("/b/a.csv"), "1"), WatchedFileOffer(File("/b/b.csv"), "2"), WatchedFileOffer(File("/b/c.csv"), "3"))

        compose.onNodeWithText("New bank file: a.csv").assertIsDisplayed()
        compose.onNodeWithText("2 more files are waiting").assertIsDisplayed()
        compose.onNodeWithText("Import").performClick()
        compose.onNodeWithText("Ignore").performClick()

        assertEquals(listOf("a.csv"), imported)
        assertEquals(listOf("a.csv"), ignored)
    }

    @Test
    fun `a partly imported file says what is left`() {
        notice(WatchedFileOffer(File("/b/a.ofx"), "1", FileRecord(FileOutcome.PARTIAL, emptySet(), 1, refusedRows = 1)))
        compose.onNodeWithText("a.ofx: 1 row wasn't applied").assertIsDisplayed()
    }

    @Test
    fun `no files, no notice`() {
        notice()
        compose.onNodeWithText("Import").assertDoesNotExist()
    }

    @Test
    fun `settings turn the folder on`() {
        section(WatchedFolderState())
        compose.onNodeWithText("Turn off").assertDoesNotExist()
        compose.onNodeWithText("Choose folder").performClick()
        assertEquals(1, chosen)
    }

    @Test
    fun `settings show the folder and its problem, and turn it off`() {
        section(WatchedFolderState(folder = "/bank", error = "Can't read /bank."))
        compose.onNodeWithText("/bank", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Can't read /bank.").assertIsDisplayed()
        compose.onNodeWithText("Turn off").performClick()
        assertEquals(1, turnedOff)
    }

    @Test
    fun `the folder can't be changed while one is being read`() {
        section(WatchedFolderState(isChanging = true))
        compose.onNodeWithText("Choose folder").assertIsNotEnabled()
    }
}
