package com.tw.downloader.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tw.downloader.ui.theme.TextPrimary
import com.tw.downloader.ui.theme.TextTertiary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Step to take when a sideways drag ends. [shift] counts tabs, positive towards the next one;
 * [flick] is the finger speed in tabs per second in the same direction.
 */
internal fun tabStep(shift: Float, flick: Float): Int = when {
    flick > 1.1f && shift > .03f -> 1
    flick < -1.1f && shift < -.03f -> -1
    abs(flick) > 1.1f -> 0 // Thrown back towards where it came from.
    shift > .32f -> 1
    shift < -.32f -> -1
    else -> 0
}

/**
 * Connects a row of tabs to the list below it. The indicator sits [shift] tabs away from the active one:
 * it is under the finger during a drag, and runs back to zero once the choice is made.
 */
@Stable
internal class TabSwipe(private val scope: CoroutineScope) {
    var shift by mutableFloatStateOf(0f)
        private set
    private var settling: Job? = null

    fun drag(tabs: Float, hasPrevious: Boolean, hasNext: Boolean) {
        settling?.cancel()
        val free = if (shift + tabs > 0f) hasNext else hasPrevious
        shift = (shift + if (free) tabs else tabs * .18f).coerceIn(-1f, 1f)
    }

    /** Moves the origin together with the active tab, so the indicator itself never jumps. */
    fun settle(moved: Int = 0) {
        settling?.cancel()
        shift -= moved
        settling = scope.launch {
            animate(shift, 0f, animationSpec = spring(dampingRatio = .86f, stiffness = 420f)) { value, _ -> shift = value }
        }
    }
}

@Composable
internal fun rememberTabSwipe(): TabSwipe {
    val scope = rememberCoroutineScope()
    return remember { TabSwipe(scope) }
}

/** Lets a sideways drag on a list choose the neighbouring tab. The list leans with it instead of leaving a gap. */
@Composable
internal fun Modifier.swipeTabs(swipe: TabSwipe, active: Int, count: Int, enabled: Boolean = true, onChoose: (Int) -> Unit): Modifier {
    val index by rememberUpdatedState(active)
    val last by rememberUpdatedState(count - 1)
    val choose by rememberUpdatedState(onChoose)
    val view = LocalView.current
    var width by remember { mutableIntStateOf(0) }
    val state = rememberDraggableState { delta ->
        if (width > 0) swipe.drag(-delta / width, index > 0, index < last)
    }
    return this.onSizeChanged { width = it.width }
        .draggable(state, Orientation.Horizontal, enabled = enabled, onDragStopped = { velocity ->
            val step = if (width > 0) tabStep(swipe.shift, -velocity / width) else 0
            val target = index + step
            if (step != 0 && target in 0..last) {
                view.haptic(Haptic.TICK)
                swipe.settle(step)
                choose(target)
            } else swipe.settle()
        })
        .graphicsLayer {
            val lean = swipe.shift.coerceIn(-1f, 1f)
            translationX = -lean * size.width * .3f
            alpha = 1f - abs(lean) * .7f
        }
}

internal class TabSpot(val center: Float, val width: Float)

/** Glides between measured tabs and stretches on the way, like a drop being pulled. */
internal fun DrawScope.tabIndicator(spots: Map<Int, TabSpot>, at: Float, color: Color) {
    val from = spots[floor(at).toInt()] ?: return
    val to = spots[floor(at).toInt() + 1] ?: from
    val part = at - floor(at)
    val width = 22.dp.toPx() * (1f + .55f * (1f - abs(2f * part - 1f)))
    val height = 3.dp.toPx()
    drawRoundRect(color, Offset(mix(from.center, to.center, part) - width / 2f, size.height - height - 3.dp.toPx()),
        Size(width, height), CornerRadius(height / 2f))
}

@Composable
internal fun SectionTabs(labels: List<String>, active: Int, swipe: TabSwipe = rememberTabSwipe(), onChoose: (Int) -> Unit) {
    val view = LocalView.current
    val ink = TextPrimary
    val quiet = TextTertiary
    val fits = labels.size <= 3
    val scroll = rememberScrollState()
    val spots = remember(labels.size) { mutableStateMapOf<Int, TabSpot>() }
    var viewport by remember { mutableIntStateOf(0) }
    LaunchedEffect(active, labels.size, viewport) {
        val spot = spots[active]
        if (!fits && viewport > 0 && spot != null) {
            scroll.animateScrollTo((spot.center - viewport / 2f).roundToInt().coerceIn(0, scroll.maxValue))
        }
    }
    val last = labels.lastIndex.coerceAtLeast(0).toFloat()
    Row(Modifier.fillMaxWidth().onSizeChanged { viewport = it.width }
        .then(if (fits) Modifier else Modifier.horizontalScroll(scroll))
        .selectableGroup().padding(horizontal = 6.dp)
        .drawBehind { tabIndicator(spots, (active + swipe.shift).coerceIn(0f, last), ink) },
        horizontalArrangement = if (fits) Arrangement.SpaceEvenly else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically) {
        labels.forEachIndexed { index, label ->
            val chosen = index == active
            val near = (1f - abs(index - (active + swipe.shift))).coerceIn(0f, 1f)
            Box(Modifier
                .onPlaced { spots[index] = TabSpot(it.positionInParent().x + it.size.width / 2f, it.size.width.toFloat()) }
                .selectable(chosen, remember { MutableInteractionSource() }, null, role = Role.Tab) {
                    if (!chosen) {
                        view.haptic(Haptic.TICK)
                        // Distant tabs start from one step away: long trips would sweep over everything in between.
                        swipe.settle((index - active).coerceIn(-1, 1))
                    }
                    onChoose(index)
                }
                .heightIn(min = 46.dp).padding(horizontal = 11.dp), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                    fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal, color = lerp(quiet, ink, near),
                    modifier = Modifier.graphicsLayer {
                        val scale = mix(1f, 1.06f, near)
                        scaleX = scale
                        scaleY = scale
                    })
            }
        }
    }
}
