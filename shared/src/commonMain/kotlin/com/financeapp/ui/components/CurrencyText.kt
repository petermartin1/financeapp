package com.financeapp.ui.components

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.financeapp.ui.theme.FinanceTypography
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Centralized currency formatting and display component.
 * Replaces 10+ duplicate formatCurrency() functions across the codebase.
 *
 * Features:
 * - Consistent formatting: $1,234.56 or -$1,234.56
 * - Tabular numbers for proper alignment
 * - Color coding (green for positive, red for negative, or custom)
 * - Multiple size variants
 *
 * @param amountCents Amount in cents (e.g., 123456 = $1,234.56)
 * @param modifier Modifier for the Text composable
 * @param style Text style (defaults to currency medium with tabular numbers)
 * @param color Optional color override (defaults to green/red based on amount)
 * @param showSign Whether to show + for positive amounts
 * @param fontWeight Optional font weight override
 * @param textAlign Text alignment
 * @param overflow Text overflow behavior
 * @param maxLines Maximum number of lines
 */
@Composable
fun CurrencyText(
    amountCents: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = FinanceTypography.currencyMedium,
    color: Color? = null,
    showSign: Boolean = false,
    currencyCode: String = "USD",
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    overflow: TextOverflow = TextOverflow.Clip,
    maxLines: Int = Int.MAX_VALUE
) {
    val displayColor = color ?: when {
        amountCents > 0 -> MaterialTheme.colorScheme.primary
        amountCents < 0 -> MaterialTheme.colorScheme.error
        else -> LocalTextStyle.current.color
    }

    val formattedText = formatCurrency(amountCents, currencyCode, showSign)

    Text(
        text = formattedText,
        modifier = modifier,
        style = style,
        color = displayColor,
        fontWeight = fontWeight,
        textAlign = textAlign,
        overflow = overflow,
        maxLines = maxLines
    )
}

/**
 * Large currency display (e.g., account balance header)
 */
@Composable
fun CurrencyTextLarge(
    amountCents: Long,
    modifier: Modifier = Modifier,
    color: Color? = null,
    showSign: Boolean = false
) {
    CurrencyText(
        amountCents = amountCents,
        modifier = modifier,
        style = FinanceTypography.currencyLarge,
        color = color,
        showSign = showSign,
        fontWeight = FontWeight.Bold
    )
}

/**
 * Medium currency display (default, e.g., transaction amounts)
 */
@Composable
fun CurrencyTextMedium(
    amountCents: Long,
    modifier: Modifier = Modifier,
    color: Color? = null,
    showSign: Boolean = false
) {
    CurrencyText(
        amountCents = amountCents,
        modifier = modifier,
        style = FinanceTypography.currencyMedium,
        color = color,
        showSign = showSign
    )
}

/**
 * Small currency display (e.g., running balances, secondary amounts)
 */
@Composable
fun CurrencyTextSmall(
    amountCents: Long,
    modifier: Modifier = Modifier,
    color: Color? = null,
    showSign: Boolean = false
) {
    CurrencyText(
        amountCents = amountCents,
        modifier = modifier,
        style = FinanceTypography.currencySmall,
        color = color,
        showSign = showSign
    )
}

/**
 * Balance display (larger, bold, for account balances)
 */
@Composable
fun BalanceText(
    amountCents: Long,
    modifier: Modifier = Modifier,
    color: Color? = null,
    currencyCode: String = "USD"
) {
    CurrencyText(
        amountCents = amountCents,
        modifier = modifier,
        style = FinanceTypography.balance,
        color = color,
        currencyCode = currencyCode
    )
}

/**
 * Transaction amount display (with color coding)
 */
@Composable
fun TransactionAmountText(
    amountCents: Long,
    modifier: Modifier = Modifier,
    showSign: Boolean = true
) {
    CurrencyText(
        amountCents = amountCents,
        modifier = modifier,
        style = FinanceTypography.transactionAmount,
        showSign = showSign,
        fontWeight = FontWeight.SemiBold
    )
}

/**
 * Percentage display (e.g., budget usage, portfolio returns)
 */
@Composable
fun PercentageText(
    percentage: Double,
    modifier: Modifier = Modifier,
    style: TextStyle = FinanceTypography.percentage,
    color: Color? = null,
    showSign: Boolean = true,
    decimals: Int = 1
) {
    val displayColor = color ?: when {
        percentage > 0 -> MaterialTheme.colorScheme.primary
        percentage < 0 -> MaterialTheme.colorScheme.error
        else -> LocalTextStyle.current.color
    }

    val formattedText = formatPercent(percentage, decimals, showSign)

    Text(
        text = formattedText,
        modifier = modifier,
        style = style,
        color = displayColor
    )
}

/**
 * Formats a percentage with a fixed number of decimals, independent of the JVM default locale
 * (always "." decimal separator). Negative values get "-"; positive values get "+" when
 * [showSign] is true. (N7)
 */
fun formatPercent(value: Double, decimals: Int = 1, showSign: Boolean = true): String {
    val formattedValue = String.format(Locale.ROOT, "%.${decimals}f", abs(value))
    // A value that rounds to zero is shown unsigned ("0.0%", never "-0.0%").
    val roundsToZero = formattedValue.all { it == '0' || it == '.' }
    val sign = when {
        roundsToZero -> ""
        value > 0 && showSign -> "+"
        value < 0 -> "-"
        else -> ""
    }
    return "$sign$formattedValue%"
}

/**
 * Core currency formatting function.
 * Converts cents to dollars and formats as currency string.
 *
 * @param amountCents Amount in cents (e.g., 123456 = $1,234.56)
 * @param showSign Whether to show + for positive amounts
 * @return Formatted currency string (e.g., "$1,234.56" or "-$1,234.56")
 */
fun formatCurrency(amountCents: Long, showSign: Boolean = false): String =
    formatCurrency(amountCents, currencyCode = "USD", showSign = showSign)

/**
 * Formats an amount in cents using the symbol for [currencyCode] (R17). Amounts are stored as
 * integer cents app-wide, so all currencies use 2 decimal places; only the symbol varies.
 */
fun formatCurrency(amountCents: Long, currencyCode: String, showSign: Boolean = false): String {
    // Unsigned magnitude: abs(Long.MIN_VALUE) would overflow back to a negative number.
    val absCents = if (amountCents < 0) (-(amountCents + 1)).toULong() + 1u else amountCents.toULong()
    val wholeDollars = absCents / 100u
    val cents = absCents % 100u

    val sign = when {
        amountCents > 0 && showSign -> "+"
        amountCents < 0 -> "-"
        else -> ""
    }

    // Format with thousands separator. Locale.ROOT keeps the grouping/decimal separators
    // consistent ("$1,234.56") regardless of the JVM default locale (N7).
    val dollarsStr = wholeDollars.toString().reversed().chunked(3).joinToString(",").reversed()
    val centsStr = cents.toString().padStart(2, '0')

    return "$sign${currencySymbol(currencyCode)}$dollarsStr.$centsStr"
}

/**
 * Maps an ISO-4217 currency code to a display symbol, falling back to a code-prefixed form
 * (e.g. "SEK 1,234.56") for currencies without a well-known symbol.
 */
fun currencySymbol(currencyCode: String): String = when (currencyCode.uppercase()) {
    "", "USD", "CAD", "AUD", "NZD", "HKD", "SGD", "MXN" -> "$"
    "EUR" -> "€"
    "GBP" -> "£"
    "JPY", "CNY" -> "¥"
    "INR" -> "₹"
    "CHF" -> "CHF "
    else -> "$currencyCode "
}

/**
 * Format cents to dollars without currency symbol (for input fields)
 */
fun formatCentsToDecimal(amountCents: Long): String {
    val absCents = abs(amountCents)
    val wholeDollars = absCents / 100
    val cents = absCents % 100
    val sign = if (amountCents < 0) "-" else ""
    return "$sign$wholeDollars.${cents.toString().padStart(2, '0')}"
}

/**
 * Parse decimal string to cents using integer-only math to avoid
 * floating-point precision issues (e.g., "1.005" converting incorrectly).
 */
fun parseDecimalToCents(decimalString: String): Long? {
    val trimmed = decimalString.trim()
    val negative = trimmed.startsWith("-")
    val abs = if (negative) trimmed.substring(1) else trimmed

    val parts = abs.split(".")
    if (parts.size > 2) return null
    // Commas are accepted only as thousands separators ("1,234.56"). Anything else, such as a
    // comma decimal separator ("12,50"), is rejected rather than read as 100x the amount.
    val whole = (stripThousandsSeparators(abs) ?: return null).substringBefore('.')
    val frac = parts.getOrElse(1) { "" }
    // Digits only (so "1.-5" or "1.+5" can't sneak a sign into the fraction), and at least one
    // digit overall (".50" is fine, "." and "-" are not).
    if (!whole.all { it.isDigit() } || !frac.all { it.isDigit() }) return null
    if (whole.isEmpty() && frac.isEmpty()) return null

    val wholePart = if (whole.isEmpty()) 0L else whole.toLongOrNull() ?: return null
    val centsPart = when (frac.length) {
        0 -> 0L
        1 -> frac.toLong() * 10
        2 -> frac.toLong()
        // More than 2 decimal places: round half-up on the third digit
        else -> frac.substring(0, 2).toLong() + if (frac[2].digitToInt() >= 5) 1 else 0
    }

    // Too large to store as cents: reject instead of silently wrapping around.
    val totalCents = try {
        Math.addExact(Math.multiplyExact(wholePart, 100L), centsPart)
    } catch (e: ArithmeticException) {
        return null
    }
    return if (negative) -totalCents else totalCents
}

private val THOUSANDS_GROUPED = Regex("""\d{1,3}(,\d{3})+""")

/**
 * [number] without its thousands separators ("1,234.56" is "1234.56"); null when a comma is anywhere
 * else, such as a decimal comma ("12,50"), which must never be read as a larger number.
 */
internal fun stripThousandsSeparators(number: String): String? {
    if (',' !in number) return number
    val whole = number.substringBefore('.')
    if (!THOUSANDS_GROUPED.matches(whole) || ',' in number.substring(whole.length)) return null
    return number.replace(",", "")
}

/**
 * Parses user-entered money for a confirm action: returns cents only when the text is a valid
 * amount greater than zero, else null. Dialogs gate their confirm button on this so unparseable
 * or zero input can never be posted as $0.00.
 */
fun parsePositiveCents(text: String): Long? =
    parseDecimalToCents(text)?.takeIf { it > 0 }

/** Like [parsePositiveCents], but zero is fine too: shares can have cost nothing (a gift, or cost all returned). */
fun parseNonNegativeCents(text: String): Long? =
    parseDecimalToCents(text)?.takeIf { it >= 0 }

/** Parses a share quantity: a finite number greater than zero (commas only as thousands separators), else null. */
fun parsePositiveShares(text: String): Double? =
    stripThousandsSeparators(text.trim())?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
