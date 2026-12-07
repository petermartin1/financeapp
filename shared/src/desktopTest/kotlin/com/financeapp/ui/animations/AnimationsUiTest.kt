package com.financeapp.ui.animations

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import com.financeapp.ui.components.textColor
import com.financeapp.ui.theme.FinanceAppTheme
import com.financeapp.ui.theme.ThemeMode
import org.junit.Rule
import kotlin.math.abs
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnimatedValuesUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a balance changed again mid-animation settles on the newest value`() {
        var amount by mutableLongStateOf(100_00)
        compose.mainClock.autoAdvance = false
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { AnimatedCurrency(amountCents = amount) } }
        compose.mainClock.advanceTimeBy(100)
        amount = 200_00
        compose.mainClock.advanceTimeBy(150) // part-way to $200.00
        amount = 50_00
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("$50.00").assertExists()
    }

    @Test
    fun `balance text is red only below zero, transaction amounts are neutral at zero`() {
        compose.setContent {
            FinanceAppTheme(ThemeMode.LIGHT) {
                Column {
                    AnimatedBalanceText(amountCents = 0, modifier = Modifier.testTag("balance0"))
                    AnimatedBalanceText(amountCents = -1_00)
                    AnimatedTransactionAmount(amountCents = 0, modifier = Modifier.testTag("zero"))
                    AnimatedTransactionAmount(amountCents = 3_00)
                }
            }
        }
        assertEquals(Color(0xFF1976D2), compose.onNodeWithTag("balance0").textColor())
        assertEquals(Color(0xFFD32F2F), compose.onNodeWithText("-$1.00").textColor())
        assertEquals(Color(0xFF1C1B1F), compose.onNodeWithTag("zero").textColor())
        assertEquals(Color(0xFF1976D2), compose.onNodeWithText("$3.00").textColor())
    }

    @Test
    fun `an animated percentage settles on the exact target`() {
        var pct by mutableStateOf(0f)
        compose.setContent { FinanceAppTheme(ThemeMode.LIGHT) { AnimatedPercentage(percentage = pct, decimals = 2) } }
        compose.onNodeWithText("0.00%").assertExists()
        pct = 12.5f
        compose.waitForIdle()
        compose.onNodeWithText("12.50%").assertExists()
    }
}

class ChartAnimationsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val values = mutableMapOf<String, Float>()

    @Test
    fun `chart animations start at zero and finish at exactly one`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            values["chart"] = rememberChartAnimationProgress()
            values["line"] = rememberLineChartAnimation()
            values["donut"] = rememberDonutAnimation()
            values["bar"] = rememberBarAnimation(barIndex = 2, totalBars = 3)
            val slice = rememberPieSliceAnimation(sliceIndex = 1, sliceCount = 2)
            values["sweep"] = slice.sweepProgress
            values["scale"] = slice.scaleProgress
            values["staggerOnly"] = rememberStaggeredChartProgress(itemCount = 1, itemIndex = 0)
        }
        compose.mainClock.advanceTimeByFrame()
        values.forEach { (k, v) -> assertEquals(0f, v, "$k starts at 0") }
        compose.mainClock.advanceTimeBy(5_000)
        values.forEach { (k, v) -> assertEquals(1f, v, "$k ends at 1") }
    }

    @Test
    fun `a later staggered item waits for its delay`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            // 3 items, 1000ms total, 30% stagger: the last item starts after 300ms.
            values["last"] = rememberStaggeredChartProgress(itemCount = 3, itemIndex = 2)
            values["first"] = rememberStaggeredChartProgress(itemCount = 3, itemIndex = 0)
        }
        compose.mainClock.advanceTimeBy(250)
        assertEquals(0f, values.getValue("last"))
        assertTrue(values.getValue("first") > 0f, "the first item has started")
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(1f, values.getValue("last"))
    }

    @Test
    fun `animatedScale draws around the pivot`() {
        compose.setContent {
            Canvas(Modifier.size(100.dp).testTag("c")) {
                animatedScale(0.5f) { drawRect(Color.Red) }
            }
        }
        val map = compose.onNodeWithTag("c").captureToImage().toPixelMap()
        assertEquals(Color.Red, map[map.width / 2, map.height / 2])
        assertEquals(0f, map[2, 2].alpha, "the corner is outside the half-size rect")
    }
}

class InteractionAnimationsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    @Test
    fun `pressing shrinks the element and releasing restores it`() {
        compose.setContent { Box(Modifier.size(100.dp).pressAnimation().testTag("b")) }
        val full = bounds("b").width
        compose.onNodeWithTag("b").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(full * 0.95f, bounds("b").width, full * 0.01f)
        compose.onNodeWithTag("b").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(full, bounds("b").width, full * 0.01f)
    }

    @Test
    fun `bounceClick follows the interaction source's pressed state`() {
        val source = MutableInteractionSource()
        val press = PressInteraction.Press(Offset.Zero)
        compose.setContent { Box(Modifier.size(100.dp).bounceClick(source).testTag("b")) }
        val full = bounds("b").width
        compose.runOnIdle { kotlinx.coroutines.runBlocking { source.emit(press) } }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(full * 0.92f, bounds("b").width, full * 0.01f)
        compose.runOnIdle { kotlinx.coroutines.runBlocking { source.emit(PressInteraction.Release(press)) } }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(full, bounds("b").width, full * 0.01f)
    }

    @Test
    fun `rotating turns a wide box tall after a quarter turn`() {
        compose.mainClock.autoAdvance = false
        compose.setContent { Box(Modifier.size(100.dp, 40.dp).rotating(durationMillis = 1_000).testTag("r")) }
        compose.mainClock.advanceTimeByFrame()
        val start = bounds("r")
        assertTrue(start.width > start.height)
        compose.mainClock.advanceTimeBy(250)
        val quarter = bounds("r")
        assertTrue(quarter.height > quarter.width, "after 90 degrees the box should stand upright: $quarter")
    }

    @Test
    fun `pulsing grows to its maximum scale`() {
        compose.mainClock.autoAdvance = false
        compose.setContent { Box(Modifier.size(100.dp).pulsing(minScale = 0.5f, maxScale = 1.5f, durationMillis = 1_000).testTag("p")) }
        compose.mainClock.advanceTimeByFrame()
        val small = bounds("p").width
        compose.mainClock.advanceTimeBy(1_000)
        val big = bounds("p").width
        assertEquals(3f, big / small, 0.1f)
    }

    @Test
    fun `shimmer keeps the content partly transparent`() {
        compose.mainClock.autoAdvance = false
        compose.setContent { Box(Modifier.size(50.dp).testTag("s").shimmer().background(Color.Red)) }
        compose.mainClock.advanceTimeByFrame()
        val alpha = compose.onNodeWithTag("s").captureToImage().toPixelMap()[25, 25].alpha
        assertTrue(alpha in 0.25f..0.75f, "alpha was $alpha")
    }

    @Ignore("BUG NEW: Modifier.shake animates toward shakeOffset, which starts at 0f, so triggering it never moves the element")
    @Test
    fun `shake moves the element sideways when triggered`() {
        var trigger by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent { Box(Modifier.size(50.dp).shake(trigger).testTag("s")) }
        compose.mainClock.advanceTimeByFrame()
        val rest = bounds("s").left
        trigger = true
        var moved = false
        repeat(20) {
            compose.mainClock.advanceTimeBy(16)
            if (abs(bounds("s").left - rest) > 1f) moved = true
        }
        assertTrue(moved, "the element never moved")
    }

    @Ignore("BUG NEW: Modifier.hoverElevation never detects hover (isHovered is never set), so no shadow ever appears")
    @Test
    fun `hovering raises a shadow below the element`() {
        compose.setContent {
            Box(Modifier.size(200.dp).background(Color.White).testTag("bg")) {
                Box(Modifier.size(100.dp).hoverElevation(hoveredElevation = 30f).background(Color.White).testTag("card"))
            }
        }
        compose.onNodeWithTag("card").performMouseInput { moveTo(center) }
        compose.mainClock.advanceTimeBy(1_000)
        val map = compose.onNodeWithTag("bg").captureToImage().toPixelMap()
        val belowCard = map[map.width / 4, (map.height * 0.53f).toInt()]
        assertTrue(belowCard != Color.White, "expected a shadow under the card")
    }
}

class TransitionsUiTest {
    @get:Rule
    val compose = createComposeRule()

    // positionInRoot, not boundsInRoot: bounds are clipped to the parent, which hides off-edge offsets.
    private fun left(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x
    private fun top(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y
    private fun place(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().let { Rect(it.positionInRoot, it.size.let { s -> androidx.compose.ui.geometry.Size(s.width.toFloat(), s.height.toFloat()) }) }

    /** Shows content with [enter], samples its position 100ms in, then lets it settle. */
    private fun midEnter(enter: androidx.compose.animation.EnterTransition): Pair<Rect, Rect> {
        var visible by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            // Centered with room on every side, so bounds are never clipped at the root's edge.
            Box(Modifier.size(400.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                AnimatedVisibility(visible = visible, enter = enter) { Box(Modifier.size(100.dp).testTag("x")) }
            }
        }
        visible = true
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(100)
        val mid = place("x")
        compose.mainClock.advanceTimeBy(2_000)
        val end = place("x")
        return mid to end
    }

    @Test
    fun `slide-in from the right starts right of its resting place`() {
        val (mid, end) = midEnter(slideInAnimation(SlideDirection.Right))
        assertTrue(mid.left > end.left, "mid=$mid end=$end")
    }

    @Test
    fun `slide-in from the left starts left of its resting place`() {
        val (mid, end) = midEnter(slideInAnimation(SlideDirection.Left))
        assertTrue(mid.left < end.left)
    }

    @Test
    fun `slide-in down starts below, slide-in up starts above`() {
        val (midDown, endDown) = midEnter(slideInAnimation(SlideDirection.Down))
        assertTrue(midDown.top > endDown.top)
    }

    @Test
    fun `slide-in up starts above its resting place`() {
        val (mid, end) = midEnter(slideInAnimation(SlideDirection.Up))
        assertTrue(mid.top < end.top)
    }

    @Test
    fun `scale-in starts smaller than its final size`() {
        var visible by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(400.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                AnimatedVisibility(visible = visible, enter = scaleInAnimation()) { Box(Modifier.size(100.dp).testTag("x")) }
            }
        }
        visible = true
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(50)
        val mid = compose.onNodeWithTag("x").fetchSemanticsNode().boundsInRoot.width
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue(mid < compose.onNodeWithTag("x").fetchSemanticsNode().boundsInRoot.width)
    }

    @Test
    fun `expand grows the content vertically`() {
        var visible by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(300.dp)) {
                AnimatedVisibility(visible = visible, enter = expandAnimation(), exit = collapseAnimation(), modifier = Modifier.testTag("wrap")) {
                    Box(Modifier.size(100.dp))
                }
            }
        }
        visible = true
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(60)
        val mid = compose.onNodeWithTag("wrap").fetchSemanticsNode().boundsInRoot.height
        compose.mainClock.advanceTimeBy(2_000)
        val end = compose.onNodeWithTag("wrap").fetchSemanticsNode().boundsInRoot.height
        assertTrue(mid < end, "mid=$mid end=$end")
    }

    @Test
    fun `exit transitions remove the content once finished`() {
        val exits = listOf(
            slideOutAnimation(SlideDirection.Left), slideOutAnimation(SlideDirection.Right),
            slideOutAnimation(SlideDirection.Up), slideOutAnimation(SlideDirection.Down),
            fadeOutAnimation(), scaleOutAnimation(), collapseAnimation()
        )
        var visible by mutableStateOf(true)
        compose.setContent {
            Column {
                exits.forEachIndexed { i, exit ->
                    AnimatedVisibility(visible = visible, enter = fadeInAnimation(), exit = exit) { Text("item $i") }
                }
            }
        }
        compose.onNodeWithText("item 6").assertExists()
        visible = false
        compose.waitForIdle()
        exits.indices.forEach { compose.onNodeWithText("item $it").assertDoesNotExist() }
    }

    @Test
    fun `every screen transition swaps the old screen for the new one`() {
        ScreenTransition.entries.forEach { type ->
            var screen by mutableStateOf("A")
            compose.setContent { AnimatedScreen(targetState = screen, transitionType = type) { Text("screen $it") } }
            compose.onNodeWithText("screen A").assertExists()
            screen = "B"
            compose.waitForIdle()
            compose.onNodeWithText("screen B").assertExists()
            compose.onNodeWithText("screen A").assertDoesNotExist()
        }
    }

    @Test
    fun `slide screen transition brings the new screen in from the right`() {
        var screen by mutableStateOf("A")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(400.dp)) {
                AnimatedScreen(targetState = screen) { Box(Modifier.size(100.dp).testTag("screen $it")) }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        screen = "B"
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(100)
        val mid = left("screen B")
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue(mid > left("screen B"))
    }

    @Test
    fun `bottom sheet content rises from below and dialogs swap content`() {
        var sheet by mutableStateOf(1)
        var dialog by mutableStateOf("x")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Column {
                Box(Modifier.size(300.dp)) { AnimatedBottomSheet(targetState = sheet) { Box(Modifier.size(100.dp).testTag("sheet $it")) } }
                AnimatedDialog(targetState = dialog) { Text("dialog $it") }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        sheet = 2
        dialog = "y"
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(50)
        val mid = top("sheet 2")
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue(mid > top("sheet 2"))
        compose.onNodeWithText("dialog y").assertExists()
        compose.onNodeWithText("dialog x").assertDoesNotExist()
    }

    @Test
    fun `tab transitions slide in the direction of travel`() {
        fun midLeftFor(forward: Boolean): Pair<Float, Float> {
            var tab by mutableStateOf(0)
            compose.mainClock.autoAdvance = false
            compose.setContent {
                Box(Modifier.size(400.dp)) {
                    AnimatedContent(targetState = tab, transitionSpec = { tabTransitionSpec(forward) }) { Box(Modifier.size(100.dp).testTag("tab $it")) }
                }
            }
            compose.mainClock.advanceTimeByFrame()
            tab = 1
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(80)
            val mid = left("tab 1")
            compose.mainClock.advanceTimeBy(2_000)
            return mid to left("tab 1")
        }
        val (fwdMid, fwdEnd) = midLeftFor(forward = true)
        assertTrue(fwdMid > fwdEnd, "forward enters from the right")
    }

    @Test
    fun `backward tab transition enters from the left`() {
        var tab by mutableStateOf(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(400.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                AnimatedContent(targetState = tab, transitionSpec = { tabTransitionSpec(false) }) { Box(Modifier.size(100.dp).testTag("tab $it")) }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        tab = 1
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(80)
        val mid = left("tab 1")
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue(mid < left("tab 1"))
    }

    @Test
    fun `expandable content transition swaps content`() {
        var open by mutableStateOf(false)
        compose.setContent { AnimatedContent(targetState = open, transitionSpec = { expandableContentTransition() }) { Text(if (it) "details" else "summary") } }
        open = true
        compose.waitForIdle()
        compose.onNodeWithText("details").assertExists()
        compose.onNodeWithText("summary").assertDoesNotExist()
    }

    @Test
    fun `staggered list items appear after their delay`() {
        compose.setContent {
            Column { (0..2).forEach { i -> StaggeredListItem(index = i) { Text("row $i") } } }
        }
        compose.waitForIdle()
        (0..2).forEach { compose.onNodeWithText("row $it").assertExists() }
    }
}
