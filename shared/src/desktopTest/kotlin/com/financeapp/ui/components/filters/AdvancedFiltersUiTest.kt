package com.financeapp.ui.components.filters

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

class AdvancedFiltersUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun has(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theAmountRangeDefaultsToZeroToTenThousandDollars() {
        compose.setContent { MaterialTheme { AmountRangeFilter(null, null, onRangeChange = { _, _ -> }) } }

        compose.onNodeWithText("$0.00").assertExists()
        compose.onNodeWithText("$10000.00").assertExists()
    }

    @Test
    fun theAmountRangeShowsTheChosenBoundsWithZeroPaddedCents() {
        compose.setContent { MaterialTheme { AmountRangeFilter(1_205, 56_780, onRangeChange = { _, _ -> }) } }

        compose.onNodeWithText("$12.05").assertExists()
        compose.onNodeWithText("$567.80").assertExists()
    }

    @Ignore("BUG NEW: AmountRangeFilter's formatter drops the minus sign, so a -$500.00 bound reads $500.00")
    @Test
    fun aNegativeBoundKeepsItsMinusSign() {
        compose.setContent { MaterialTheme { AmountRangeFilter(null, null, absoluteMin = -50_000, onRangeChange = { _, _ -> }) } }

        compose.onNodeWithText("-$500.00").assertExists()
    }

    @Test
    fun theDateRangeShowsPlaceholdersOrTheChosenDates() {
        compose.setContent {
            MaterialTheme { DateRangeFilter(LocalDate(2024, 2, 29), null, onDateRangeChange = { _, _ -> }) }
        }

        compose.onNodeWithText("2024-02-29").assertExists()
        compose.onNodeWithText("End").assertExists()
    }

    @Test
    fun presetsEndTodayAndStartTheStatedNumberOfDaysBack() {
        val ranges = mutableListOf<Pair<LocalDate?, LocalDate?>>()
        compose.setContent { MaterialTheme { DateRangeFilter(null, null, onDateRangeChange = { s, e -> ranges += s to e }) } }
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

        compose.onNodeWithText("Today").performClick()
        compose.onNodeWithText("Last 7 days").performClick()
        compose.onNodeWithText("Last 30 days").performClick()

        assertEquals(
            listOf<Pair<LocalDate?, LocalDate?>>(
                today to today,
                today.minus(7, DateTimeUnit.DAY) to today,
                today.minus(30, DateTimeUnit.DAY) to today
            ),
            ranges
        )
    }

    @Test
    fun quickFilterChipsCallTheirOwnHandler() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                QuickFilterChips(listOf(
                    FilterChipData("Uncleared", selected = false) { clicks += "uncleared" },
                    FilterChipData("Large", selected = true) { clicks += "large" }
                ))
            }
        }

        compose.onNodeWithText("Large").performClick()
        compose.onNodeWithText("Uncleared").performClick()

        assertEquals(listOf("large", "uncleared"), clicks)
    }

    @Test
    fun withNoPresetsItSaysSoAndSaveCurrentStillWorks() {
        var saves = 0
        compose.setContent { MaterialTheme { SavedFilterPresets(emptyList(), {}, {}, onPresetSave = { saves++ }) } }

        compose.onNodeWithText("No saved filters").assertExists()
        compose.onNodeWithText("Save Current").performClick()

        assertEquals(1, saves)
    }

    @Test
    fun selectingOrDeletingAPresetReportsThatPreset() {
        val rent = FilterPreset(1, "Rent", "Category: Rent", emptyMap())
        val big = FilterPreset(2, "Big spends", "Over $500", emptyMap())
        val selected = mutableListOf<FilterPreset>()
        val deleted = mutableListOf<FilterPreset>()
        compose.setContent {
            MaterialTheme { SavedFilterPresets(listOf(rent, big), { selected += it }, { deleted += it }, {}) }
        }
        assertTrue(has("Over $500"))

        compose.onNodeWithText("Big spends").performClick()
        compose.onAllNodesWithContentDescription("Delete preset")[0].performClick()

        assertEquals(listOf(big), selected)
        assertEquals(listOf(rent), deleted)
    }
}
