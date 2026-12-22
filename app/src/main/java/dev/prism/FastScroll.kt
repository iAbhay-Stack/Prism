package dev.prism

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal const val SCROLL_HOLD = 1200L

internal fun scrollTarget(fraction: Float, count: Int): Int =
    if (count <= 1) 0 else (fraction.coerceIn(0f, 1f) * (count - 1)).roundToInt()

internal fun scrollFraction(before: Float, after: Float): Float = when {
    before <= 0 -> 0f
    after <= 0 -> 1f
    else -> before / (before + after)
}

internal fun monthLabel(time: Long): String =
    if (time <= 0) "Unknown date" else Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MMM yyyy"))

internal fun initial(name: String) = name.trimStart().take(1).uppercase().ifBlank { "#" }

internal fun scrollLabel(i: Item, sort: SortField): String = when (sort) {
    SortField.Name -> initial(i.name)
    SortField.Size -> if (i.folder) "Folders" else sizeLabel(i.bytes)
    SortField.Modified -> monthLabel(i.modified)
    SortField.Added -> monthLabel(i.added)
    SortField.Type -> if (i.folder) "Folders" else i.name.substringAfterLast('.', i.type).uppercase()
}

// Lazy grid indices include the top controls and a full-span row per heading.
// Index only the group boundaries. There is no flattening during a scroll.
internal class GroupIndex(private val groups: List<Pair<String, List<Item>>>) {
    private val starts = IntArray(groups.size)
    val count: Int
    init {
        var offset = 1
        groups.forEachIndexed { index, (name, group) ->
            if (name.isNotEmpty()) offset++
            starts[index] = offset
            offset += group.size
        }
        count = offset
    }

    fun item(index: Int): Item? {
        if (groups.isEmpty()) return null
        val found = starts.binarySearch(index)
        var group = if (found >= 0) found else (-found - 2).coerceAtLeast(0)
        if (group < groups.lastIndex && index == starts[group + 1] - 1) group++
        val items = groups[group].second
        if (items.isEmpty()) return null
        return items[(index - starts[group]).coerceIn(0, items.lastIndex)]
    }
}

private data class Window(val first: Int, val count: Int, val position: Float, val range: Int) {
    fun destination(fraction: Float): Int = when {
        fraction >= 1f -> (count - 1).coerceAtLeast(0)
        else -> scrollTarget(fraction, range + 1)
    }
}

@Composable
internal fun BoxScope.FastScroll(
    state: LazyGridState, top: Dp, bottom: Dp, label: (Int) -> String,
) = ScrollHandle(state, top, bottom, label, { state.isScrollInProgress }, {
    val info = state.layoutInfo
    val visible = info.visibleItemsInfo
    val first = state.firstVisibleItemIndex
    val start = visible.firstOrNull { it.index == first }
    val end = visible.lastOrNull()
    var firstSpan = 0
    var lastSpan = 0
    for (cell in visible) {
        if (cell.row == start?.row) firstSpan++
        if (cell.row == end?.row) lastSpan++
    }
    val before = if (!state.canScrollBackward || start == null) 0f else
        first + firstSpan * state.firstVisibleItemScrollOffset.toFloat() / start.size.height.coerceAtLeast(1)
    val after = if (!state.canScrollForward || end == null) 0f else
        info.totalItemsCount - 1 - end.index +
            lastSpan * ((end.offset.y + end.size.height - info.viewportEndOffset +
                info.afterContentPadding).toFloat() / end.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
    Window(first, info.totalItemsCount, scrollFraction(before, after), (before + after).roundToInt())
}, { state.requestScrollToItem(it) })

@Composable
internal fun BoxScope.FastScroll(
    state: LazyListState, top: Dp, bottom: Dp, label: (Int) -> String,
) = ScrollHandle(state, top, bottom, label, { state.isScrollInProgress }, {
    val info = state.layoutInfo
    val first = state.firstVisibleItemIndex
    val start = info.visibleItemsInfo.firstOrNull { it.index == first }
    val end = info.visibleItemsInfo.lastOrNull()
    val before = if (!state.canScrollBackward || start == null) 0f else
        first + state.firstVisibleItemScrollOffset.toFloat() / start.size.coerceAtLeast(1)
    val after = if (!state.canScrollForward || end == null) 0f else
        info.totalItemsCount - 1 - end.index + ((end.offset + end.size - info.viewportEndOffset +
            info.afterContentPadding).toFloat() / end.size.coerceAtLeast(1)).coerceIn(0f, 1f)
    Window(first, info.totalItemsCount, scrollFraction(before, after), (before + after).roundToInt())
}, { state.requestScrollToItem(it) })

@Composable
private fun BoxScope.ScrollHandle(
    owner: ScrollableState, top: Dp, bottom: Dp, label: (Int) -> String,
    moving: () -> Boolean, window: () -> Window, seek: (Int) -> Unit,
) {
    val longEnough by remember(owner) {
        derivedStateOf { (owner.canScrollForward || owner.canScrollBackward) && window().count > 1 }
    }
    if (!longEnough) return
    var shown by remember(owner) { mutableStateOf(false) }
    var dragging by remember(owner) { mutableFloatStateOf(-1f) }
    LaunchedEffect(owner) {
        snapshotFlow { moving() || dragging >= 0f }.collectLatest { active ->
            if (!active) delay(SCROLL_HOLD)
            shown = active
        }
    }
    val reduced = LocalReduce.current
    BoxWithConstraints(Modifier.align(Alignment.CenterEnd).padding(top = top, bottom = bottom)
        .fillMaxHeight().widthIn(max = 215.dp)) {
        val handle = 56.dp
        val travel = with(LocalDensity.current) { (maxHeight - handle).toPx() }
        if (travel <= 0f) return@BoxWithConstraints
        AnimatedVisibility(
            visible = shown, modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(tween(if (reduced) 0 else 90)),
            exit = fadeOut(tween(if (reduced) 0 else 180)),
        ) {
            val sample = window()
            val fraction = if (dragging >= 0f) dragging else sample.position
            val target = sample.destination(fraction)
            val index = if (dragging >= 0f || fraction == 1f) target else sample.first
            val text = remember(index, label) { label(index) }
            val stroke = palette.primary
            // Only the thumb captures input. Its bubble and track pass touches
            // through to the underlying grid, including long presses and glides.
            Row(
                Modifier.offset { IntOffset(0, (fraction * travel).roundToInt()) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (text.isNotBlank()) {
                    Pane(Modifier.widthIn(max = 150.dp), scene = null, round = 18) {
                        Text(text, Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge)
                    }
                }
                Box(
                    Modifier.size(48.dp, handle)
                        .semantics {
                            contentDescription = "Fast scroll"
                            stateDescription = text
                            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                            setProgress { value -> seek(sample.destination(value)); true }
                            customActions = listOf(
                                CustomAccessibilityAction("First item") { seek(0); true },
                                CustomAccessibilityAction("Last item") { seek(sample.count - 1); true },
                            )
                        }
                        .draggable(
                            state = rememberDraggableState { dy ->
                                val base = if (dragging < 0f) sample.position else dragging
                                val next = (base + dy / travel).coerceIn(0f, 1f)
                                if (sample.destination(next) != sample.destination(base) ||
                                    next == 0f || next == 1f) seek(sample.destination(next))
                                dragging = next
                            },
                            orientation = Orientation.Vertical,
                            startDragImmediately = true,
                            onDragStarted = { dragging = window().position },
                            onDragStopped = { dragging = -1f },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        Modifier.size(34.dp, handle).clip(CircleShape)
                            .background(Brush.verticalGradient(listOf(palette.surface,
                                palette.primaryContainer.copy(alpha = .96f))))
                            .border(1.dp, stroke.copy(alpha = .35f), CircleShape),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Default.KeyboardArrowUp, null, tint = stroke)
                        Icon(Icons.Default.KeyboardArrowDown, null, tint = stroke)
                    }
                }
            }
        }
    }
}
