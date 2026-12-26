package com.financeapp.ui.fileimport

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import com.financeapp.domain.model.MatchType
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.PayeeMatch
import com.financeapp.domain.model.Tag
import com.financeapp.domain.model.UnresolvedPayee
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PayeeMappingDialogUiTest {

    @get:Rule
    val compose = createComposeRule()

    private data class Mapped(val payeeId: Long, val categoryId: Long?, val tagIds: List<Long>, val remember: Boolean)
    private data class Created(val name: String, val categoryId: Long?, val tagIds: List<Long>, val remember: Boolean)

    private val mapped = mutableListOf<Mapped>()
    private val createdPayees = mutableListOf<Created>()
    private val events = mutableListOf<String>()

    private val groceries = Category(id = 10, name = "Groceries", type = CategoryType.EXPENSE)
    private val dining = Category(id = 11, name = "Dining Out", type = CategoryType.EXPENSE)
    private val kroger = Payee(id = 5, name = "Kroger", defaultCategoryId = 10)
    private val krogerFuel = Payee(id = 6, name = "Kroger Fuel")

    private fun unresolved(name: String, count: Int = 1, matches: List<PayeeMatch> = emptyList(),
                           similarInImport: List<String> = emptyList(), sic: String? = null) =
        UnresolvedPayee(name, count, matches, similarInImport = similarInImport, sic = sic)

    private fun show(
        payees: List<UnresolvedPayee>,
        index: Int = 0,
        tags: List<Tag> = emptyList(),
        similarRecent: List<Payee> = emptyList(),
        recent: List<Payee> = emptyList(),
        suggestions: Map<String, CategorySuggestion> = emptyMap()
    ) {
        compose.setContent {
            MaterialTheme {
                PayeeMappingDialog(
                    unresolvedPayees = payees,
                    currentIndex = index,
                    allPayees = listOf(kroger, krogerFuel),
                    allCategories = listOf(groceries, dining),
                    allTags = tags,
                    similarRecentlyCreated = similarRecent,
                    recentlyCreatedPayees = recent,
                    categorySuggestions = suggestions,
                    onMapToExisting = { id, cat, tagIds, rem -> mapped += Mapped(id, cat, tagIds, rem) },
                    onCreateNew = { name, cat, tagIds, rem -> createdPayees += Created(name, cat, tagIds, rem) },
                    onNext = { events += "next" },
                    onPrevious = { events += "previous" },
                    onSkip = { events += "skip" },
                    onSkipAll = { events += "skipAll" },
                    onDismiss = { events += "dismiss" }
                )
            }
        }
    }

    /** Scrolls the dialog's list until a node with [text] is composed, then returns it. */
    private fun scrollTo(text: String): SemanticsNodeInteraction {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        return compose.onNodeWithText(text)
    }

    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
    private fun mapToExistingRadio() = compose.onAllNodes(radio)[0]
    private fun createNewRadio() = compose.onAllNodes(radio)[1]

    @Test
    fun `the header shows progress and the payee's name, row count and SIC code`() {
        show(listOf(unresolved("CHIPOTLE 0042", count = 3, sic = "5812"), unresolved("B")), index = 0)

        compose.onNodeWithText("Review 1 of 2").assertIsDisplayed()
        compose.onAllNodesWithText("CHIPOTLE 0042").onFirst().assertIsDisplayed()
        compose.onNodeWithText("3 transactions").assertIsDisplayed()
        compose.onNodeWithText("OFX type code (SIC): 5812").assertIsDisplayed()
    }

    @Test
    fun `a single row is counted in the singular`() {
        show(listOf(unresolved("ONE OFF")))
        compose.onNodeWithText("1 transaction").assertIsDisplayed()
    }

    @Test
    fun `with no matches the default is a new payee named as imported, remembered`() {
        show(listOf(unresolved("CORNER DELI")))

        compose.onNodeWithText("Import").performClick()

        assertEquals(listOf(Created("CORNER DELI", null, emptyList(), true)), createdPayees)
        assertEquals(emptyList(), mapped)
        assertEquals(listOf("next"), events)
    }

    @Test
    fun `the user can rename the new payee before saving`() {
        show(listOf(unresolved("SQ *BLUE BOTTLE")))

        val field = compose.onNode(hasText("Payee Name") and hasSetTextAction())
        field.assert(hasText("SQ *BLUE BOTTLE")) // prefilled with the imported name
        field.performTextClearance()
        field.performTextInput("Blue Bottle")
        compose.onNodeWithText("Import").performClick()

        assertEquals("Blue Bottle", createdPayees.single().name)
    }

    @Test
    fun `a blank new payee name must be filled in, or the name skipped, to move on`() {
        show(listOf(unresolved("X")))
        compose.onNode(hasText("Payee Name")).performTextClearance()

        compose.onNodeWithText("Import").assertIsNotEnabled().performClick()
        assertEquals(emptyList(), events)

        compose.onNodeWithText("Skip").performClick()
        assertEquals(listOf("skip"), events)
    }

    @Test
    fun `with matches the best match is preselected and saved on next`() {
        val matches = listOf(PayeeMatch(kroger, 0.92, MatchType.FUZZY), PayeeMatch(krogerFuel, 0.80, MatchType.FUZZY))
        show(listOf(unresolved("KROGER #555", matches = matches), unresolved("OTHER")))

        compose.onNodeWithText("2 found").assertIsDisplayed()
        compose.onNodeWithText("92% match").assertIsDisplayed()
        compose.onNodeWithText("Next").performClick()

        assertEquals(listOf(Mapped(5, null, emptyList(), true)), mapped)
        assertEquals(listOf("next"), events)
    }

    @Test
    fun `choosing another suggested payee saves that one`() {
        val matches = listOf(PayeeMatch(kroger, 0.92, MatchType.FUZZY), PayeeMatch(krogerFuel, 0.80, MatchType.FUZZY))
        show(listOf(unresolved("KROGER FUEL 9", matches = matches)))

        scrollTo("80% match")
        compose.onNodeWithText("Kroger Fuel").performClick()
        compose.onNodeWithText("Import").performClick()

        assertEquals(6L, mapped.single().payeeId)
    }

    @Test
    fun `switching to create new saves a new payee instead of the match`() {
        show(listOf(unresolved("KROGER #555", matches = listOf(PayeeMatch(kroger, 0.9, MatchType.FUZZY)))))

        createNewRadio().performClick()
        compose.onNodeWithText("Import").performClick()

        assertEquals(emptyList(), mapped)
        assertEquals("KROGER #555", createdPayees.single().name)
    }

    @Test
    fun `map-to-existing needs a payee picked to move on`() {
        show(listOf(unresolved("MYSTERY")))

        mapToExistingRadio().performClick()
        scrollTo("Choose an existing payee:").assertIsDisplayed()
        compose.onNodeWithText("Import").assertIsNotEnabled().performClick()
        assertEquals(emptyList(), events)

        scrollTo("Search all payees").performTextInput("Kroger F")
        compose.onNodeWithText("Import").assertIsNotEnabled()
        compose.onNodeWithText("Kroger Fuel").performClick()
        compose.onNodeWithText("Import").performClick()

        assertEquals(6L, mapped.single().payeeId)
        assertEquals(listOf("next"), events)
    }

    @Test
    fun `a predicted category is preselected, explained, and saved`() {
        show(
            listOf(unresolved("STARBUCKS 0042", count = 4)),
            suggestions = mapOf("STARBUCKS 0042" to CategorySuggestion(11, autoApply = false, reason = "looks like Dining Out"))
        )

        scrollTo("Suggested: looks like Dining Out").assertIsDisplayed()
        scrollTo("Category will be applied to all 4 transactions").assertIsDisplayed()
        compose.onNodeWithText("Import").performClick()

        assertEquals(11L, createdPayees.single().categoryId)
    }

    @Test
    fun `selected tags and an unticked remember box are passed on`() {
        show(listOf(unresolved("DELTA AIR")), tags = listOf(Tag(id = 1, name = "Travel", color = null), Tag(id = 2, name = "Work", color = null)))

        scrollTo("Work").performClick()
        scrollTo("Travel").performClick()
        scrollTo("Remember this mapping for future imports")
        compose.onNode(isToggleable() and hasAnySibling(hasText("Remember this mapping for future imports"))).performClick()
        compose.onNodeWithText("Import").performClick()

        val saved = createdPayees.single()
        assertEquals(setOf(1L, 2L), saved.tagIds.toSet())
        assertEquals(false, saved.remember)
    }

    @Test
    fun `tapping a selected tag again deselects it`() {
        show(listOf(unresolved("DELTA AIR")), tags = listOf(Tag(id = 1, name = "Travel", color = null)))

        scrollTo("Travel").performClick()
        scrollTo("Travel").performClick()
        compose.onNodeWithText("Import").performClick()

        assertEquals(emptyList(), createdPayees.single().tagIds)
    }

    @Test
    fun `with no tags the dialog says so`() {
        show(listOf(unresolved("X")))
        scrollTo("No tags available").assertIsDisplayed()
    }

    @Test
    fun `a payee created earlier in this import can be chosen and is saved by its temporary id`() {
        val recent = Payee(id = -1, name = "Walmart Supercenter", defaultCategoryId = 10)
        show(listOf(unresolved("A"), unresolved("WALMART SUPERCENTER 2")), index = 1, similarRecent = listOf(recent), recent = listOf(recent))

        compose.onNodeWithText("Recently created in this import:").assertIsDisplayed()
        compose.onNodeWithText("Recently created").assertIsDisplayed()
        compose.onNodeWithText("Import").performClick()

        assertEquals(-1L, mapped.single().payeeId)
    }

    @Test
    fun `similar names earlier in the file are listed`() {
        show(listOf(unresolved("WALMART 2", similarInImport = listOf("WALMART 1"))))
        compose.onNodeWithText("Similar names in this file").assertIsDisplayed()
        compose.onNodeWithText("• WALMART 1").assertIsDisplayed()
    }

    @Test
    fun `previous is disabled on the first name`() {
        show(listOf(unresolved("A"), unresolved("B")), index = 0)
        compose.onNodeWithText("Previous").assertIsNotEnabled()
    }

    @Test
    fun `previous, skip, skip all and cancel report their actions`() {
        show(listOf(unresolved("A"), unresolved("B")), index = 1)

        compose.onNodeWithText("Previous").performClick()
        compose.onNodeWithText("Skip").performClick()
        compose.onNodeWithText("Skip All").performClick()
        compose.onNodeWithContentDescription("Cancel").performClick()

        assertEquals(listOf("previous", "skip", "skipAll", "dismiss"), events)
        assertTrue(mapped.isEmpty() && createdPayees.isEmpty())
    }

    @Test
    fun `going back to a name shows the choice already made for it`() {
        var index by mutableIntStateOf(0)
        compose.setContent {
            MaterialTheme {
                PayeeMappingDialog(
                    unresolvedPayees = listOf(unresolved("SQ *BLUE BOTTLE"), unresolved("B")),
                    currentIndex = index,
                    allPayees = emptyList(), allCategories = emptyList(), allTags = emptyList(),
                    similarRecentlyCreated = emptyList(),
                    onMapToExisting = { _, _, _, _ -> }, onCreateNew = { _, _, _, _ -> },
                    onNext = { index++ }, onPrevious = { index-- },
                    onSkip = {}, onSkipAll = {}, onDismiss = {}
                )
            }
        }
        val field = compose.onNode(hasText("Payee Name"))
        field.performTextClearance()
        field.performTextInput("Blue Bottle")
        compose.onNodeWithText("Next").performClick()
        compose.onNodeWithText("Previous").performClick()

        compose.onNode(hasText("Blue Bottle")).assertIsDisplayed()
    }

    @Test
    fun `every tag can be chosen, however many there are`() {
        val tags = (1L..30L).map { Tag(id = it, name = "Long tag name $it", color = null) } + Tag(id = 99, name = "Vacation", color = null)
        show(listOf(unresolved("DELTA AIR")), tags = tags)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Remember this mapping for future imports"))
        compose.onNodeWithText("Vacation").assertIsDisplayed().performClick()
        compose.onNodeWithText("Import").performClick()

        assertEquals(listOf(99L), createdPayees.single().tagIds)
    }
}
