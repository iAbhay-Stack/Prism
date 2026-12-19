package dev.prism

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt
import kotlinx.coroutines.*

internal fun pageAt(fraction: Float, count: Int): Int =
    (fraction.coerceIn(0f, 1f) * count).toInt().coerceIn(0, (count - 1).coerceAtLeast(0))

// Progress is in page units. No PDF page traversal or speculative height table.
// The visible page's measured height interpolates the offset within that page.
private fun LazyListState.readerProgress(count: Int): Float {
    if (!canScrollBackward) return 0f
    if (!canScrollForward) return 1f
    val info = layoutInfo
    val first = info.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex }
    val extent = ((first?.size ?: 0) + info.mainAxisItemSpacing).coerceAtLeast(1)
    return ((firstVisibleItemIndex + firstVisibleItemScrollOffset.toFloat() / extent) / count)
        .coerceIn(0f, 1f)
}

@Composable
internal fun PdfScroll(
    list: LazyListState,
    count: Int,
    scene: GraphicsLayer?,
    top: Dp,
    bottom: Dp,
    activity: Int,
    stopZoom: () -> Unit,
    jump: () -> Unit,
) {
    val current by
        remember(list, count) {
            derivedStateOf {
                val info = list.layoutInfo
                when {
                    !list.canScrollBackward -> 0
                    !list.canScrollForward -> count - 1
                    else ->
                        info.visibleItemsInfo
                            .firstOrNull {
                                it.offset + it.size >
                                    info.viewportStartOffset + info.viewportSize.height * .25f
                            }
                            ?.index ?: list.firstVisibleItemIndex
                }
            }
        }
    var drag by remember { mutableStateOf<Float?>(null) }
    val dragging by remember { derivedStateOf { drag != null } }
    val target by remember { derivedStateOf { drag?.let { pageAt(it, count) } } }
    val latestStop by rememberUpdatedState(stopZoom)
    val reduced = LocalReduce.current
    val moving = list.isScrollInProgress
    var show by remember { mutableStateOf(true) }
    LaunchedEffect(activity, moving, dragging, current) {
        show = true
        if (!moving && !dragging) {
            delay(2300)
            show = false
        }
    }
    // A moving finger updates only the badge and thumb. Settle onto a page
    // when the finger rests, or immediately on release.
    LaunchedEffect(target) {
        val index = target ?: return@LaunchedEffect
        delay(130)
        list.scrollToItem(index)
    }
    Box(Modifier.fillMaxSize()) {
        if (!dragging)
            Pane(
                Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 8.dp),
                scene = scene,
            ) {
                TextButton(jump, Modifier.semantics { contentDescription = "Jump to page" }) {
                    Text("${current+1} / $count")
                }
            }
        if (count <= 1) return@Box
        BoxWithConstraints(Modifier.fillMaxSize().padding(top = top, bottom = bottom)) {
            val thumb = 60.dp
            val travel = with(LocalDensity.current) { constraints.maxHeight - thumb.roundToPx() }
            if (travel <= 0) return@BoxWithConstraints
            val y = { ((drag ?: list.readerProgress(count)) * travel).roundToInt() }
            AnimatedVisibility(
                show || dragging,
                Modifier.align(AbsoluteAlignment.TopRight).absoluteOffset { IntOffset(0, y()) },
                enter = fadeIn(tween(if (reduced) 0 else 95)),
                exit = fadeOut(tween(if (reduced) 0 else 220)),
            ) {
                Box(
                    Modifier.width(48.dp)
                        .height(thumb)
                        .semantics {
                            contentDescription = "Scroll PDF pages"
                            val index = target ?: current
                            stateDescription = "${index+1} / $count"
                            progressBarRangeInfo =
                                ProgressBarRangeInfo(
                                    (index + 1).toFloat(),
                                    1f..count.toFloat(),
                                    count - 2,
                                )
                            setProgress { page ->
                                latestStop()
                                list.requestScrollToItem(page.roundToInt().coerceIn(1, count) - 1)
                                true
                            }
                        }
                        .pointerInput(list, travel, count) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    latestStop()
                                    val pos = list.readerProgress(count)
                                    // Keep the current page in place until the handle moves.
                                    drag = pos
                                    list.requestScrollToItem(
                                        list.firstVisibleItemIndex,
                                        list.firstVisibleItemScrollOffset,
                                    )
                                },
                                onVerticalDrag = { change, dy ->
                                    change.consume()
                                    drag = ((drag ?: 0f) + dy / travel).coerceIn(0f, 1f)
                                },
                                onDragEnd = {
                                    drag?.let {
                                        list.requestScrollToItem(
                                            pageAt(it, count),
                                            if (it >= 1f) MAX_PAGE_HEIGHT else 0,
                                        )
                                    }
                                    drag = null
                                },
                                onDragCancel = { drag = null },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Pane(Modifier.width(24.dp).height(54.dp), scene = scene) {
                        Box(
                            Modifier.align(Alignment.Center)
                                .size(4.dp, 25.dp)
                                .background(palette.primary, CircleShape)
                        )
                    }
                }
            }
            target?.let { page ->
                Pane(
                    Modifier.align(AbsoluteAlignment.TopRight)
                        .absoluteOffset { IntOffset(-52.dp.roundToPx(), y()) }
                        .height(thumb),
                    scene = scene,
                ) {
                    Text(
                        "${page+1} / $count",
                        Modifier.align(Alignment.Center).padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}
