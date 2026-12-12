package com.financeapp.ui.tags

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.financeapp.data.repository.*
import com.financeapp.test.TestDataFactory
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

@OptIn(ExperimentalCoroutinesApi::class)
class TagsScreenUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var database: Database
    private lateinit var tags: TagRepositoryImpl
    private lateinit var vm: TagsViewModel

    @Before
    fun setup() {
        Dispatchers.setTestMain(dispatcher)
        database = createTestDatabase()
        tags = TagRepositoryImpl(database, dispatcher)
        vm = TagsViewModel(tags)
    }

    @After
    fun teardown() {
        vm.cleanup()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }

    private fun show() = compose.setContent { MaterialTheme { TagsScreen(viewModel = vm, onBack = {}) } }
    private fun saved() = runBlocking { tags.getAllTags().first() }

    @Test
    fun `an empty list offers to add a tag`() {
        show()

        compose.onNodeWithText("No tags yet").assertExists()
        compose.onNodeWithText("Add Tag").performClick()
        compose.onNodeWithText("Tag Name").assertExists()
    }

    @Test
    fun `a new tag is saved with the default blue colour`() {
        show()
        compose.onNodeWithContentDescription("Add Tag").performClick()

        compose.onNodeWithText("Tag Name").performTextInput("Vacation")
        compose.onNodeWithText("Add").performClick()
        compose.waitForIdle()

        val tag = saved().single()
        assertEquals("Vacation", tag.name)
        assertEquals("#2196F3", tag.color)
        compose.onNodeWithText("Vacation").assertExists()
    }

    @Test
    fun `the add button stays disabled for a blank name`() {
        show()
        compose.onNodeWithContentDescription("Add Tag").performClick()

        compose.onNodeWithText("Add").assertIsNotEnabled()
        compose.onNodeWithText("Tag Name").performTextInput("  ")
        compose.onNodeWithText("Add").assertIsNotEnabled()
    }

    @Test
    fun `editing a tag renames it and keeps its colour`() {
        runBlocking { tags.insertTag(TestDataFactory.createTestTag(name = "Work", color = "#4CAF50")) }
        show()

        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Edit Tag").assertExists()
        compose.onNodeWithText("Tag Name").performTextReplacement("Business")
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()

        val tag = saved().single()
        assertEquals("Business", tag.name)
        assertEquals("#4CAF50", tag.color)
    }

    @Test
    fun `cancelling an edit leaves the tag unchanged`() {
        runBlocking { tags.insertTag(TestDataFactory.createTestTag(name = "Work", color = "#4CAF50")) }
        show()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Tag Name").performTextInput("X")

        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()

        assertEquals("Work", saved().single().name)
    }

    @Test
    fun `delete from the menu removes the tag`() {
        runBlocking {
            tags.insertTag(TestDataFactory.createTestTag(name = "Keep"))
            tags.insertTag(TestDataFactory.createTestTag(name = "Drop"))
        }
        show()

        // Tags are sorted by name: Drop, Keep.
        compose.onAllNodesWithContentDescription("More")[0].performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Drop", "Keep"), saved().map { it.name }.sorted(), "nothing is deleted before confirming")
        compose.onNodeWithText("Delete \"Drop\"?").assertExists()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()

        assertEquals(listOf("Keep"), saved().map { it.name })
        compose.onNodeWithText("Drop").assertDoesNotExist()
    }
}
