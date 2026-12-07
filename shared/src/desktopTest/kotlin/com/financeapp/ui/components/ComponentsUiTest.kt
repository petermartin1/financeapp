package com.financeapp.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextLayoutResult
import com.financeapp.domain.model.AccountType
import com.financeapp.ui.theme.FinanceAppTheme
import com.financeapp.ui.theme.ThemeMode
import org.junit.Rule
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Text color of a Text node, read from its laid-out style. */
internal fun SemanticsNodeInteraction.textColor(): Color {
    val results = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
    return results.first().layoutInput.style.color
}

class CurrencyTextUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val lightPrimary = Color(0xFF1976D2)
    private val lightError = Color(0xFFD32F2F)

    @Test
    fun `a negative amount renders with a leading minus and the error color`() {
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { CurrencyText(amountCents = -123_456) } }
        assertEquals(lightError, compose.onNodeWithText("-$1,234.56").textColor())
    }

    @Test
    fun `a positive amount uses the primary color and a plus sign only when asked`() {
        compose.setContent {
            FinanceAppTheme(ThemeMode.LIGHT) {
                Column {
                    CurrencyTextLarge(amountCents = 5_00, showSign = true)
                    CurrencyTextSmall(amountCents = 7_00)
                }
            }
        }
        assertEquals(lightPrimary, compose.onNodeWithText("+$5.00").textColor())
        compose.onNodeWithText("$7.00").assertIsDisplayed()
    }

    @Test
    fun `an explicit color overrides the sign coloring`() {
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { CurrencyTextMedium(amountCents = -1, color = Color.Magenta) } }
        assertEquals(Color.Magenta, compose.onNodeWithText("-$0.01").textColor())
    }

    @Test
    fun `balance text uses the account currency symbol`() {
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { BalanceText(amountCents = 2_500_00, currencyCode = "EUR") } }
        compose.onNodeWithText("€2,500.00").assertIsDisplayed()
    }

    @Test
    fun `transaction amounts show their sign by default`() {
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { TransactionAmountText(amountCents = 42_00) } }
        compose.onNodeWithText("+$42.00").assertIsDisplayed()
    }

    @Test
    fun `percentage text is signed and colored by direction`() {
        compose.setContent {
            FinanceAppTheme(ThemeMode.LIGHT) {
                Column {
                    PercentageText(percentage = 4.25, decimals = 2)
                    PercentageText(percentage = -1.0)
                }
            }
        }
        assertEquals(lightPrimary, compose.onNodeWithText("+4.25%").textColor())
        assertEquals(lightError, compose.onNodeWithText("-1.0%").textColor())
    }
}

class AmountFieldUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `typing a valid amount reaches the caller`() {
        var value by mutableStateOf("")
        compose.setContent { MaterialTheme { AmountField(value = value, onValueChange = { value = it }) } }
        compose.onNodeWithText("Amount").performTextInput("12.34")
        assertEquals("12.34", value)
    }

    @Test
    fun `a third decimal digit is refused`() {
        var value by mutableStateOf("12.34")
        compose.setContent { MaterialTheme { AmountField(value = value, onValueChange = { value = it }) } }
        compose.onNodeWithText("12.34").performTextReplacement("12.345")
        assertEquals("12.34", value)
    }

    @Test
    fun `a minus sign is refused unless negatives are allowed`() {
        var plain by mutableStateOf("")
        var signed by mutableStateOf("")
        compose.setContent {
            MaterialTheme {
                Column {
                    AmountField(value = plain, onValueChange = { plain = it }, label = "Plain")
                    AmountField(value = signed, onValueChange = { signed = it }, label = "Signed", allowNegative = true)
                }
            }
        }
        compose.onNodeWithText("Plain").performTextInput("-5")
        compose.onNodeWithText("Signed").performTextInput("-5")
        assertEquals("", plain)
        assertEquals("-5", signed)
    }

    @Test
    fun `letters and thousands separators are refused`() {
        var value by mutableStateOf("")
        compose.setContent { MaterialTheme { AmountField(value = value, onValueChange = { value = it }) } }
        compose.onNodeWithText("Amount").performTextInput("1,000")
        compose.onNodeWithText("Amount").performTextInput("abc")
        assertEquals("", value)
    }

    @Test
    fun `an error message is shown under the field`() {
        compose.setContent { MaterialTheme { AmountField(value = "", onValueChange = {}, isError = true, errorMessage = "Enter an amount") } }
        compose.onNodeWithText("Enter an amount").assertIsDisplayed()
    }

    @Test
    fun `the cents field reports the typed amount in cents`() {
        var cents: Long? = -1
        compose.setContent { MaterialTheme { AmountFieldCents(amountCents = null, onAmountChange = { cents = it }) } }
        compose.onNodeWithText("Amount").performTextInput("19.99")
        assertEquals(1_999L, cents)
    }

    @Test
    fun `clearing the cents field reports no amount`() {
        var cents: Long? = -1
        compose.setContent { MaterialTheme { AmountFieldCents(amountCents = 5_00, onAmountChange = { cents = it }) } }
        compose.onNodeWithText("5.00").performTextClearance()
        assertNull(cents)
    }

    @Ignore("BUG NEW: AmountFieldCents resets its text to formatCentsToDecimal() whenever the parent feeds the new cents back, so after typing \"1\" the field holds \"1.00\" and a typed \".\" is refused")
    @Test
    fun `a stateful parent can type a decimal amount key by key into the cents field`() {
        var cents by mutableStateOf<Long?>(null)
        compose.setContent { MaterialTheme { AmountFieldCents(amountCents = cents, onAmountChange = { cents = it }) } }
        listOf("1", ".", "5").forEach { compose.onNodeWithText("Amount").performTextInput(it) }
        assertEquals(150L, cents)
    }

    @Test
    fun `percentage field accepts one hundred but nothing above it`() {
        var value by mutableStateOf("")
        compose.setContent { MaterialTheme { PercentageField(value = value, onValueChange = { value = it }) } }
        compose.onNodeWithText("Percentage").performTextReplacement("100.01")
        assertEquals("", value)
        compose.onNodeWithText("Percentage").performTextReplacement("100")
        assertEquals("100", value)
    }

    @Test
    fun `percentage field refuses negatives when they are not allowed`() {
        var value by mutableStateOf("")
        compose.setContent { MaterialTheme { PercentageField(value = value, onValueChange = { value = it }, allowNegative = false) } }
        compose.onNodeWithText("Percentage").performTextInput("-5")
        assertEquals("", value)
    }
}

class EmptyAndLoadingStatesUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the empty-state action button calls back`() {
        var clicks = 0
        compose.setContent { MaterialTheme { EmptyTransactionsState(onAddClick = { clicks++ }) } }
        compose.onNodeWithText("No transactions yet").assertIsDisplayed()
        compose.onNodeWithText("Add Transaction").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `an empty state without a handler shows no button`() {
        compose.setContent { MaterialTheme { EmptyState(icon = Icons.Default.Info, title = "Nothing", actionText = "Do it", onAction = null) } }
        compose.onNodeWithText("Nothing").assertIsDisplayed()
        compose.onNodeWithText("Do it").assertDoesNotExist()
    }

    @Test
    fun `search empty state quotes the query and offers to clear filters`() {
        var cleared = false
        compose.setContent { MaterialTheme { EmptySearchResultsState(searchQuery = "coffee", onClearFilter = { cleared = true }) } }
        compose.onNodeWithText("No results found for \"coffee\"").assertIsDisplayed()
        compose.onNodeWithText("Clear filters").performClick()
        assertEquals(true, cleared)
    }

    @Test
    fun `search empty state without a query or clear action`() {
        compose.setContent { MaterialTheme { EmptySearchResultsState() } }
        compose.onNodeWithText("No matching items found").assertIsDisplayed()
        compose.onNodeWithText("Clear filters").assertDoesNotExist()
    }

    @Test
    fun `each preset empty state offers its own add action`() {
        val clicked = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                val m = Modifier.height(240.dp)
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    EmptyAccountsState(onAddClick = { clicked += "account" }, modifier = m)
                    EmptyCategoriesState(onAddClick = { clicked += "category" }, modifier = m)
                    EmptyPayeesState(onAddClick = { clicked += "payee" }, modifier = m)
                    EmptyBudgetsState(onAddClick = { clicked += "budget" }, modifier = m)
                    EmptyTagsState(onAddClick = { clicked += "tag" }, modifier = m)
                    EmptyScheduledTransactionsState(onAddClick = { clicked += "scheduled" }, modifier = m)
                    EmptyConnectionsState(onAddClick = { clicked += "connection" }, modifier = m)
                    EmptyFilteredResultsState(onClearFilter = { clicked += "filter" }, modifier = m)
                    EmptyDataState(title = "Loading data", message = "Hang on", modifier = m)
                }
            }
        }
        listOf("Add Account", "Add Category", "Add Payee", "Add Budget", "Add Tag", "Add Scheduled Transaction", "Add Connection", "Clear filters")
            .forEach { compose.onNodeWithText(it).performScrollTo().performClick() }
        assertEquals(listOf("account", "category", "payee", "budget", "tag", "scheduled", "connection", "filter"), clicked)
        compose.onNodeWithText("Hang on").assertExists()
    }

    @Test
    fun `loading state shows the spinner first, then empty, then content`() {
        var loading by mutableStateOf(true)
        var data by mutableStateOf<String?>(null)
        compose.setContent {
            MaterialTheme {
                LoadingState(isLoading = loading, data = data, loadingContent = { Text("spinner") }, emptyContent = { Text("empty") }) { Text("value=$it") }
            }
        }
        compose.onNodeWithText("spinner").assertExists()
        loading = false
        compose.onNodeWithText("empty").assertExists()
        data = "42"
        compose.onNodeWithText("value=42").assertExists()
    }

    @Test
    fun `loading list state treats an empty list as empty`() {
        var items by mutableStateOf(emptyList<Int>())
        compose.setContent {
            MaterialTheme {
                LoadingListState(isLoading = false, items = items, emptyContent = { Text("none") }) { Text("count=${it.size}") }
            }
        }
        compose.onNodeWithText("none").assertExists()
        items = listOf(1, 2)
        compose.onNodeWithText("count=2").assertExists()
    }

    @Test
    fun `loading screens and overlays show their messages, and the overlay hides when done`() {
        var loading by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                Column {
                    LoadingScreen(message = "Opening vault")
                    LoadingWithMessage(message = "Syncing", size = LoadingSize.Small)
                    LoadingProgress(progress = 0.5f, message = "Importing 5 of 10")
                    LoadingProgressIndeterminate(message = "Analyzing")
                    LoadingIndicator(size = LoadingSize.Large)
                    LoadingOverlay(isLoading = loading, message = "Saving") { Text("form") }
                }
            }
        }
        listOf("Opening vault", "Syncing", "Importing 5 of 10", "Analyzing", "Saving", "form").forEach { compose.onNodeWithText(it).assertExists() }
        loading = false
        compose.onNodeWithText("Saving").assertDoesNotExist()
        compose.onNodeWithText("form").assertExists()
    }
}

class IconBadgeUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `account badges describe the account type for screen readers`() {
        compose.setContent {
            MaterialTheme {
                Column {
                    AccountTypeBadge(AccountType.CREDIT_CARD)
                    AccountTypeBadge(AccountType.SAVINGS, showLabel = false)
                }
            }
        }
        compose.onNodeWithContentDescription("Credit Card").assertExists()
        compose.onNodeWithText("CC").assertExists()
        compose.onNodeWithContentDescription("Savings").assertExists()
        compose.onNodeWithText("SAV").assertDoesNotExist()
    }

    @Test
    fun `category badges show the name only when labeled`() {
        compose.setContent {
            MaterialTheme {
                Column {
                    CategoryBadge("Groceries", showLabel = true)
                    CategoryBadge("Rent")
                    CompactIconBadge(Icons.Default.Info, contentDescription = "Info")
                    IconBadgeSquare(Icons.Default.Info, contentDescription = "Square")
                    IconBadgeWithLabel(Icons.Default.Info, label = "Labelled", contentDescription = "WithLabel")
                }
            }
        }
        compose.onNodeWithText("Groceries").assertExists()
        compose.onNodeWithText("Rent").assertDoesNotExist()
        compose.onNodeWithContentDescription("Rent").assertExists()
        listOf("Info", "Square", "WithLabel").forEach { compose.onNodeWithContentDescription(it).assertExists() }
        compose.onNodeWithText("Labelled").assertExists()
    }
}
