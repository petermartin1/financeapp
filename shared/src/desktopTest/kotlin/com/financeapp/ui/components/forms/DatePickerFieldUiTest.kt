package com.financeapp.ui.components.forms

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

class DatePickerFieldUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val picked = mutableListOf<LocalDate>()

    private fun show(date: LocalDate, minDate: LocalDate? = null, maxDate: LocalDate? = null, enabled: Boolean = true) =
        compose.setContent {
            MaterialTheme {
                DatePickerField(
                    selectedDate = date, onDateSelected = { picked += it }, label = "Due",
                    enabled = enabled, minDate = minDate, maxDate = maxDate
                )
            }
        }

    private fun open() = compose.onNodeWithContentDescription("Select date").performClick()
    private fun has(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theFieldShowsTheDateSpelledOut() {
        show(LocalDate(2024, 3, 5))

        compose.onNodeWithText("March 5, 2024").assertExists()
    }

    @Test
    fun pickingADayAndOkReportsThatDate() {
        show(LocalDate(2024, 3, 5))
        open()
        compose.onNodeWithText("March 2024").assertExists()

        compose.onNodeWithText("17").performClick()
        compose.onNodeWithText("OK").performClick()

        assertEquals(listOf(LocalDate(2024, 3, 17)), picked)
    }

    @Test
    fun cancelReportsNothing() {
        show(LocalDate(2024, 3, 5))
        open()
        compose.onNodeWithText("17").performClick()
        compose.onNodeWithText("Cancel").performClick()

        assertTrue(picked.isEmpty())
    }

    @Test
    fun nextFromDecemberGoesToJanuaryOfTheNextYear() {
        show(LocalDate(2024, 12, 31))
        open()
        compose.onNodeWithText(">").performClick()
        compose.onNodeWithText("January 2025").assertExists()

        compose.onNodeWithText("2").performClick()
        compose.onNodeWithText("OK").performClick()

        assertEquals(listOf(LocalDate(2025, 1, 2)), picked)
    }

    @Test
    fun previousFromJanuaryGoesToDecemberOfThePreviousYear() {
        show(LocalDate(2024, 1, 15))
        open()
        compose.onNodeWithText("<").performClick()

        compose.onNodeWithText("December 2023").assertExists()
        assertTrue(has("31"))
    }

    @Test
    fun februaryHas29DaysOnlyInLeapYears() {
        show(LocalDate(2024, 2, 1))
        open()
        assertTrue(has("29"))
        assertTrue(!has("30"))

        compose.onNodeWithText(">").performClick() // March 2024
        repeat(11) { compose.onNodeWithText(">").performClick() } // February 2025
        compose.onNodeWithText("February 2025").assertExists()
        assertTrue(!has("29"))
    }

    @Test
    fun centuryYearsAreLeapOnlyWhenDivisibleBy400() {
        show(LocalDate(2100, 2, 1))
        open()
        assertTrue(!has("29"))
        compose.onNodeWithText("Cancel").performClick()
    }

    @Test
    fun theYear2000FebruaryHas29Days() {
        show(LocalDate(2000, 2, 1))
        open()

        compose.onNodeWithText("29").performClick()
        compose.onNodeWithText("OK").performClick()

        assertEquals(listOf(LocalDate(2000, 2, 29)), picked)
    }

    @Test
    fun daysAfterTheMaximumCannotBePicked() {
        show(LocalDate(2024, 3, 5), maxDate = LocalDate(2024, 3, 10))
        open()

        compose.onNodeWithText("20").performClick()
        compose.onNodeWithText("10").performClick()
        compose.onNodeWithText("OK").performClick()

        assertEquals(listOf(LocalDate(2024, 3, 10)), picked)
    }

    @Test
    fun daysBeforeTheMinimumCannotBePicked() {
        show(LocalDate(2024, 3, 15), minDate = LocalDate(2024, 3, 10))
        open()

        compose.onNodeWithText("9").performClick()
        compose.onNodeWithText("OK").performClick()

        assertEquals(listOf(LocalDate(2024, 3, 15)), picked)
    }

    @Test
    fun aDisabledFieldDoesNotOpenThePicker() {
        show(LocalDate(2024, 3, 5), enabled = false)
        open()

        assertTrue(!has("OK"))
    }

    @Test
    fun quickButtonsPickTodayYesterdayAndAWeekAgo() {
        compose.setContent { MaterialTheme { QuickDateSelector(onDateSelected = { picked += it }) } }
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

        compose.onNodeWithText("Today").performClick()
        compose.onNodeWithText("Yesterday").performClick()
        compose.onNodeWithText("Last Week").performClick()

        assertEquals(listOf(today, today.minus(1, DateTimeUnit.DAY), today.minus(7, DateTimeUnit.DAY)), picked)
    }
}
