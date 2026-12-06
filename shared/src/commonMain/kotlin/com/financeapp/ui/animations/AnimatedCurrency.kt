package com.financeapp.ui.animations

import java.util.Locale

import androidx.compose.animation.core.*
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.financeapp.ui.components.formatCurrency
import kotlin.math.roundToLong

/**
 * Animated currency text that counts up/down when value changes.
 *
 * @param amountCents Current amount in cents
 * @param modifier Modifier for styling
 * @param style Text style
 * @param color Text color (defaults to income/expense color based on amount)
 * @param animationDuration Duration of the counting animation in milliseconds
 * @param animationSpec Custom animation spec (defaults to spring animation)
 */
@Composable
fun AnimatedCurrency(
    amountCents: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color? = null,
    animationDuration: Int = 800,
    animationSpec: AnimationSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessLow
    )
) {
    // Animate a 0..1 progress fraction and interpolate in whole cents. Animating the amount itself
    // as a Float is exact only up to 16,777,216 cents, so large balances settled on the wrong cent.
    var fromCents by remember { mutableLongStateOf(amountCents) }
    var toCents by remember { mutableLongStateOf(amountCents) }
    val progress = remember { Animatable(1f) }

    LaunchedEffect(amountCents) {
        if (amountCents != toCents) {
            fromCents = interpolateCents(fromCents, toCents, progress.value)
            toCents = amountCents
            progress.snapTo(0f)
            progress.animateTo(1f, animationSpec)
        }
    }

    val displayAmount = interpolateCents(fromCents, toCents, progress.value)
    val formattedAmount = formatCurrency(displayAmount)

    val textColor = color ?: when {
        displayAmount > 0 -> MaterialTheme.colorScheme.primary
        displayAmount < 0 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }

    Text(
        text = formattedAmount,
        modifier = modifier,
        style = style,
        color = textColor
    )
}

/**
 * Large animated currency display for balances
 */
@Composable
fun AnimatedCurrencyLarge(
    amountCents: Long,
    modifier: Modifier = Modifier,
    showSign: Boolean = false
) {
    AnimatedCurrency(
        amountCents = amountCents,
        modifier = modifier,
        style = MaterialTheme.typography.headlineLarge.copy(
            fontWeight = FontWeight.Bold,
            fontFeatureSettings = "tnum"
        )
    )
}

/**
 * Balance text with animated counting
 */
@Composable
fun AnimatedBalanceText(
    amountCents: Long,
    modifier: Modifier = Modifier,
    label: String? = null
) {
    AnimatedCurrency(
        amountCents = amountCents,
        modifier = modifier,
        style = MaterialTheme.typography.titleMedium.copy(
            fontFeatureSettings = "tnum"
        ),
        color = when {
            amountCents >= 0 -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.error
        }
    )
}

/**
 * Transaction amount with animated counting (income/expense colors)
 */
@Composable
fun AnimatedTransactionAmount(
    amountCents: Long,
    modifier: Modifier = Modifier
) {
    AnimatedCurrency(
        amountCents = amountCents,
        modifier = modifier,
        style = MaterialTheme.typography.bodyLarge.copy(
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum"
        ),
        color = when {
            amountCents > 0 -> MaterialTheme.colorScheme.primary
            amountCents < 0 -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        }
    )
}

/**
 * Animated percentage display with counting animation
 */
@Composable
fun AnimatedPercentage(
    percentage: Float,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
    decimals: Int = 1
) {
    val animatedPercentage by animateFloatAsState(
        targetValue = percentage,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "percentage_animation"
    )

    val formattedPercentage = String.format(Locale.ROOT, "%.${decimals}f%%", animatedPercentage)

    Text(
        text = formattedPercentage,
        modifier = modifier,
        style = style,
        color = color
    )
}

/** The value shown at [fraction] of the way from [from] to [to]; exactly [to] once settled at 1. */
private fun interpolateCents(from: Long, to: Long, fraction: Float): Long =
    if (fraction == 1f) to else from + ((to - from) * fraction.toDouble()).roundToLong()
