package com.financeapp.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.ShoppingCart
import com.financeapp.domain.model.AccountType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CategoryAndAccountIconsTest {

    @Test
    fun `category icons match exactly, then ignoring case, then by partial name`() {
        assertSame(Icons.Default.ShoppingCart, CategoryIcons.getIcon("Groceries"))
        assertSame(Icons.Default.Home, CategoryIcons.getIcon("RENT"))
        assertSame(Icons.Default.Phone, CategoryIcons.getIcon("Phone Bill"))
    }

    @Test
    fun `unknown or missing categories get the default icon`() {
        assertSame(Icons.Default.AccountCircle, CategoryIcons.getIcon("Xyzzy"))
        assertSame(Icons.Default.AccountCircle, CategoryIcons.getIcon(null))
    }

    @Test
    fun `only exact names, ignoring case, count as a custom icon`() {
        assertTrue(CategoryIcons.hasCustomIcon("rent"))
        assertFalse(CategoryIcons.hasCustomIcon("Phone Bill"))
        assertFalse(CategoryIcons.hasCustomIcon(null))
    }

    @Test
    fun `category names are listed alphabetically`() {
        val names = CategoryIcons.getAllCategoryNames()
        assertEquals("ATM Fee", names.first())
        assertEquals("Yoga", names.last())
    }

    @Test
    fun `each account type has its own label and badge text`() {
        val expected = mapOf(
            AccountType.CHECKING to ("Checking" to "CHK"),
            AccountType.SAVINGS to ("Savings" to "SAV"),
            AccountType.CREDIT_CARD to ("Credit Card" to "CC"),
            AccountType.CASH to ("Cash" to "CASH"),
            AccountType.INVESTMENT to ("Investment" to "INV"),
            AccountType.LOAN to ("Loan / Mortgage" to "LOAN")
        )
        assertEquals(expected, AccountType.entries.associateWith { AccountTypeIcons.getLabel(it) to AccountTypeIcons.getShortLabel(it) })
    }

    @Test
    fun `credit cards are drawn in red, distinct from every other account type`() {
        val colors = AccountType.entries.map { AccountTypeIcons.getColor(it) }
        assertEquals(colors.size, colors.toSet().size)
        assertEquals(colors.size, AccountType.entries.map { AccountTypeIcons.getBackgroundColor(it) }.toSet().size)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFD32F2F), AccountTypeIcons.getColor(AccountType.CREDIT_CARD))
        assertEquals(colors.size, AccountType.entries.map { AccountTypeIcons.getIcon(it) }.toSet().size)
    }
}
